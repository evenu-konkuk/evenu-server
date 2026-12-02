#!/usr/bin/env bash
set -euo pipefail

sha=${DEPLOY_SHA:?DEPLOY_SHA is required}
instance=${EVENU_INSTANCE_ID:?EVENU_INSTANCE_ID is required}
source_dir=${EVENU_SOURCE_DIR:-/home/ubuntu/evenu-server}
if [[ ! $sha =~ ^[0-9a-f]{40}$ || ! $instance =~ ^i-[0-9a-f]{8,17}$ ]]; then
    echo 'Invalid commit SHA or EC2 instance ID.' >&2
    exit 1
fi
if [[ ! $source_dir =~ ^/home/ubuntu(/[A-Za-z0-9_.-]+)+$ || $source_dir =~ (/\.\.?)(/|$) ]]; then
    echo 'EVENU_SOURCE_DIR must be an absolute checkout path under /home/ubuntu.' >&2
    exit 1
fi

cli=(aws --no-cli-pager --cli-connect-timeout 5 --cli-read-timeout 15)
remote_script="$(dirname "${BASH_SOURCE[0]}")/deploy-dev.sh"
parameters=$(jq -cn --rawfile script "$remote_script" --arg sha "$sha" --arg source "$source_dir" '
    {
        executionTimeout: ["1500"],
        commands: (["exec /bin/bash -s -- \u0027\($sha)\u0027 \u0027\($source)\u0027 <<\u0027EVENU_DEPLOY_SCRIPT\u0027"]
            + ($script | split("\n")) + ["EVENU_DEPLOY_SCRIPT"])
    }')
command_id=$("${cli[@]}" ssm send-command --document-name AWS-RunShellScript \
    --instance-ids "$instance" --timeout-seconds 180 --parameters "$parameters" \
    --comment "Evenu dev deploy $sha" --query 'Command.CommandId' --output text)
if [[ ! $command_id =~ ^[0-9a-f-]{36}$ ]]; then
    echo 'SSM did not return a valid command ID.' >&2
    exit 1
fi
printf 'SSM command %s for commit %s\n' "$command_id" "$sha"

deadline=$((SECONDS + 1800))
while (( SECONDS < deadline )); do
    if result=$("${cli[@]}" ssm get-command-invocation --command-id "$command_id" \
        --instance-id "$instance" --query '[Status, ResponseCode]' --output text 2>&1); then
        read -r status response_code <<< "$result"
        case "$status" in
            Success)
                if [[ $response_code == 0 ]]; then
                    echo 'SSM deployment succeeded.'
                    exit 0
                fi
                echo 'SSM reported success without a zero exit code.' >&2
                exit 1
                ;;
            Pending|InProgress|Delayed|Cancelling) ;;
            Failed|Cancelled|TimedOut)
                printf 'SSM deployment finished with %s (exit %s).\n' "$status" "$response_code" >&2
                exit 1
                ;;
            *)
                echo 'Unexpected SSM invocation status. Check Run Command for details.' >&2
                exit 1
                ;;
        esac
    elif [[ $result != *InvocationDoesNotExist* ]]; then
        echo 'Could not query this SSM invocation. Check Run Command for details.' >&2
        exit 1
    fi
    sleep 10
done

echo 'Timed out waiting for the SSM invocation. Check Run Command for its final status.' >&2
exit 1
