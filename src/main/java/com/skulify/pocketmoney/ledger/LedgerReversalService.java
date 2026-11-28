package com.skulify.pocketmoney.ledger;

import com.skulify.pocketmoney.common.PocketMoneyErrorCode;
import com.skulify.pocketmoney.common.PocketMoneyException;
import com.skulify.pocketmoney.common.PocketMoneyHashes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.example.school_wallet.common.error.Errors;
import org.example.school_wallet.common.tenant.TenantContext;
import org.example.school_wallet.security.AuthenticatedUser;
import org.example.school_wallet.security.CurrentUser;
import org.example.school_wallet.security.ResourceAccessPolicy;
import org.example.school_wallet.security.ResourceAccessPolicy.Action;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Posts equal-and-opposite entries that correct a movement without mutating history. */
@Service
@Transactional
public class LedgerReversalService {

    private static final String SCOPE = "LEDGER_REVERSAL";

    private final LedgerEntryRepository entries;
    private final LedgerService ledger;
    private final ResourceAccessPolicy accessPolicy;

    public LedgerReversalService(
            LedgerEntryRepository entries,
            LedgerService ledger,
            ResourceAccessPolicy accessPolicy) {
        this.entries = entries;
        this.ledger = ledger;
        this.accessPolicy = accessPolicy;
    }

    public LedgerResult reverse(UUID entryId, String reason, String idempotencyKey) {
        accessPolicy.require("pocket-transactions", Action.UPDATE);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new PocketMoneyException(
                    PocketMoneyErrorCode.IDEMPOTENCY_REQUIRED, "An Idempotency-Key header is required");
        }
        if (entryId == null) {
            throw invalid("A ledger entry id is required");
        }
        PmLedgerEntry selected = entries.findById(entryId)
                .orElseThrow(() -> new PocketMoneyException(
                        PocketMoneyErrorCode.INVALID_AMOUNT, "Ledger entry not found: " + entryId));
        UUID callerTenant = TenantContext.get();
        if (callerTenant != null
                && !TenantContext.SYSTEM_TENANT_ID.equals(callerTenant)
                && !callerTenant.equals(selected.getTenantId())) {
            throw Errors.forbidden("FORBIDDEN", "Record belongs to another school");
        }
        if (selected.getType() == LedgerEntryType.REVERSAL) {
            throw invalid("A reversal cannot itself be reversed");
        }

        UUID originalReference = selected.getReferenceId();
        UUID reversalReference = PocketMoneyHashes.deterministicId("REVERSAL", entryId.toString());

        // A single reference may contain several logical movements (for example
        // an opening balance and a purchase). Only the selected movement type is
        // reversed, never the unrelated postings that share the reference.
        List<PmLedgerEntry> originals = entries.findByReferenceIdOrderByCreatedAtAsc(originalReference)
                .stream()
                .filter(entry -> entry.getType() == selected.getType())
                .toList();
        if (originals.isEmpty()) {
            throw invalid("The movement has no ledger entries");
        }
        List<LedgerPosting> postings = new ArrayList<>();
        for (PmLedgerEntry original : originals) {
            Direction inverse = original.getDirection() == Direction.DEBIT ? Direction.CREDIT : Direction.DEBIT;
            postings.add(new LedgerPosting(
                    original.getWalletId(),
                    original.getAccountCode(),
                    original.getCounterAccountCode(),
                    inverse,
                    original.getAmount(),
                    LedgerEntryType.REVERSAL));
        }

        String fingerprint = originals.stream()
                .map(entry -> entry.getId().toString())
                .sorted()
                .collect(Collectors.joining("|"));
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("reversalOf", entryId.toString());
        metadata.put("businessFingerprint", "REVERSAL|" + fingerprint);
        metadata.put("reason", reason == null ? "" : reason.trim());

        UUID actor = CurrentUser.get().map(AuthenticatedUser::id).orElse(null);
        LedgerPostingRequest request = new LedgerPostingRequest(
                idempotencyKey,
                SCOPE,
                reversalReference,
                selected.getTenantId(),
                actor,
                postings,
                Map.copyOf(metadata));

        // A replay must be returned before the "already reversed" guard: the
        // correction exists precisely because the first call succeeded.
        var replay = ledger.replayIfPresent(request);
        if (replay.isPresent()) {
            return replay.get();
        }
        if (entries.existsByReferenceIdAndType(reversalReference, LedgerEntryType.REVERSAL)) {
            throw conflict("This movement has already been reversed");
        }
        return ledger.post(request);
    }

    private PocketMoneyException invalid(String detail) {
        return new PocketMoneyException(PocketMoneyErrorCode.INVALID_AMOUNT, detail);
    }

    private PocketMoneyException conflict(String detail) {
        return new PocketMoneyException(PocketMoneyErrorCode.DUPLICATE_REQUEST, detail);
    }
}
