package com.skulify.pocketmoney.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.skulify.pocketmoney.common.PocketMoneyErrorCode;
import com.skulify.pocketmoney.common.PocketMoneyException;
import com.skulify.pocketmoney.webhook.WebhookDtos.Response;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.example.school_wallet.SchoolWalletApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(
        classes = SchoolWalletApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PocketMoneyWebhookTest {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private PocketMoneyWebhookService service;
    @Autowired private WebhookEventRepository events;
    @Value("${skulify.pocket-money.webhook-secret}") private String secret;

    private UUID tenantId;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update(
                """
                insert into tenants
                    (id, code, name, o_level_enabled, a_level_enabled, status, version, created_at, updated_at)
                values (?, ?, ?, true, false, 'ACTIVE', 0, ?, ?)
                """,
                tenantId,
                "WH-TEN-" + UUID.randomUUID().toString().substring(0, 8),
                "Webhook Test School",
                now,
                now);
    }

    @Test
    void webhookIsSignedRecordedOnceAndReplaysImmutably() {
        String body = "{\"eventId\":\"evt-webhook-1\",\"status\":\"SUCCESS\",\"amount\":1000}";
        String signature = sign(body);

        Response first = service.receive(
                tenantId, "mpesa", "evt-webhook-1", signature, "wh-key-1", body);
        assertFalse(first.replayed());
        assertEquals("MPESA", first.provider());
        assertEquals("SUCCESS", first.status());
        assertEquals(1, events.findAll().stream()
                .filter(event -> event.getEventId().equals("evt-webhook-1"))
                .count());

        Response replay = service.receive(
                tenantId, "mpesa", "evt-webhook-1", signature, "wh-key-1", body);
        assertTrue(replay.replayed());
        assertEquals(first.eventId(), replay.eventId());
        assertEquals(first.receivedAt(), replay.receivedAt());

        String differentBody =
                "{\"eventId\":\"evt-webhook-1\",\"status\":\"FAILED\",\"amount\":2000}";
        PocketMoneyException conflict = assertThrows(
                PocketMoneyException.class,
                () -> service.receive(
                        tenantId, "mpesa", "evt-webhook-1", sign(differentBody),
                        "wh-key-2", differentBody));
        assertEquals(PocketMoneyErrorCode.IDEMPOTENCY_CONFLICT, conflict.code());
    }

    @Test
    void invalidSignatureIsRejected() {
        PocketMoneyException error = assertThrows(
                PocketMoneyException.class,
                () -> service.receive(tenantId, "mpesa", "evt-webhook-2", "bad", "wh-key-3", "{}"));
        assertEquals(PocketMoneyErrorCode.WEBHOOK_SIGNATURE_INVALID, error.code());
    }

    private String sign(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder("sha256=");
            for (byte part : digest) {
                result.append(String.format("%02x", part));
            }
            return result.toString();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
