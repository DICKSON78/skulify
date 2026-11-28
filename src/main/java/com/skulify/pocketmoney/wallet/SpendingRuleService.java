package com.skulify.pocketmoney.wallet;

import com.skulify.pocketmoney.common.PocketMoneyErrorCode;
import com.skulify.pocketmoney.common.PocketMoneyException;
import com.skulify.pocketmoney.ledger.Direction;
import com.skulify.pocketmoney.ledger.LedgerEntryRepository;
import com.skulify.pocketmoney.ledger.LedgerEntryType;
import com.skulify.pocketmoney.purchase.PmPurchaseRepository;
import com.skulify.pocketmoney.school.SchoolPocketMoneySettings;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** Enforces wallet spending rules while the wallet row is locked by the caller. */
@Service
public class SpendingRuleService {

    private static final int MAX_PIN_ATTEMPTS = 5;
    private static final long PIN_LOCK_MINUTES = 15L;
    private static final List<LedgerEntryType> SPENDING_TYPES = List.of(
            LedgerEntryType.PURCHASE, LedgerEntryType.REFUND, LedgerEntryType.REVERSAL);

    private final PmSpendingRuleRepository rules;
    private final PmSpendingCategoryLimitRepository categoryLimits;
    private final LedgerEntryRepository ledgerEntries;
    private final PmPurchaseRepository purchases;
    private final ObjectMapper objectMapper;
    private final PasswordEncoder passwordEncoder;
    private final SpendingRulePinFailureRecorder pinFailureRecorder;

    public SpendingRuleService(
            PmSpendingRuleRepository rules,
            PmSpendingCategoryLimitRepository categoryLimits,
            LedgerEntryRepository ledgerEntries,
            PmPurchaseRepository purchases,
            ObjectMapper objectMapper,
            PasswordEncoder passwordEncoder,
            SpendingRulePinFailureRecorder pinFailureRecorder) {
        this.rules = rules;
        this.categoryLimits = categoryLimits;
        this.ledgerEntries = ledgerEntries;
        this.purchases = purchases;
        this.objectMapper = objectMapper;
        this.passwordEncoder = passwordEncoder;
        this.pinFailureRecorder = pinFailureRecorder;
    }

    public void enforcePurchase(
            PmWallet wallet,
            long amount,
            String category,
            String pin,
            boolean offline,
            SchoolPocketMoneySettings schoolSettings) {
        if (offline && schoolSettings != null && amount > schoolSettings.offlineCap()) {
            throw new PocketMoneyException(
                    PocketMoneyErrorCode.LIMIT_EXCEEDED, "Offline purchase exceeds the offline cap");
        }

        // The wallet row itself is locked by the caller; a second lock here would
        // block the REQUIRES_NEW PIN-failure recorder on the same rule row.
        PmSpendingRule rule = rules.findByWalletId(wallet.getId()).orElse(null);
        enforcePerTransactionLimit(wallet, rule, amount);
        enforceWalletPeriodLimits(wallet, rule, amount);
        enforceCategoryRules(wallet, rule, amount, category);
        enforcePin(rule, amount, pin);
    }

    private void enforcePerTransactionLimit(PmWallet wallet, PmSpendingRule rule, long amount) {
        if (wallet.getPerTxnLimit() > 0 && amount > wallet.getPerTxnLimit()) {
            throw new PocketMoneyException(
                    PocketMoneyErrorCode.LIMIT_EXCEEDED, "Purchase exceeds the per-transaction limit");
        }
        if (rule != null && rule.getPerTxnLimit() > 0 && amount > rule.getPerTxnLimit()) {
            throw new PocketMoneyException(
                    PocketMoneyErrorCode.LIMIT_EXCEEDED, "Purchase exceeds the per-transaction limit");
        }
    }

    private void enforceWalletPeriodLimits(PmWallet wallet, PmSpendingRule rule, long amount) {
        Instant now = Instant.now();
        long dailyLimit = effectiveLimit(rule == null ? 0L : rule.getDailyLimit(), wallet.getDailyLimit());
        long weeklyLimit = wallet.getWeeklyLimit();
        long monthlyLimit = wallet.getMonthlyLimit();

        if (dailyLimit > 0) {
            long spent = ledgerEntries.sumDailySpend(
                    wallet.getId(), startOfDay(now), SPENDING_TYPES, Direction.DEBIT);
            if (addExact(spent, amount) > dailyLimit) {
                throw new PocketMoneyException(
                        PocketMoneyErrorCode.LIMIT_EXCEEDED, "Purchase exceeds the daily spending limit");
            }
        }
        if (weeklyLimit > 0) {
            long spent = ledgerEntries.sumDailySpend(
                    wallet.getId(), startOfWeek(now), SPENDING_TYPES, Direction.DEBIT);
            if (addExact(spent, amount) > weeklyLimit) {
                throw new PocketMoneyException(
                        PocketMoneyErrorCode.LIMIT_EXCEEDED, "Purchase exceeds the weekly spending limit");
            }
        }
        if (monthlyLimit > 0) {
            long spent = ledgerEntries.sumDailySpend(
                    wallet.getId(), startOfMonth(now), SPENDING_TYPES, Direction.DEBIT);
            if (addExact(spent, amount) > monthlyLimit) {
                throw new PocketMoneyException(
                        PocketMoneyErrorCode.LIMIT_EXCEEDED, "Purchase exceeds the monthly spending limit");
            }
        }
    }

