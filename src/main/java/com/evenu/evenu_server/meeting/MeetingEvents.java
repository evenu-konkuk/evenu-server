package com.evenu.evenu_server.meeting;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.evenu.evenu_server.auth.MemberSessionsRevoked;
import com.evenu.evenu_server.global.exception.BusinessException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Component
class MeetingEvents {

	private final ApplicationEventPublisher publisher;
	private final ParticipantServiceLookup access;
	private final Map<Long, Set<Subscription>> rooms = new ConcurrentHashMap<>();

	MeetingEvents(ApplicationEventPublisher publisher, ParticipantServiceLookup access) {
		this.publisher = publisher;
		this.access = access;
	}

	SseEmitter subscribe(long room, Long user, String guest) {
		access.require(room, user, guest);
		var emitter = new SseEmitter(300_000L);
		var subscription = new Subscription(user, guest, emitter);
		rooms.compute(room, (id, set) -> {
			var subscribers = set == null ? ConcurrentHashMap.<Subscription>newKeySet() : set;
			subscribers.add(subscription);
			return subscribers;
		});
		Runnable cleanup = () -> remove(room, subscription);
		emitter.onCompletion(cleanup);
		emitter.onTimeout(() -> close(room, subscription));
		emitter.onError(error -> cleanup.run());
		send(room, subscription, SseEmitter.event().comment("connected"));
		return emitter;
	}

	void publish(long room, String name, Long participant, String calculation, String status, String stage) {
		publisher.publishEvent(new Change(room, name, participant, calculation, status, stage));
	}

	@TransactionalEventListener
	void committed(Change change) {
		for (var subscription : rooms.getOrDefault(change.room(), Set.of())) {
			if ("MEETING_DELETED".equals(change.name())) {
				send(change.room(), subscription, SseEmitter.event().name(change.name())
						.data(Map.of("meeting_id", change.room()), MediaType.APPLICATION_JSON));
				close(change.room(), subscription);
			} else if (canRead(change.room(), subscription)) {
				var payload = new java.util.LinkedHashMap<String, Object>();
				payload.put("meeting_id", change.room());
				if (change.participant() != null) payload.put("participant_id", change.participant());
				if (change.calculation() != null) payload.put("calculation_id", change.calculation());
				if (change.status() != null) payload.put("status", change.status());
				if (change.stage() != null) payload.put("stage", change.stage());
				send(change.room(), subscription, SseEmitter.event().name(change.name()).data(payload, MediaType.APPLICATION_JSON));
			}
		}
	}

	@TransactionalEventListener
	void disconnectMember(MemberSessionsRevoked revoked) {
		rooms.forEach((room, set) -> set.forEach(subscription -> {
			if (java.util.Objects.equals(subscription.user(), revoked.memberId())) {
				close(room, subscription);
			}
		}));
	}

	@Scheduled(fixedDelayString = "${evenu.events.heartbeat-ms:15000}")
	void heartbeat() {
		rooms.forEach((room, set) -> set.forEach(subscription -> {
			if (canRead(room, subscription)) {
				send(room, subscription, SseEmitter.event().comment("heartbeat"));
			}
		}));
	}

	private boolean canRead(long room, Subscription subscription) {
		try {
			access.require(room, subscription.user(), subscription.guest());
			return true;
		} catch (BusinessException exception) {
			close(room, subscription);
			return false;
		}
	}

	private void send(long room, Subscription subscription, SseEmitter.SseEventBuilder event) {
		try {
			subscription.emitter().send(event);
		} catch (IOException | IllegalStateException exception) {
			close(room, subscription);
		}
	}

	private void close(long room, Subscription subscription) {
		remove(room, subscription);
		subscription.emitter().complete();
	}

	private void remove(long room, Subscription subscription) {
		rooms.computeIfPresent(room, (id, set) -> {
			set.remove(subscription);
			return set.isEmpty() ? null : set;
		});
	}

	private record Subscription(Long user, String guest, SseEmitter emitter) {}
	private record Change(long room, String name, Long participant, String calculation, String status, String stage) {}

	@Configuration(proxyBeanMethods = false)
	@EnableScheduling
	static class Scheduling {
		@Bean
		ThreadPoolTaskScheduler taskScheduler() {
			var scheduler = new ThreadPoolTaskScheduler();
			scheduler.setPoolSize(2);
			return scheduler;
		}
	}
}
