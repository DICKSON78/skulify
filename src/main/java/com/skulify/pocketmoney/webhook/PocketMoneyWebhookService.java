package com.skulify.pocketmoney.webhook;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.skulify.pocketmoney.common.PocketMoneyErrorCode;
import com.skulify.pocketmoney.common.PocketMoneyException;
import com.skulify.pocketmoney.common.PocketMoneyHashes;
import com.skulify.pocketmoney.webhook.WebhookDtos.Command;
import com.skulify.pocketmoney.webhook.WebhookDtos.Payload;
import com.skulify.pocketmoney.webhook.WebhookDtos.Response;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.example.school_wallet.common.tenant.TenantContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Verifies provider callbacks, then records them once through the tenant-scoped writer. */
@Service
public class PocketMoneyWebhookService {

    private static final int LOCK_STRIPES = 64;

    private final PocketMoneyWebhookWriter writer;
    private final ObjectMapper json;
    private final String secret;
    // Serialises callbacks for the same event so a concurrent duplicate sees the
    // committed row instead of racing on the unique (tenant, provider, event) key.
    private final Object[] eventLocks = new Object[LOCK_STRIPES];

    public PocketMoneyWebhookService(
            PocketMoneyWebhookWriter writer,
            ObjectMapper json,
            @Value("${skulify.pocket-money.webhook-secret:}") String secret) {
        this.writer = writer;
        this.json = json;
        this.secret = secret == null ? "" : secret.trim();
        for (int index = 0; index < LOCK_STRIPES; index++) {
            eventLocks[index] = new Object();
        }
    }

    public Response receive(
            UUID tenantId, String provider, String eventIdHeader, String signature,
            String idempotencyHeader, String rawBody) {
        if (secret.isBlank()) {
            throw new PocketMoneyException(
                    PocketMoneyErrorCode.WEBHOOK_SIGNATURE_INVALID,
                    "Pocket Money webhook secret is not configured");
        }
        if (tenantId == null || TenantContext.SYSTEM_TENANT_ID.equals(tenantId)) {
            throw invalid("Select a school for this webhook");
        }
        String providerCode = provider == null ? "" : provider.trim().toUpperCase(Locale.ROOT);
        if (providerCode.isBlank()) {
            throw invalid("A provider is required");
        }
        if (rawBody == null || rawBody.isBlank()) {
            throw invalid("A webhook payload is required");
        }
        verifySignature(rawBody, signature);
        Payload payload = parse(rawBody);
        String eventId = eventIdHeader == null || eventIdHeader.isBlank()
                ? payload.eventId() : eventIdHeader.trim();
        if (eventId == null || eventId.isBlank()) {
            throw invalid("A provider event id is required");
        }
        String payloadHash = sha256(rawBody);
        String key = idempotencyHeader == null || idempotencyHeader.isBlank()
                ? "WH-" + sha256(tenantId + "|" + providerCode + "|" + eventId)
                : idempotencyHeader.trim();
        String requestHash = sha256(
                tenantId + "|" + providerCode + "|" + eventId + "|" + payloadHash + "|" + key);
        Command command = new Command(
                tenantId, providerCode, eventId, payloadHash, key, requestHash, payload);
        Supplier<Response> store = () -> writer.store(command);
        String lockKey = tenantId + "|" + providerCode + "|" + eventId;
        Object lock = eventLocks[Math.floorMod(lockKey.hashCode(), LOCK_STRIPES)];
        synchronized (lock) {
            return TenantContext.callAs(tenantId, store);
        }
    }

    private void verifySignature(String rawBody, String signature) {
        if (signature == null || signature.isBlank()) {
            throw signatureInvalid("A webhook signature is required");
        }
        String supplied = signature.trim();
        if (supplied.toLowerCase(Locale.ROOT).startsWith("sha256=")) {
            supplied = supplied.substring(7);
        }
        byte[] expected = hmac(rawBody);
        byte[] actual;
        try {
            actual = hexToBytes(supplied);
        } catch (IllegalArgumentException exception) {
            throw signatureInvalid("Webhook signature is malformed");
        }
        if (actual.length != expected.length) {
            throw signatureInvalid("Webhook signature does not match");
        }
        int diff = 0;
        for (int index = 0; index < expected.length; index++) {
            diff |= expected[index] ^ actual[index];
        }
        if (diff != 0) {
            throw signatureInvalid("Webhook signature does not match");
        }
    }

    private byte[] hmac(String rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(rawBody.getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw signatureInvalid("Webhook signature could not be verified");
        }
    }

    private byte[] hexToBytes(String value) {
        if (value.length() % 2 != 0) {
            throw new IllegalArgumentException("Odd length");
        }
        byte[] result = new byte[value.length() / 2];
        for (int index = 0; index < result.length; index++) {
            int high = Character.digit(value.charAt(index * 2), 16);
            int low = Character.digit(value.charAt(index * 2 + 1), 16);
            if (high < 0 || low < 0) {
                throw new IllegalArgumentException("Not hexadecimal");
            }
            result[index] = (byte) ((high << 4) | low);
        }
        return result;
    }

    private Payload parse(String rawBody) {
        try {
            Payload payload = json.readValue(rawBody, Payload.class);
            return payload == null ? new Payload(null, null, null, null, null, null) : payload;
        } catch (JsonProcessingException exception) {
            throw invalid("Webhook payload must be valid JSON");
        }
    }

    private String sha256(String value) {
        return PocketMoneyHashes.rawSha256(value);
    }

    private PocketMoneyException invalid(String detail) {
        return new PocketMoneyException(PocketMoneyErrorCode.WEBHOOK_EVENT_INVALID, detail);
    }

    private PocketMoneyException signatureInvalid(String detail) {
        return new PocketMoneyException(PocketMoneyErrorCode.WEBHOOK_SIGNATURE_INVALID, detail);
    }
}
