package com.skulify.pocketmoney.wallet;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Per-wallet spending controls. Source of truth for purchase enforcement. */
@Entity
@Table(name = "pm_spending_rules")
@Getter
@Setter
@NoArgsConstructor
public class PmSpendingRule {

    @Id
    @Column(name = "wallet_id", nullable = false)
    private UUID walletId;

    @Column(name = "daily_limit", nullable = false)
    private long dailyLimit;

    @Column(name = "per_txn_limit", nullable = false)
    private long perTxnLimit;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "blocked_categories")
    private String blockedCategories;

    @Column(name = "pin_threshold", nullable = false)
    private long pinThreshold;

    @Column(name = "daily_cash_limit", nullable = false)
    private long dailyCashLimit;

    @Column(name = "pin_failed_attempts", nullable = false)
    private int pinFailedAttempts;

    @Column(name = "pin_locked_until")
    private Instant pinLockedUntil;

    @Column(name = "pin_hash", length = 128)
    private String pinHash;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
