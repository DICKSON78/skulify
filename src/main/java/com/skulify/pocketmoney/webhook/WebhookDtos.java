package com.skulify.pocketmoney.webhook;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.util.UUID;

/** Shapes for inbound provider callbacks. */
public final class WebhookDtos {

    private WebhookDtos() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Payload(
            String eventId,
            UUID walletId,
            String type,
            String status,
            String providerReference,
            Long amount) {
    }

    public record Command(
            UUID tenantId,
            String provider,
            String eventId,
            String payloadHash,
            String idempotencyKey,
            String requestHash,
            Payload payload) {
    }

    public record Response(
            UUID eventId,
            String provider,
            String status,
            boolean replayed,
            Instant receivedAt) {
    }
}