    private void enforceCategoryRules(PmWallet wallet, PmSpendingRule rule, long amount, String category) {
        String normalizedCategory = normalizeCategory(category);
        if (rule != null && normalizedCategory != null) {
            Set<String> blocked = blockedCategories(rule);
            if (blocked.contains(normalizedCategory)) {
                throw new PocketMoneyException(
                        PocketMoneyErrorCode.CATEGORY_BLOCKED, "Category is blocked for this wallet");
            }
        }
        if (normalizedCategory == null) {
            return;
        }
        List<PmSpendingCategoryLimit> limits = categoryLimits.findByWalletIdAndCategoryIgnoreCase(
                wallet.getId(), normalizedCategory);
        if (limits.isEmpty()) {
            limits = categoryLimits.findByStudentIdAndCategoryIgnoreCaseAndWalletIdIsNull(
                    wallet.getStudentId(), normalizedCategory);
        }
        if (limits.isEmpty()) {
            return;
        }
        Instant now = Instant.now();
        for (PmSpendingCategoryLimit limit : limits) {
            if (limit.getDailyLimit() > 0) {
                long spent = purchases.sumApprovedCategorySpendSince(wallet.getId(), normalizedCategory, startOfDay(now));
                if (addExact(spent, amount) > limit.getDailyLimit()) {
                    throw new PocketMoneyException(
                            PocketMoneyErrorCode.CATEGORY_LIMIT_EXCEEDED,
                            "Purchase exceeds the category daily limit");
                }
            }
            if (limit.getWeeklyLimit() > 0) {
                long spent = purchases.sumApprovedCategorySpendSince(wallet.getId(), normalizedCategory, startOfWeek(now));
                if (addExact(spent, amount) > limit.getWeeklyLimit()) {
                    throw new PocketMoneyException(
                            PocketMoneyErrorCode.CATEGORY_LIMIT_EXCEEDED,
                            "Purchase exceeds the category weekly limit");
                }
            }
            if (limit.getMonthlyLimit() > 0) {
                long spent = purchases.sumApprovedCategorySpendSince(wallet.getId(), normalizedCategory, startOfMonth(now));
                if (addExact(spent, amount) > limit.getMonthlyLimit()) {
                    throw new PocketMoneyException(
                            PocketMoneyErrorCode.CATEGORY_LIMIT_EXCEEDED,
                            "Purchase exceeds the category monthly limit");
                }
            }
        }
    }

    private void enforcePin(PmSpendingRule rule, long amount, String pin) {
        if (rule == null || rule.getPinThreshold() <= 0 || amount < rule.getPinThreshold()) {
            return;
        }
        Instant now = Instant.now();
        if (rule.getPinLockedUntil() != null && rule.getPinLockedUntil().isAfter(now)) {
            throw new PocketMoneyException(PocketMoneyErrorCode.PIN_LOCKED, "Wallet PIN is temporarily locked");
        }
        if (rule.getPinHash() == null || rule.getPinHash().isBlank()) {
            throw new PocketMoneyException(PocketMoneyErrorCode.PIN_REQUIRED, "A wallet PIN is required for this purchase");
        }
        if (pin == null || pin.isBlank()) {
            throw new PocketMoneyException(PocketMoneyErrorCode.PIN_REQUIRED, "A wallet PIN is required for this purchase");
        }
        if (!passwordEncoder.matches(pin, rule.getPinHash())) {
            pinFailureRecorder.recordFailure(rule.getWalletId(), MAX_PIN_ATTEMPTS, PIN_LOCK_MINUTES);
            throw new PocketMoneyException(PocketMoneyErrorCode.PIN_INVALID, "Wallet PIN is invalid");
        }
        if (rule.getPinFailedAttempts() != 0 || rule.getPinLockedUntil() != null) {
            rule.setPinFailedAttempts(0);
            rule.setPinLockedUntil(null);
            rule.setUpdatedAt(now);
            rules.save(rule);
        }
    }

    private Set<String> blockedCategories(PmSpendingRule rule) {
        String raw = rule.getBlockedCategories();
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        try {
            if (raw.trim().startsWith("[")) {
                List<String> values = objectMapper.readValue(raw, new TypeReference<List<String>>() {});
                return values.stream()
                        .filter(v -> v != null && !v.isBlank())
                        .map(this::normalizeCategory)
                        .filter(v -> v != null)
                        .collect(Collectors.toSet());
            }
        } catch (Exception ignored) {
            // Fall through to simple parsing.
        }
        return java.util.Arrays.stream(raw.split(","))
                .map(this::normalizeCategory)
                .filter(v -> v != null)
                .collect(Collectors.toSet());
    }

    private String normalizeCategory(String category) {
        if (category == null || category.isBlank()) {
            return null;
        }
        return category.trim().toUpperCase(Locale.ROOT);
    }

    private long effectiveLimit(long ruleLimit, long walletLimit) {
        if (ruleLimit > 0 && walletLimit > 0) {
            return Math.min(ruleLimit, walletLimit);
        }
        if (ruleLimit > 0) {
            return ruleLimit;
        }
        return walletLimit;
    }

    private Instant startOfDay(Instant now) {
        return LocalDate.ofInstant(now, ZoneOffset.UTC).atStartOfDay().toInstant(ZoneOffset.UTC);
    }

    private Instant startOfWeek(Instant now) {
        LocalDate date = LocalDate.ofInstant(now, ZoneOffset.UTC);
        LocalDate monday = date.minusDays((long) date.getDayOfWeek().getValue() - 1L);
        return monday.atStartOfDay().toInstant(ZoneOffset.UTC);
    }

    private Instant startOfMonth(Instant now) {
        LocalDate date = LocalDate.ofInstant(now, ZoneOffset.UTC);
        return date.withDayOfMonth(1).atStartOfDay().toInstant(ZoneOffset.UTC);
    }

    private long addExact(long left, long right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException exception) {
            throw new PocketMoneyException(PocketMoneyErrorCode.INVALID_AMOUNT, "money amount overflow");
        }
    }
}
