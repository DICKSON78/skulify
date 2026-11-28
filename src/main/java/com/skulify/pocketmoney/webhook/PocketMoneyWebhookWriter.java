package com.skulify.pocketmoney.webhook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.skulify.pocketmoney.common.PocketMoneyErrorCode;
import com.skulify.pocketmoney.common.PocketMoneyException;
import com.skulify.pocketmoney.common.PocketMoneyHashes;
import com.skulify.pocketmoney.ledger.IdempotencyKeyRepository;
import com.skulify.pocketmoney.ledger.IdempotencyKeyService;
import com.skulify.pocketmoney.wallet.WalletRepository;
import com.skulify.pocketmoney.webhook.WebhookDtos.Command;
import com.skulify.pocketmoney.webhook.WebhookDtos.Response;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.example.school_wallet.tenant.TenantRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Tenant-scoped transactional persistence for verified webhook callbacks. */
@Service
public class PocketMoneyWebhookWriter {

    private static final String SCOPE = "POCKET_WEBHOOK";

    private final WebhookEventRepository events;
    private final IdempotencyKeyRepository idempotencyKeys;
    private final IdempotencyKeyService idempotencyKeyService;
    private final WalletRepository wallets;
    private final TenantRepository tenants;
    private final ObjectMapper json;

    public PocketMoneyWebhookWriter(
            WebhookEventRepository events,
            IdempotencyKeyRepository idempotencyKeys,
            IdempotencyKeyService idempotencyKeyService,
            WalletRepository wallets,
            TenantRepository tenants,
            ObjectMapper json) {
        this.events = events;
        this.idempotencyKeys = idempotencyKeys;
        this.idempotencyKeyService = idempotencyKeyService;
        this.wallets = wallets;
        this.tenants = tenants;
        this.json = json;
    }

    @Transactional
    public Response store(Command command) {
        if (!tenants.existsById(command.tenantId())) {
            throw invalid("Unknown school for this webhook");
        }
        var byEvent = events.findByTenantIdAndProviderAndEventId(
                command.tenantId(), command.provider(), command.eventId());
        if (byEvent.isPresent()) {
            PmWebhookEvent existing = byEvent.get();
            if (!command.payloadHash().equals(existing.getPayloadHash())) {
                throw new PocketMoneyException(
                        PocketMoneyErrorCode.IDEMPOTENCY_CONFLICT,
                        "Webhook event id was reused with a different payload");
            }
            return readResponse(existing);
        }
        if (command.payload().walletId() != null && !wallets.existsById(command.payload().walletId())) {
            throw invalid("Unknown Pocket Money wallet");
        }
        var byKey = idempotencyKeys.findById(command.idempotencyKey());
        if (byKey.isPresent()) {
            idempotencyKeyService.verify(byKey.get(), SCOPE, command.requestHash());
            return events.findByTenantIdAndId(
                            command.tenantId(), UUID.fromString(byKey.get().getResultRef()))
                    .map(this::readResponse)
                    .orElseThrow(() -> invalid("Webhook idempotency key has no stored event"));
        }

        UUID eventId = PocketMoneyHashes.deterministicId(
                "WEBHOOK", command.tenantId() + "|" + command.provider() + "|" + command.eventId());
        String status = command.payload().status() == null || command.payload().status().isBlank()
                ? "RECEIVED"
                : command.payload().status().trim().toUpperCase(Locale.ROOT);
        Response response = new Response(eventId, command.provider(), status, false, Instant.now());
        String responseJson = writeResponse(response);

        PmWebhookEvent saved = new PmWebhookEvent();
        saved.setId(eventId);
        saved.setTenantId(command.tenantId());
        saved.setProvider(command.provider());
        saved.setEventId(command.eventId());
        saved.setPayloadHash(command.payloadHash());
        saved.setResponseJson(responseJson);
        saved.setIdempotencyKey(command.idempotencyKey());
        saved.setCreatedAt(response.receivedAt());
        events.save(saved);
        idempotencyKeys.save(idempotencyKeyService.newKey(
                command.idempotencyKey(), SCOPE, command.requestHash(), eventId.toString()));
        return response;
    }

    private Response readResponse(PmWebhookEvent event) {
        try {
            Response response = json.readValue(event.getResponseJson(), Response.class);
            return new Response(
                    response.eventId(),
                    response.provider(),
                    response.status(),
                    true,
                    response.receivedAt());
        } catch (JsonProcessingException exception) {
            throw invalid("Stored webhook response is invalid");
        }
    }

    private String writeResponse(Response response) {
        try {
            return json.writeValueAsString(response);
        } catch (JsonProcessingException exception) {
            throw invalid("Webhook response could not be stored");
        }
    }

    private PocketMoneyException invalid(String detail) {
        return new PocketMoneyException(PocketMoneyErrorCode.WEBHOOK_EVENT_INVALID, detail);
    }
}
