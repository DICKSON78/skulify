package com.skulify.pocketmoney.api;

import java.time.Instant;
import java.util.UUID;

/** Request and response shapes for the ledger-backed Pocket Money API. */
public final class PocketMoneyApiDtos {

    private PocketMoneyApiDtos() {
    }

    public record OpenWalletRequest(
            UUID studentId,
            Long dailyLimit,
            Long weeklyLimit,
            Long monthlyLimit,
            Long perTransactionLimit) {
    }

    public record TopUpRequest(
            UUID studentId,
            UUID walletId,
            long amount,
            String provider,
            String providerReference) {
    }

    public record WalletResponse(
            UUID id,
            UUID studentId,
            long balance,
            String currency,
            String status,
            long dailyLimit,
            long weeklyLimit,
            long monthlyLimit,
            long perTransactionLimit) {
    }

    public record TopUpResponse(
            UUID id,
            UUID walletId,
            long grossAmount,
            long feeAmount,
            long netAmount,
            String currency,
            String provider,
            String providerReference,
            String status,
            Long balanceAfter,
            boolean replayed,
            Instant createdAt,
            Instant updatedAt) {
    }

    public record LedgerEntryResponse(
            UUID id,
            UUID walletId,
            UUID referenceId,
            String type,
            String direction,
            long amount,
            String currency,
            Long balanceAfter,
            String accountCode,
            String counterAccountCode,
            String idempotencyKey,
            Instant createdAt) {
    }

    public record ReconciliationResponse(
            UUID walletId,
            long cachedBalance,
            long ledgerBalance,
            long difference,
            boolean healthy) {
    }

    public record IssueCardRequest(UUID studentId, String cardUid) {
    }

    public record ReverseLedgerRequest(UUID entryId, String reason) {
    }

    /**
     * {@code uid} and {@code uidLabel} are both masked display labels derived
     * from the stored SHA-256 hash. They are never the raw sensor identifier.
     */
    public record CardResponse(
            UUID id,
            UUID studentId,
            UUID walletId,
            String uid,
            String uidLabel,
            String status,
            Instant issuedAt) {
        public CardResponse(
                UUID id,
                UUID studentId,
                UUID walletId,
                String uid,
                String status,
                Instant issuedAt) {
            this(id, studentId, walletId, uid, uid, status, issuedAt);
        }
    }

    public record MerchantRequest(String code, String name, String category) {
    }

    public record MerchantResponse(UUID id, String code, String name, String category) {
    }

    public record TerminalRequest(String merchantCode, String code, String deviceKey) {
    }

    public record TerminalResponse(
            UUID id,
            String code,
            String merchantCode,
            String status,
            Instant lastSeenAt) {
    }

    public record PurchaseRequest(
            UUID studentId,
            String cardUid,
            String terminalCode,
            String deviceKey,
            long amount,
            String items,
            boolean offline,
            String nonce,
            Instant requestTimestamp,
            String category,
            String pin) {
        public PurchaseRequest(
                UUID studentId,
                String cardUid,
                String terminalCode,
                String deviceKey,
                long amount,
                String items,
                boolean offline,
                String nonce,
                Instant requestTimestamp) {
            this(studentId, cardUid, terminalCode, deviceKey, amount, items, offline, nonce, requestTimestamp,
                    null, null);
        }
    }

    public record PurchaseResponse(
            UUID id,
            UUID walletId,
            UUID referenceId,
            long amount,
            String currency,
            String status,
            long balanceAfter,
            boolean replayed,
            String items,
            Instant createdAt) {
    }

    public record WalletLimitsRequest(
            Long dailyLimit,
            Long weeklyLimit,
            Long monthlyLimit,
            Long perTransactionLimit) {
    }

    public record SchoolSettingsResponse(
            UUID tenantId,
            java.math.BigDecimal topupFeePercent,
            long offlineCap,
            int refundWindowMinutes,
            long dailyCashLimit,
            String currency) {
    }

    public record UpdateSchoolSettingsRequest(
            java.math.BigDecimal topupFeePercent,
            Long offlineCap,
            Integer refundWindowMinutes,
            Long dailyCashLimit,
            String currency) {
    }
}
