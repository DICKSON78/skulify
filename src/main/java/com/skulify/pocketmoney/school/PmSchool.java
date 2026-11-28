package com.skulify.pocketmoney.school;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Per-school Pocket Money policy backed by the existing pm_schools table. */
@Entity
@Table(name = "pm_schools")
@Getter
@Setter
@NoArgsConstructor
public class PmSchool {

    @Id
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "topup_fee_percent", nullable = false, precision = 6, scale = 5)
    private BigDecimal topupFeePercent;

    @Column(name = "offline_cap", nullable = false)
    private long offlineCap;

    @Column(name = "refund_window_minutes", nullable = false)
    private int refundWindowMinutes;

    @Column(name = "daily_cash_limit", nullable = false)
    private long dailyCashLimit;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency = "TZS";

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
