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

/** Category spending caps for a wallet or student. */
@Entity
@Table(name = "pm_spending_category_limits")
@Getter
@Setter
@NoArgsConstructor
public class PmSpendingCategoryLimit {

    @Id
    @Column(name = "id", nullable = false)
    private UUID id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(name = "wallet_id")
    private UUID walletId;

    @Column(name = "student_id")
    private UUID studentId;

    @Column(name = "category", nullable = false, length = 60)
    private String category;

    @Column(name = "daily_limit", nullable = false)
    private long dailyLimit;

    @Column(name = "weekly_limit", nullable = false)
    private long weeklyLimit;

    @Column(name = "monthly_limit", nullable = false)
    private long monthlyLimit;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
