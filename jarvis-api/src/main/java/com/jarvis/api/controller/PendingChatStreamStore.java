package com.jarvis.api.controller;

import com.jarvis.common.dto.ChatRequest;
import com.jarvis.common.auth.CurrentUserContext;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Short-lived, single-use handoff between the POST that submits a chat request body and the GET
 * call that opens its Server-Sent Events stream.
 *
 * <p>Server-Sent Events is GET-only by specification, but the request body (message text,
 * attachments) must never travel in a URL query string - a pasted document can easily exceed the
 * embedded servlet container's default max request-line/header size. The POST call holds the
 * request here just long enough for the client's immediately following GET to retrieve it by
 * token.</p>
 */
@Component
class PendingChatStreamStore {

    private static final Duration DEFAULT_TTL = Duration.ofSeconds(30);

    private final Map<String, Entry> pending = new ConcurrentHashMap<>();
    private final Clock clock;
    private final Duration ttl;

    record PendingChatRequest(ChatRequest request, String userId) {
    }

    private record Entry(ChatRequest request, String userId, Instant expiresAt) {
    }

    PendingChatStreamStore() {
        this(Clock.systemUTC(), DEFAULT_TTL);
    }

    PendingChatStreamStore(Clock clock, Duration ttl) {
        this.clock = clock;
        this.ttl = ttl;
    }

    /**
     * Stores a request and returns a one-time token to retrieve it.
     *
     * @param request chat request to hold
     * @return correlation token
     */
    synchronized String store(ChatRequest request) {
        sweepExpired();
        if(pending.size()>=1024)throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS,"Too many pending streams");
        String token = UUID.randomUUID().toString();
        pending.put(token, new Entry(request, CurrentUserContext.requiredUserId(), clock.instant().plus(ttl)));
        return token;
    }

    /**
     * Consumes (removes) the request held under the given token, if still valid.
     *
     * @param token correlation token
     * @return the held request, or empty when the token is unknown, expired, or already consumed
     */
    synchronized Optional<PendingChatRequest> consume(String token) {
        Entry entry = pending.get(token);
        if (entry == null || clock.instant().isAfter(entry.expiresAt())) {
            if(entry!=null)pending.remove(token);
            return Optional.empty();
        }
        if(!entry.userId().equals(CurrentUserContext.requiredUserId()))return Optional.empty();
        pending.remove(token);
        return Optional.of(new PendingChatRequest(entry.request(), entry.userId()));
    }

    private void sweepExpired() {
        Instant now = clock.instant();
        pending.values().removeIf(entry -> now.isAfter(entry.expiresAt()));
    }
}
