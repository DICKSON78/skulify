package com.skulify.pocketmoney.webhook;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WebhookEventRepository extends JpaRepository<PmWebhookEvent, UUID> {

    Optional<PmWebhookEvent> findByTenantIdAndProviderAndEventId(
            UUID tenantId, String provider, String eventId);

    Optional<PmWebhookEvent> findByTenantIdAndIdempotencyKey(UUID tenantId, String idempotencyKey);

    Optional<PmWebhookEvent> findByTenantIdAndId(UUID tenantId, UUID id);
}
