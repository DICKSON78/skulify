-- Per-school policy and spending controls for the Pocket Money module.

ALTER TABLE pm_spending_rules
    ADD COLUMN IF NOT EXISTS pin_hash VARCHAR(128);

ALTER TABLE pm_purchases
    ADD COLUMN IF NOT EXISTS category VARCHAR(60);

CREATE TABLE IF NOT EXISTS pm_spending_category_limits (
    id              UUID PRIMARY KEY,
    tenant_id       UUID        NOT NULL REFERENCES tenants (id),
    wallet_id       UUID        REFERENCES pm_wallets (id) ON DELETE CASCADE,
    student_id      UUID        REFERENCES students (id) ON DELETE CASCADE,
    category        VARCHAR(60) NOT NULL,
    daily_limit     BIGINT      NOT NULL DEFAULT 0,
    weekly_limit    BIGINT      NOT NULL DEFAULT 0,
    monthly_limit   BIGINT      NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT pm_spending_category_limits_owner_check
        CHECK (wallet_id IS NOT NULL OR student_id IS NOT NULL),
    CONSTRAINT pm_spending_category_limits_values_check
        CHECK (daily_limit >= 0 AND weekly_limit >= 0 AND monthly_limit >= 0)
);

CREATE INDEX IF NOT EXISTS pm_spending_category_limits_wallet_idx
    ON pm_spending_category_limits (tenant_id, wallet_id, category);
CREATE INDEX IF NOT EXISTS pm_spending_category_limits_student_idx
    ON pm_spending_category_limits (tenant_id, student_id, category);
CREATE UNIQUE INDEX IF NOT EXISTS pm_spending_category_limits_wallet_category_key
    ON pm_spending_category_limits (wallet_id, category) WHERE wallet_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS pm_spending_category_limits_student_category_key
    ON pm_spending_category_limits (student_id, category) WHERE student_id IS NOT NULL AND wallet_id IS NULL;
