#!/usr/bin/env bash
set -euo pipefail

sha=${1:?commit SHA is required}
source_dir=${2:-/home/ubuntu/evenu-server}
jar=/home/ubuntu/evenu/evenu.jar
backup="$jar.previous"
service=evenu.service
health_url=http://127.0.0.1:8080/actuator/health

if [[ ! $sha =~ ^[0-9a-f]{40}$ ]]; then
    echo 'Expected a full commit SHA.' >&2
    exit 1
fi

exec 9>/run/lock/evenu-dev-deploy.lock
if ! flock -n 9; then
    echo 'Another Evenu dev deployment is running.' >&2
    exit 1
fi

as_ubuntu() {
    sudo -n -H -u ubuntu -- "$@"
}

wait_for_health() {
    local deadline=$((SECONDS + 90))
    while (( SECONDS < deadline )); do
        if curl -fsS --max-time 3 "$health_url" 2>/dev/null |
            python3 -c 'import json, sys; sys.exit(json.load(sys.stdin).get("status") != "UP")' 2>/dev/null; then
            return 0
        fi
        sleep 3
    done
    return 1
}

restart_and_check() {
    timeout 60s systemctl restart "$service" && wait_for_health
}

build_dir=
backup_stage=
jar_stage=
restore_stage=
rollback_needed=false

cleanup() {
    local status=$?
    trap - EXIT
    set +e
    if [[ $rollback_needed == true ]]; then
        echo 'Deployment failed after staging the release. Restoring the previous JAR.' >&2
        if restore_stage=$(mktemp "${jar}.restore.XXXXXX") &&
            cp -p -- "$backup" "$restore_stage" &&
            mv -fT -- "$restore_stage" "$jar"; then
            if restart_and_check; then
                echo 'Rollback restored a healthy service.'
            else
                echo 'Previous JAR restored, but the service failed its health check.' >&2
            fi
        else
            echo 'Could not restore the previous JAR. Check the backup on the instance.' >&2
        fi
        status=1
    fi
    if [[ -n $build_dir ]]; then
        if [[ -d $build_dir/checkout ]]; then
            as_ubuntu git -C "$source_dir" worktree remove --force "$build_dir/checkout" >/dev/null 2>&1
        fi
        rm -rf -- "$build_dir"
    fi
    for file in "$backup_stage" "$jar_stage" "$restore_stage"; do
        if [[ -n $file ]]; then
            rm -f -- "$file"
        fi
    done
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

if ! actual_checkout=$(as_ubuntu git -C "$source_dir" rev-parse --show-toplevel 2>/dev/null); then
    printf 'Git checkout not found at %s. Check the EC2 path and EVENU_SOURCE_DIR.\n' "$source_dir" >&2
    exit 1
fi
source_dir="$actual_checkout"
printf 'Using checkout %s for commit %s\n' "$source_dir" "$sha"
origin=$(as_ubuntu git -C "$source_dir" remote get-url origin)
case "$origin" in
    git@*:evenu-konkuk/evenu-server|git@*:evenu-konkuk/evenu-server.git|\
    ssh://git@*/evenu-konkuk/evenu-server|ssh://git@*/evenu-konkuk/evenu-server.git) ;;
    *)
        echo 'Set origin to the Evenu GitHub SSH remote for the ubuntu Deploy Key.' >&2
        exit 1
        ;;
esac
if [[ ! -f $jar || -L $jar || ! -s $jar ]]; then
    echo 'Expected a non-empty current JAR to back up.' >&2
    exit 1
fi

java_home=
for java in /usr/bin/java /usr/lib/jvm/*/bin/java; do
    if [[ -x $java ]] && as_ubuntu "$java" -XshowSettings:properties -version 2>&1 |
        awk '$1 == "java.specification.version" && $3 == "21" { found=1 } END { exit !found }'; then
        java_home=$(dirname "$(dirname "$(readlink -f "$java")")")
        if [[ -x $java_home/bin/javac ]]; then
            break
        fi
        java_home=
    fi
done
if [[ -z $java_home ]]; then
    echo 'A Java 21 JDK is required on the EC2 instance.' >&2
    exit 1
fi

as_ubuntu timeout 120s env GIT_TERMINAL_PROMPT=0 git -C "$source_dir" fetch --no-tags origin "$sha" </dev/null
build_dir=$(mktemp -d /tmp/evenu-dev-build.XXXXXX)
chown ubuntu: "$build_dir"
as_ubuntu git -C "$source_dir" worktree add --detach "$build_dir/checkout" "$sha"
if [[ $(as_ubuntu git -C "$build_dir/checkout" rev-parse HEAD) != "$sha" ]]; then
    echo 'Deployment checkout does not match the commit tested by CI.' >&2
    exit 1
fi
as_ubuntu timeout --kill-after=15s 900s env JAVA_HOME="$java_home" PATH="$java_home/bin:/usr/bin:/bin" \
    "$build_dir/checkout/gradlew" -p "$build_dir/checkout" --no-daemon clean bootJar

shopt -s nullglob
artifacts=("$build_dir"/checkout/build/libs/*.jar)
if (( ${#artifacts[@]} != 1 )) || [[ ! -s ${artifacts[0]} ]]; then
    echo 'Expected one non-empty bootJar artifact.' >&2
    exit 1
fi

backup_stage=$(mktemp "${jar}.backup.XXXXXX")
cp -p -- "$jar" "$backup_stage"
mv -fT -- "$backup_stage" "$backup"
jar_stage=$(mktemp "${jar}.new.XXXXXX")
as_ubuntu cat "${artifacts[0]}" > "$jar_stage"
chown --reference="$jar" "$jar_stage"
chmod --reference="$jar" "$jar_stage"

rollback_needed=true
mv -fT -- "$jar_stage" "$jar"
if ! restart_and_check; then
    echo 'The new release did not become healthy within the deadline.' >&2
    exit 1
fi
rollback_needed=false
printf 'Evenu dev is healthy on commit %s.\n' "$sha"
