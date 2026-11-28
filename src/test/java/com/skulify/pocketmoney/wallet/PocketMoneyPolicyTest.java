package com.skulify.pocketmoney.wallet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.skulify.pocketmoney.common.PocketMoneyErrorCode;
import com.skulify.pocketmoney.common.PocketMoneyException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.example.school_wallet.SchoolWalletApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

@SpringBootTest(classes = SchoolWalletApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PocketMoneyPolicyTest {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private WalletService walletService;
    @Autowired private WalletRepository walletRepository;
    @Autowired private PmSpendingRuleRepository spendingRules;
    @Autowired private PasswordEncoder passwordEncoder;

    @Test
    void perSchoolTopupFeeOverrideIsApplied() {
        UUID tenant = newTenant("FEE-" + shortId());
        jdbc.update(
                """
                insert into pm_schools (tenant_id, topup_fee_percent, offline_cap, refund_window_minutes, daily_cash_limit, currency, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                tenant, new BigDecimal("0.05000"), 10000L, 30, 50000L, "TZS", Timestamp.from(Instant.now()), Timestamp.from(Instant.now()));

        PmWallet wallet = openWallet(tenant, 100_000L, 50_000L);
        TopUpResult result = walletService.topUp(new TopUpCommand(
                wallet.getId(), 10_000L, UUID.randomUUID(), key("fee-override"), UUID.randomUUID()));

        assertEquals(500L, result.feeAmount());
        assertEquals(9_500L, result.netAmount());
    }

    @Test
    void pinThresholdRequiresValidPin() {
        PmWallet wallet = openWallet(newTenant("PIN-" + shortId()), 100_000L, 50_000L);
        walletService.topUp(new TopUpCommand(
                wallet.getId(), 20_000L, UUID.randomUUID(), key("pin-topup"), UUID.randomUUID()));

        spendingRules.save(spendingRule(wallet.getId(), null, 5_000L, passwordEncoder.encode("1234")));

        PocketMoneyException required = assertThrows(PocketMoneyException.class, () ->
                walletService.purchase(new PurchaseCommand(
                        wallet.getId(), 6_000L, UUID.randomUUID(), UUID.randomUUID(), key("pin-missing"), UUID.randomUUID())));
        assertEquals(PocketMoneyErrorCode.PIN_REQUIRED, required.code());

        PocketMoneyException invalid = assertThrows(PocketMoneyException.class, () ->
                walletService.purchase(new PurchaseCommand(
                        wallet.getId(), 6_000L, UUID.randomUUID(), UUID.randomUUID(), key("pin-bad"),
                        UUID.randomUUID(), null, null, null, null, false, null, null, null, "9999")));
        assertEquals(PocketMoneyErrorCode.PIN_INVALID, invalid.code());

        PurchaseResult ok = walletService.purchase(new PurchaseCommand(
                wallet.getId(), 6_000L, UUID.randomUUID(), UUID.randomUUID(), key("pin-ok"),
                UUID.randomUUID(), null, null, null, null, false, null, null, null, "1234"));
        assertTrue(ok.balanceAfter() >= 0);
    }

    @Test
    void blockedCategoryIsRejected() {
        PmWallet wallet = openWallet(newTenant("CAT-" + shortId()), 100_000L, 50_000L);
        walletService.topUp(new TopUpCommand(
                wallet.getId(), 20_000L, UUID.randomUUID(), key("cat-topup"), UUID.randomUUID()));

        spendingRules.save(spendingRule(wallet.getId(), "[\"GAMES\"]", 0L, null));

        PocketMoneyException blocked = assertThrows(PocketMoneyException.class, () ->
                walletService.purchase(new PurchaseCommand(
                        wallet.getId(), 1_000L, UUID.randomUUID(), UUID.randomUUID(), key("cat-blocked"),
                        UUID.randomUUID(), null, null, null, null, false, null, null, "GAMES", null)));
        assertEquals(PocketMoneyErrorCode.CATEGORY_BLOCKED, blocked.code());
    }

    @Test
    void migrationAddsSpendingPolicyColumns() {
        Integer pinHash = jdbc.queryForObject(
                """
                select count(*) from information_schema.columns
                where upper(table_name) = 'PM_SPENDING_RULES' and upper(column_name) = 'PIN_HASH'
                """,
                Integer.class);
        Integer categoryLimits = jdbc.queryForObject(
                """
                select count(*) from information_schema.tables
                where upper(table_name) = 'PM_SPENDING_CATEGORY_LIMITS'
                """,
                Integer.class);
        assertEquals(1, pinHash);
        assertEquals(1, categoryLimits);
    }

    private PmSpendingRule spendingRule(UUID walletId, String blockedCategories, long pinThreshold, String pinHash) {
        PmSpendingRule rule = new PmSpendingRule();
        rule.setWalletId(walletId);
        rule.setDailyLimit(0L);
        rule.setPerTxnLimit(0L);
        rule.setBlockedCategories(blockedCategories);
        rule.setPinThreshold(pinThreshold);
        rule.setDailyCashLimit(0L);
        rule.setPinFailedAttempts(0);
        rule.setPinHash(pinHash);
        rule.setUpdatedAt(Instant.now());
        return rule;
    }

    private PmWallet openWallet(UUID tenant, long dailyLimit, long perTxnLimit) {
        UUID student = newStudent(tenant, "STU-" + shortId());
        return walletService.openWallet(new OpenWalletCommand(
                UUID.randomUUID(), tenant, student, key("wallet-open"), dailyLimit, dailyLimit, dailyLimit, perTxnLimit, UUID.randomUUID()));
    }

    private UUID newTenant(String code) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update(
                """
                insert into tenants (id, code, name, o_level_enabled, a_level_enabled, status, version, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id, code, "Pocket Money Test School", true, false, "ACTIVE", 0L, now, now);
        return id;
    }

    private UUID newStudent(UUID tenantId, String studentCode) {
        UUID id = UUID.randomUUID();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update(
                """
                insert into students (id, tenant_id, student_code, first_name, last_name, status, version, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                id, tenantId, studentCode, "Test", "Student", "ACTIVE", 0L, now, now);
        return id;
    }

    private String key(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
