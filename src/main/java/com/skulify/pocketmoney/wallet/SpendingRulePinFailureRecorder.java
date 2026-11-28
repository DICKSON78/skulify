package com.skulify.pocketmoney.wallet;

import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Persists PIN failure state independently from a rolled-back purchase. */
@Component
public class SpendingRulePinFailureRecorder {

    private final PmSpendingRuleRepository rules;

    public SpendingRulePinFailureRecorder(PmSpendingRuleRepository rules) {
        this.rules = rules;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(UUID walletId, int maxAttempts, long lockMinutes) {
        PmSpendingRule rule = rules.findByWalletId(walletId).orElse(null);
        if (rule == null) {
            return;
        }
        Instant now = Instant.now();
        int attempts = rule.getPinFailedAttempts() + 1;
        rule.setPinFailedAttempts(attempts);
        if (attempts >= maxAttempts) {
            rule.setPinLockedUntil(now.plusSeconds(lockMinutes * 60));
            rule.setPinFailedAttempts(0);
        }
        rule.setUpdatedAt(now);
        rules.save(rule);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void clearFailures(UUID walletId) {
        PmSpendingRule rule = rules.findByWalletId(walletId).orElse(null);
        if (rule == null) {
            return;
        }
        if (rule.getPinFailedAttempts() == 0 && rule.getPinLockedUntil() == null) {
            return;
        }
        rule.setPinFailedAttempts(0);
        rule.setPinLockedUntil(null);
        rule.setUpdatedAt(Instant.now());
        rules.save(rule);
    }
}
