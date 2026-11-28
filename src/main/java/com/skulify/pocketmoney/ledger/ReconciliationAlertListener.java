package com.skulify.pocketmoney.ledger;

import java.util.List;
import java.util.UUID;
import org.example.school_wallet.academic.NotificationOutbox;
import org.example.school_wallet.academic.NotificationOutboxRepository;
import org.example.school_wallet.academic.NotificationService;
import org.example.school_wallet.common.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Persists actionable in-app alerts when a cached wallet balance drifts from the ledger. */
@Component
public class ReconciliationAlertListener {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationAlertListener.class);
    private static final String SUBJECT = "Pocket Money reconciliation mismatch";
    private static final String RESOURCE = "pocket-wallets";
    private static final List<String> RECIPIENTS = List.of("TENANT_ADMIN", "HEAD_MASTER", "ACCOUNTANT");

    private final NotificationService notifications;
    private final NotificationOutboxRepository outbox;

    public ReconciliationAlertListener(
            NotificationService notifications, NotificationOutboxRepository outbox) {
        this.notifications = notifications;
        this.outbox = outbox;
    }

    @EventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onMismatch(ReconciliationMismatchEvent event) {
        log.error(
                "Pocket Money reconciliation mismatch: tenant={} wallet={} cached={} ledger={}",
                event.tenantId(),
                event.walletId(),
                event.cachedBalance(),
                event.ledgerBalance());
        UUID tenantId = event.tenantId() == null ? TenantContext.SYSTEM_TENANT_ID : event.tenantId();
        TenantContext.runAs(tenantId, () -> {
            if (outbox.existsByRelatedResourceAndRelatedIdAndSubject(
                    RESOURCE, event.walletId(), SUBJECT)) {
                return;
            }
            String body = "Wallet " + event.walletId() + " has a cached balance of "
                    + event.cachedBalance() + " TZS but the ledger total is "
                    + event.ledgerBalance() + " TZS. Review the Pocket Money ledger.";
            for (String recipient : RECIPIENTS) {
                notifications.send(NotificationOutbox.Channel.IN_APP, recipient, SUBJECT, body,
                        RESOURCE, event.walletId());
            }
        });
    }
}
