package org.example.school_wallet.operations;

import com.skulify.pocketmoney.common.PocketMoneyErrorCode;
import com.skulify.pocketmoney.common.PocketMoneyException;
import com.skulify.pocketmoney.common.PocketMoneyHashes;
import com.skulify.pocketmoney.ledger.AccountCode;
import com.skulify.pocketmoney.ledger.Direction;
import com.skulify.pocketmoney.ledger.LedgerEntryType;
import com.skulify.pocketmoney.ledger.LedgerPosting;
import com.skulify.pocketmoney.ledger.LedgerPostingRequest;
import com.skulify.pocketmoney.ledger.LedgerResult;
import com.skulify.pocketmoney.ledger.LedgerService;
import com.skulify.pocketmoney.wallet.PmWallet;
import com.skulify.pocketmoney.wallet.WalletRepository;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.example.school_wallet.academic.Student;
import org.example.school_wallet.common.error.Errors;
import org.example.school_wallet.common.tenant.TenantContext;
import org.example.school_wallet.security.AuthenticatedUser;
import org.example.school_wallet.security.CurrentUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Parent-controlled pocket money on a school card.
 *
 * <p>The card UID is read by an NFC/RFID/QR terminal at the school store. Every
 * top-up and purchase is an immutable ledger row; the card balance is derived
 * from those postings and can always be reconciled against terminal references.
 */
@Service
@Transactional
public class PocketMoneyService {

    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final String CHARGE_SCOPE = "LEGACY_POS_CHARGE";
    private static final String REFUND_SCOPE = "LEGACY_POS_REFUND";

    private final EntityManager em;
    private final OperationsSupport support;
    private final WalletRepository wallets;
    private final LedgerService ledger;

    public PocketMoneyService(
            EntityManager em,
            OperationsSupport support,
            WalletRepository wallets,
            LedgerService ledger) {
        this.em = em;
        this.support = support;
        this.wallets = wallets;
        this.ledger = ledger;
    }

    public PocketCard issueCard(Map<String, Object> body) {
        UUID studentId = support.uuid(body.get("studentId"));
        String uid = support.text(body.get("cardUid"));
        if (uid.isEmpty()) {
            uid = "CARD-" + UUID.randomUUID().toString().substring(0, 10).toUpperCase();
        }
        if (findCardByUid(uid) != null) {
            throw Errors.conflict("DUPLICATE_CARD", "Card UID already exists");
        }
        Student student = support.student(studentId);

        PocketCard card = new PocketCard();
        card.setCardUid(uid);
        card.setStudentId(studentId);
        card.setBalance(support.amount(body.get("balance"), ZERO));
        card.setDailyLimit(support.amount(body.get("dailyLimit"), ZERO));
        card.setWeeklyLimit(support.amount(body.get("weeklyLimit"), ZERO));
        card.setMonthlyLimit(support.amount(body.get("monthlyLimit"), ZERO));
        card.setStatus(PocketCard.Status.ACTIVE);
        card.setIssuedAt(support.now());
        em.persist(card);

        support.audit("POCKET_CARD_ISSUED", "POCKET_CARDS", card.getId(),
                Map.of("studentCode", student.getStudentCode(), "cardUid", uid));
        support.notifyGuardian(
                student,
                "Pocket money card issued",
                "Card " + uid + " is ready for use at the school store.",
                "pocket-cards",
                card.getId());
        return card;
    }

    public PocketCard card(UUID cardId) {
        PocketCard card = find(PocketCard.class, cardId);
        support.requireVisibleStudent(card.getStudentId());
        return card;
    }

    public Map<String, Object> balance(UUID cardId) {
        PocketCard card = card(cardId);
        Instant now = Instant.now();
        Map<String, Object> result = new HashMap<>();
        result.put("cardId", card.getId());
        result.put("studentId", card.getStudentId());
        result.put("balance", card.getBalance());
        result.put("dailyLimit", card.getDailyLimit());
        result.put("weeklyLimit", card.getWeeklyLimit());
        result.put("monthlyLimit", card.getMonthlyLimit());
        result.put("spentToday", spent(card.getId(), startOfDay(now), null));
        result.put("spentThisWeek", spent(card.getId(), startOfWeek(now), null));
        result.put("spentThisMonth", spent(card.getId(), startOfMonth(now), null));
        result.put("limits", limits(card.getId()));
        return result;
    }

    public PocketTransaction topUp(UUID cardId, Map<String, Object> body) {
        PocketCard card = card(cardId);
        support.requireVisibleStudent(card.getStudentId());
        if (card.getStatus() == PocketCard.Status.LOST
                || card.getStatus() == PocketCard.Status.CLOSED) {
            throw Errors.badRequest("CARD_NOT_ACTIVE", "Card cannot be topped up");
        }
        BigDecimal amount = support.amount(body.get("amount"), ZERO);
        if (amount.compareTo(ZERO) <= 0) {
            throw Errors.badRequest("INVALID_AMOUNT", "Top-up amount must be greater than zero");
        }
        String providerReference = support.text(body.get("providerReference"));
        if (!providerReference.isEmpty()) {
            PocketTransaction existing = findByProviderReference(providerReference);
            if (existing != null) {
                return existing;
            }
        }

        PocketTransaction txn = newTransaction(
                card,
                PocketTransaction.Type.TOPUP,
                amount,
                support.text(body.get("category")).isEmpty() ? "TOPUP" : support.text(body.get("category")),
                card.getBalance().add(amount),
                null,
                null,
                1,
                providerReference,
                "Parent/office top-up");
        em.persist(txn);
        card.setBalance(card.getBalance().add(amount));
        em.merge(card);

        support.audit("POCKET_TOPUP", "POCKET_TRANSACTIONS", txn.getId(), Map.of("amount", amount));
        support.notifyGuardian(
                support.student(card.getStudentId()),
                "Pocket money top-up",
                amount + " TZS was added to card " + card.getCardUid() + ". New balance: "
                        + card.getBalance() + " TZS.",
                "pocket-cards",
                card.getId());
        return txn;
    }

    /** Starts a mobile-money USSD push. The balance moves only after approval. */
    public PocketTransaction requestTopUp(UUID cardId, Map<String, Object> body) {
        PocketCard card = card(cardId);
        BigDecimal amount = support.amount(body.get("amount"), ZERO);
        if (amount.compareTo(ZERO) <= 0) {
            throw Errors.badRequest("INVALID_AMOUNT", "Top-up amount must be greater than zero");
        }
        String providerReference = support.text(body.get("providerReference"));
        PocketTransaction existing = providerReference.isEmpty()
                ? null
                : findByProviderReference(providerReference);
        if (existing != null) {
            return existing;
        }

        Student student = support.student(card.getStudentId());
        PocketTransaction txn = newTransaction(
                card,
                PocketTransaction.Type.TOPUP,
                amount,
                "TOPUP",
                card.getBalance(),
                null,
                null,
                1,
                providerReference,
                "Mobile money USSD push awaiting parent approval");
        txn.setStatus(PocketTransaction.Status.PENDING);
        em.persist(txn);
        support.audit("POCKET_USSD_PUSH_SENT", "POCKET_TRANSACTIONS", txn.getId(),
                Map.of("amount", amount, "cardUid", card.getCardUid()));
        support.notifyGuardian(
                student,
                "Approve pocket money top-up",
                "A USSD prompt for " + amount + " TZS was sent to your phone. "
                        + "Approve it to load card " + card.getCardUid() + ".",
                "pocket-cards",
                card.getId());
        return txn;
    }

    public PocketTransaction decideTopUp(UUID transactionId, boolean approve) {
        PocketTransaction txn = find(PocketTransaction.class, transactionId);
        if (txn == null || txn.getType() != PocketTransaction.Type.TOPUP) {
            throw Errors.notFound("TOPUP_NOT_FOUND", "Top-up request not found");
        }
        support.requireVisibleStudent(txn.getStudentId());
        if (txn.getStatus() != PocketTransaction.Status.PENDING) {
            throw Errors.badRequest("ALREADY_DECIDED", "This top-up was already decided");
        }
        PocketCard card = find(PocketCard.class, txn.getCardId());
        Student student = support.student(txn.getStudentId());
        if (approve) {
            BigDecimal balance = card.getBalance() == null ? ZERO : card.getBalance();
            BigDecimal updated = balance.add(txn.getAmount());
            txn.setStatus(PocketTransaction.Status.POSTED);
            txn.setBalanceAfter(updated);
            txn.setDescription("Mobile money USSD push approved");
            card.setBalance(updated);
            em.merge(card);
            support.audit("POCKET_USSD_PUSH_APPROVED", "POCKET_TRANSACTIONS", txn.getId(),
                    Map.of("amount", txn.getAmount()));
            support.notifyGuardian(
                    student,
                    "Pocket money loaded",
                    txn.getAmount() + " TZS is now on card " + card.getCardUid()
                            + ". New balance: " + updated + " TZS.",
                    "pocket-cards",
                    card.getId());
        } else {
            txn.setStatus(PocketTransaction.Status.FAILED);
            txn.setDescription("Mobile money USSD push declined");
            support.audit("POCKET_USSD_PUSH_DECLINED", "POCKET_TRANSACTIONS", txn.getId(),
                    Map.of("amount", txn.getAmount()));
        }
        em.merge(txn);
        return txn;
    }

    /** Finds the active Haba card linked to a student. */
    public PocketCard activeCard(UUID studentId) {
        return em.createQuery(
                        """
                        select c from PocketCard c
                        where c.studentId = :studentId and c.status = 'ACTIVE'
                        order by c.createdAt desc
                        """,
                        PocketCard.class)
                .setParameter("studentId", studentId)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    /** Debits the card when a guardian approves a teacher's cash request. */
    public PocketTransaction cashOut(UUID cardId, BigDecimal amount, String description) {
        PocketCard card = card(cardId);
        BigDecimal balance = card.getBalance() == null ? ZERO : card.getBalance();
        if (amount.compareTo(balance) > 0) {
            throw Errors.conflict("INSUFFICIENT_BALANCE", "Insufficient pocket money balance");
        }
        BigDecimal updated = balance.subtract(amount);
        PocketTransaction txn = newTransaction(
                card,
                PocketTransaction.Type.CASH_OUT,
                amount,
                "CASH",
                updated,
                null,
                null,
                1,
                null,
                description);
        em.persist(txn);
        card.setBalance(updated);
        em.merge(card);
        support.audit("POCKET_CASH_OUT", "POCKET_TRANSACTIONS", txn.getId(),
                Map.of("amount", amount));
        return txn;
    }

    public Map<String, Object> setLimits(UUID cardId, Map<String, Object> body) {
        PocketCard card = card(cardId);
        support.requireVisibleStudent(card.getStudentId());
        String category = support.text(body.get("category"));
        if (category.isEmpty()) {
            if (body.containsKey("dailyLimit")) {
                card.setDailyLimit(support.amount(body.get("dailyLimit"), ZERO));
            }
            if (body.containsKey("weeklyLimit")) {
                card.setWeeklyLimit(support.amount(body.get("weeklyLimit"), ZERO));
            }
            if (body.containsKey("monthlyLimit")) {
                card.setMonthlyLimit(support.amount(body.get("monthlyLimit"), ZERO));
            }
            em.merge(card);
        } else {
            SpendingLimit limit = em.createQuery(
                            """
                            select l from SpendingLimit l
                            where l.cardId = :cardId and l.category = :category
                            """,
                            SpendingLimit.class)
                    .setParameter("cardId", cardId)
                    .setParameter("category", category)
                    .getResultStream()
                    .findFirst()
                    .orElseGet(SpendingLimit::new);
            if (limit.getId() == null) {
                limit.setCardId(cardId);
                limit.setStudentId(card.getStudentId());
                limit.setCategory(category);
                em.persist(limit);
            }
            if (body.containsKey("dailyLimit")) {
                limit.setDailyLimit(support.amount(body.get("dailyLimit"), ZERO));
            }
            if (body.containsKey("weeklyLimit")) {
                limit.setWeeklyLimit(support.amount(body.get("weeklyLimit"), ZERO));
            }
            if (body.containsKey("monthlyLimit")) {
                limit.setMonthlyLimit(support.amount(body.get("monthlyLimit"), ZERO));
            }
            limit.setActive(!Boolean.FALSE.equals(body.get("active")));
        }
        support.audit("POCKET_LIMITS_UPDATED", "POCKET_CARDS", cardId, body);
        return balance(cardId);
    }

    /**
     * Compatibility overload for internal callers that have no HTTP header. Every
     * call still carries a fresh idempotency key into the ledger, so no write is
     * unguarded; HTTP callers must supply the key explicitly.
     */
    public PocketTransaction charge(Map<String, Object> body) {
        return charge(body, UUID.randomUUID().toString());
    }

    public PocketTransaction charge(Map<String, Object> body, String idempotencyKey) {
        requireIdempotencyKey(idempotencyKey);
        String uid = support.text(body.get("cardUid"));
        PocketCard card = uid.isEmpty()
                ? find(PocketCard.class, support.uuid(body.get("cardId")))
                : findCardByUid(uid);
        if (card == null) {
            throw Errors.notFound("CARD_NOT_FOUND", "Card not found");
        }
        if (card.getStatus() != PocketCard.Status.ACTIVE) {
            throw Errors.badRequest("CARD_NOT_ACTIVE", "Card is not active");
        }

        Student student = support.student(card.getStudentId());
        UUID walletId = deterministicWalletId(student.getId());
        PmWallet wallet = wallets.findById(walletId)
                .orElseGet(() -> wallets.findByStudentId(student.getId()).orElse(null));
        boolean newWallet = wallet == null;
        UUID tenantId = student.getTenantId() == null ? TenantContext.require() : student.getTenantId();
        UUID referenceId = PocketMoneyHashes.deterministicId(CHARGE_SCOPE, idempotencyKey);
        Map<String, String> metadata = chargeMetadata(walletId, body);

        // Replay before re-reading stock, price or spending limits: the stored
        // result is authoritative once the key has been committed.
        LedgerPostingRequest replayProbe = new LedgerPostingRequest(
                idempotencyKey, CHARGE_SCOPE, referenceId, tenantId, actorId(), List.of(), metadata);
        var replay = ledger.replayIfPresent(replayProbe);
        if (replay.isPresent()) {
            return replayedTransaction(
                    replay.get(), walletId, PocketTransaction.Type.PURCHASE, "Store purchase");
        }

        String providerReference = support.text(body.get("providerReference"));
        if (!providerReference.isEmpty()) {
            PocketTransaction existing = findByProviderReference(providerReference);
            if (existing != null) {
                return existing;
            }
        }
        UUID terminalId = null;
        String terminalCode = support.text(body.get("terminalCode"));
        if (!terminalCode.isEmpty()) {
            StoreTerminal terminal = em.createQuery(
                            "select t from StoreTerminal t where t.code = :code", StoreTerminal.class)
                    .setParameter("code", terminalCode)
                    .getResultStream()
                    .findFirst()
                    .orElseThrow(() -> Errors.notFound("TERMINAL_NOT_FOUND", "Terminal not found"));
            if (terminal.getStatus() != StoreTerminal.Status.ACTIVE) {
                throw Errors.badRequest("TERMINAL_INACTIVE", "Terminal is not active");
            }
            terminal.setLastSeenAt(support.now());
            terminalId = terminal.getId();
        }

        UUID itemId = support.uuid(body.get("storeItemId"));
        StoreItem item = find(StoreItem.class, itemId);
        if (item == null || !item.isActive()) {
            throw Errors.badRequest("ITEM_INACTIVE", "Store item is not active");
        }
        int quantity = support.integer(body.get("quantity"), 1);
        if (quantity <= 0) {
            throw Errors.badRequest("INVALID_QUANTITY", "Quantity must be greater than zero");
        }
        if (item.getStockQuantity() < quantity) {
            throw Errors.conflict("OUT_OF_STOCK", "Not enough stock for " + item.getName());
        }
        BigDecimal amount = item.getPrice().multiply(BigDecimal.valueOf(quantity));
        String category = item.getCategory() == null || item.getCategory().isBlank()
                ? "GENERAL"
                : item.getCategory();

        BigDecimal balance = card.getBalance() == null ? ZERO : card.getBalance();
        if (amount.compareTo(balance) > 0) {
            throw Errors.conflict("INSUFFICIENT_BALANCE", "Insufficient pocket money balance");
        }
        Instant now = Instant.now();
        checkLimit("daily", card.getDailyLimit(), spent(card.getId(), startOfDay(now), category), amount);
        checkLimit("weekly", card.getWeeklyLimit(), spent(card.getId(), startOfWeek(now), category), amount);
        checkLimit("monthly", card.getMonthlyLimit(), spent(card.getId(), startOfMonth(now), category), amount);
        SpendingLimit categoryLimit = em.createQuery(
                        """
                        select l from SpendingLimit l
                        where l.cardId = :cardId and l.category = :category and l.active = true
                        """,
                        SpendingLimit.class)
                .setParameter("cardId", card.getId())
                .setParameter("category", category)
                .getResultStream()
                .findFirst()
                .orElse(null);
        if (categoryLimit != null) {
            checkLimit("category daily", categoryLimit.getDailyLimit(),
                    spent(card.getId(), startOfDay(now), category), amount);
            checkLimit("category weekly", categoryLimit.getWeeklyLimit(),
                    spent(card.getId(), startOfWeek(now), category), amount);
        }

        List<LedgerPosting> postings = new ArrayList<>();
        if (newWallet) {
            wallet = seedWallet(walletId, tenantId, student, card, balance, postings);
        } else {
            topUpToCardBalance(wallet, balance, postings);
        }
        long amountShillings = wholeShillings(amount);
        postings.add(LedgerPosting.walletPosting(
                walletId, Direction.DEBIT, amountShillings, LedgerEntryType.PURCHASE,
                AccountCode.SHOP_SETTLEMENT));
        postings.add(LedgerPosting.clearingPosting(
                AccountCode.SHOP_SETTLEMENT, Direction.CREDIT, amountShillings,
                LedgerEntryType.PURCHASE, AccountCode.STUDENT_WALLET));

        LedgerResult result = ledger.post(new LedgerPostingRequest(
                idempotencyKey, CHARGE_SCOPE, referenceId, tenantId, actorId(), postings, metadata));
        BigDecimal updated = BigDecimal.valueOf(
                result.balanceAfterByWallet().getOrDefault(walletId, wallet.getBalance()));

        PocketTransaction txn = newTransaction(
                card,
                PocketTransaction.Type.PURCHASE,
                amount,
                category,
                updated,
                terminalId,
                item.getId(),
                quantity,
                providerReference,
                "Store purchase: " + item.getName());
        txn.setReference(movementReference(referenceId));
        em.persist(txn);
        card.setBalance(updated);
        em.merge(card);
        item.setStockQuantity(item.getStockQuantity() - quantity);
        em.merge(item);

        BigDecimal warningLevel = card.getDailyLimit() == null
                ? ZERO
                : card.getDailyLimit().multiply(BigDecimal.valueOf(0.2));
        if (card.getBalance().compareTo(warningLevel) <= 0) {
            support.notifyGuardian(
                    student,
                    "Low pocket money balance",
                    "Card " + card.getCardUid() + " has " + card.getBalance()
                            + " TZS left after a purchase of " + amount + " TZS.",
                    "pocket-cards",
                    card.getId());
        }
        support.audit("POCKET_PURCHASE", "POCKET_TRANSACTIONS", txn.getId(),
                Map.of("amount", amount, "item", item.getName(), "terminal", terminalCode));
        return txn;
    }

    /** Compatibility overload for internal callers that have no HTTP header. */
    public PocketTransaction refund(UUID transactionId, String reason) {
        return refund(transactionId, reason, UUID.randomUUID().toString());
    }

    public PocketTransaction refund(UUID transactionId, String reason, String idempotencyKey) {
        requireIdempotencyKey(idempotencyKey);
        PocketTransaction original = find(PocketTransaction.class, transactionId);
        if (original == null
                || original.getType() != PocketTransaction.Type.PURCHASE
                || original.getStatus() != PocketTransaction.Status.POSTED) {
            throw Errors.badRequest("NOT_REFUNDABLE", "Only posted purchases can be refunded");
        }
        PocketCard card = find(PocketCard.class, original.getCardId());
        if (card == null) {
            throw Errors.notFound("CARD_NOT_FOUND", "Card not found");
        }
        Student student = support.student(original.getStudentId());
        UUID walletId = deterministicWalletId(student.getId());
        PmWallet wallet = wallets.findById(walletId)
                .orElseGet(() -> wallets.findByStudentId(student.getId()).orElse(null));
        boolean newWallet = wallet == null;
        UUID tenantId = student.getTenantId() == null ? TenantContext.require() : student.getTenantId();
        UUID referenceId = PocketMoneyHashes.deterministicId(REFUND_SCOPE, idempotencyKey);
        Map<String, String> metadata = refundMetadata(walletId, transactionId, reason);

        LedgerPostingRequest replayProbe = new LedgerPostingRequest(
                idempotencyKey, REFUND_SCOPE, referenceId, tenantId, actorId(), List.of(), metadata);
        var replay = ledger.replayIfPresent(replayProbe);
        if (replay.isPresent()) {
            return replayedTransaction(
                    replay.get(), walletId, PocketTransaction.Type.REFUND, "Refund");
        }

        String refundProviderReference = "REFUND-" + transactionId;
        if (findByProviderReference(refundProviderReference) != null) {
            throw Errors.conflict("ALREADY_REFUNDED", "This purchase has already been refunded");
        }

        long amountShillings = wholeShillings(original.getAmount());
        BigDecimal balance = card.getBalance() == null ? ZERO : card.getBalance();
        List<LedgerPosting> postings = new ArrayList<>();
        if (newWallet) {
            wallet = seedWallet(walletId, tenantId, student, card, balance, postings);
        } else {
            topUpToCardBalance(wallet, balance, postings);
        }
        // Equal and opposite of the purchase, under a fresh reference id. The
        // original PocketTransaction is deliberately left POSTED.
        postings.add(LedgerPosting.walletPosting(
                walletId, Direction.CREDIT, amountShillings, LedgerEntryType.REFUND,
                AccountCode.SHOP_SETTLEMENT));
        postings.add(LedgerPosting.clearingPosting(
                AccountCode.SHOP_SETTLEMENT, Direction.DEBIT, amountShillings,
                LedgerEntryType.REFUND, AccountCode.STUDENT_WALLET));

        LedgerResult result = ledger.post(new LedgerPostingRequest(
                idempotencyKey, REFUND_SCOPE, referenceId, tenantId, actorId(), postings, metadata));
        BigDecimal updated = BigDecimal.valueOf(
                result.balanceAfterByWallet().getOrDefault(walletId, wallet.getBalance()));

        PocketTransaction refund = newTransaction(
                card,
                PocketTransaction.Type.REFUND,
                original.getAmount(),
                original.getCategory(),
                updated,
                original.getTerminalId(),
                original.getStoreItemId(),
                original.getQuantity(),
                refundProviderReference,
                "Refund: " + (reason == null ? "" : reason));
        refund.setReference(movementReference(referenceId));
        em.persist(refund);
        card.setBalance(updated);
        em.merge(card);

        if (original.getStoreItemId() != null) {
            StoreItem item = em.find(StoreItem.class, original.getStoreItemId());
            if (item != null) {
                item.setStockQuantity(item.getStockQuantity() + original.getQuantity());
                em.merge(item);
            }
        }
        support.audit("POCKET_REFUND", "POCKET_TRANSACTIONS", refund.getId(),
                Map.of("reason", reason == null ? "" : reason));
        return refund;
    }

    public PocketCard setStatus(UUID cardId, PocketCard.Status status) {
        PocketCard card = card(cardId);
        card.setStatus(status);
        em.merge(card);
        support.audit("POCKET_CARD_STATUS", "POCKET_CARDS", cardId, Map.of("status", status.name()));
        return card;
    }

    public List<PocketTransaction> history(UUID cardId) {
        PocketCard card = card(cardId);
        return em.createQuery(
                        "select t from PocketTransaction t where t.cardId = :cardId order by t.createdAt desc",
                        PocketTransaction.class)
                .setParameter("cardId", card.getId())
                .getResultList();
    }

    public List<SpendingLimit> limits(UUID cardId) {
        return em.createQuery(
                        "select l from SpendingLimit l where l.cardId = :cardId order by l.category",
                        SpendingLimit.class)
                .setParameter("cardId", cardId)
                .getResultList();
    }

    private PocketTransaction newTransaction(
            PocketCard card,
            PocketTransaction.Type type,
            BigDecimal amount,
            String category,
            BigDecimal balanceAfter,
            UUID terminalId,
            UUID storeItemId,
            int quantity,
            String providerReference,
            String description) {
        PocketTransaction txn = new PocketTransaction();
        txn.setReference("PTX-" + UUID.randomUUID().toString().substring(0, 10).toUpperCase());
        txn.setCardId(card.getId());
        txn.setStudentId(card.getStudentId());
        txn.setType(type);
        txn.setAmount(amount);
        txn.setCategory(category);
        txn.setBalanceAfter(balanceAfter);
        txn.setTerminalId(terminalId);
        txn.setStoreItemId(storeItemId);
        txn.setQuantity(quantity);
        txn.setProviderReference(providerReference == null || providerReference.isBlank()
                ? txn.getReference()
                : providerReference);
        txn.setStatus(PocketTransaction.Status.POSTED);
        txn.setDescription(description);
        return txn;
    }

    private void checkLimit(String label, BigDecimal limit, BigDecimal spent, BigDecimal amount) {
        if (limit == null || limit.compareTo(ZERO) <= 0) {
            return;
        }
        if (spent.add(amount).compareTo(limit) > 0) {
            throw Errors.conflict(
                    "SPENDING_LIMIT_EXCEEDED",
                    "Purchase exceeds the " + label + " spending limit");
        }
    }

    private BigDecimal spent(UUID cardId, Instant since, String category) {
        BigDecimal value = em.createQuery(
                        """
                        select sum(t.amount) from PocketTransaction t
                        where t.cardId = :cardId and t.type = 'PURCHASE'
                          and t.status = 'POSTED' and t.createdAt >= :since
                          and (:category is null or t.category = :category)
                        """,
                        BigDecimal.class)
                .setParameter("cardId", cardId)
                .setParameter("since", since)
                .setParameter("category", category)
                .getSingleResult();
        return value == null ? ZERO : value;
    }

    private void requireIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new PocketMoneyException(
                    PocketMoneyErrorCode.IDEMPOTENCY_REQUIRED,
                    "An Idempotency-Key header is required");
        }
    }

    private UUID deterministicWalletId(UUID studentId) {
        return PocketMoneyHashes.deterministicId("WALLET", studentId.toString());
    }

    private UUID actorId() {
        return CurrentUser.get().map(AuthenticatedUser::id).orElse(null);
    }

    private Map<String, String> chargeMetadata(UUID walletId, Map<String, Object> body) {
        String cardUid = support.text(body.get("cardUid"));
        String cardId = support.text(body.get("cardId"));
        String terminalCode = support.text(body.get("terminalCode"));
        String storeItemId = support.text(body.get("storeItemId"));
        String quantity = String.valueOf(support.integer(body.get("quantity"), 1));
        String providerReference = support.text(body.get("providerReference"));
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("cardUid", cardUid);
        metadata.put("cardId", cardId);
        metadata.put("terminalCode", terminalCode);
        metadata.put("storeItemId", storeItemId);
        metadata.put("quantity", quantity);
        metadata.put("providerReference", providerReference);
        metadata.put("businessFingerprint", "LEGACY_CHARGE|walletId=" + walletId
                + "|cardUid=" + cardUid
                + "|cardId=" + cardId
                + "|terminalCode=" + terminalCode
                + "|storeItemId=" + storeItemId
                + "|quantity=" + quantity
                + "|providerReference=" + providerReference);
        return Map.copyOf(metadata);
    }

    private Map<String, String> refundMetadata(UUID walletId, UUID transactionId, String reason) {
        String normalisedReason = reason == null ? "" : reason.trim();
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("originalTransactionId", transactionId == null ? "" : transactionId.toString());
        metadata.put("reason", normalisedReason);
        metadata.put("businessFingerprint", "LEGACY_REFUND|walletId=" + walletId
                + "|originalTransactionId=" + (transactionId == null ? "" : transactionId)
                + "|reason=" + normalisedReason);
        return Map.copyOf(metadata);
    }

    /**
     * Creates the deterministic wallet for a legacy card and seeds its balance
     * with a balanced opening posting so the ledger can be reconciled.
     */
    private PmWallet seedWallet(
            UUID walletId,
            UUID tenantId,
            Student student,
            PocketCard card,
            BigDecimal balance,
            List<LedgerPosting> postings) {
        PmWallet created = new PmWallet(
                walletId, tenantId, student.getId(), limitShillings(card.getDailyLimit()), 0L);
        created.setWeeklyLimit(limitShillings(card.getWeeklyLimit()));
        created.setMonthlyLimit(limitShillings(card.getMonthlyLimit()));
        PmWallet saved = wallets.saveAndFlush(created);
        long opening = wholeShillings(balance);
        if (opening > 0) {
            postings.add(new LedgerPosting(
                    null, AccountCode.PARENT_FUNDS_IN, AccountCode.STUDENT_WALLET,
                    Direction.DEBIT, opening, LedgerEntryType.TOP_UP));
            postings.add(new LedgerPosting(
                    walletId, AccountCode.STUDENT_WALLET, AccountCode.PARENT_FUNDS_IN,
                    Direction.CREDIT, opening, LedgerEntryType.TOP_UP));
        }
        return saved;
    }

    /** Aligns a pre-existing wallet that lagged behind the legacy card balance. */
    private void topUpToCardBalance(
            PmWallet wallet, BigDecimal cardBalance, List<LedgerPosting> postings) {
        long target = wholeShillings(cardBalance);
        long current = wallet.getBalance();
        if (target <= current) {
            return;
        }
        long adjustment = target - current;
        postings.add(new LedgerPosting(
                null, AccountCode.PARENT_FUNDS_IN, AccountCode.STUDENT_WALLET,
                Direction.DEBIT, adjustment, LedgerEntryType.TOP_UP));
        postings.add(new LedgerPosting(
                wallet.getId(), AccountCode.STUDENT_WALLET, AccountCode.PARENT_FUNDS_IN,
                Direction.CREDIT, adjustment, LedgerEntryType.TOP_UP));
    }

    private long wholeShillings(BigDecimal amount) {
        if (amount == null) {
            return 0L;
        }
        try {
            return amount.longValueExact();
        } catch (ArithmeticException exception) {
            throw Errors.badRequest("INVALID_AMOUNT", "Money amounts must be whole shillings: " + amount);
        }
    }

    private long limitShillings(BigDecimal amount) {
        if (amount == null) {
            return 0L;
        }
        return amount.max(ZERO).longValue();
    }

    private String movementReference(UUID referenceId) {
        return "PTX-" + referenceId.toString().replace("-", "").substring(0, 10).toUpperCase();
    }

    private PocketTransaction findByMovementReference(UUID referenceId) {
        String reference = movementReference(referenceId);
        return em.createQuery(
                        "select t from PocketTransaction t where t.reference = :reference",
                        PocketTransaction.class)
                .setParameter("reference", reference)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    /** Rebuilds the original response for a replay without writing a second row. */
    private PocketTransaction replayedTransaction(
            LedgerResult result,
            UUID walletId,
            PocketTransaction.Type type,
            String description) {
        PocketTransaction original = findByMovementReference(result.referenceId());
        if (original != null) {
            return original;
        }
        LedgerEntryType ledgerType = type == PocketTransaction.Type.PURCHASE
                ? LedgerEntryType.PURCHASE
                : LedgerEntryType.REFUND;
        long amount = result.amountsByTypeAndAccount().getOrDefault(
                LedgerResult.amountKey(ledgerType, AccountCode.STUDENT_WALLET), 0L);
        PocketTransaction replay = new PocketTransaction();
        replay.setId(result.referenceId());
        replay.setReference(movementReference(result.referenceId()));
        replay.setType(type);
        replay.setAmount(BigDecimal.valueOf(amount));
        replay.setBalanceAfter(BigDecimal.valueOf(
                result.balanceAfterByWallet().getOrDefault(walletId, 0L)));
        replay.setStatus(PocketTransaction.Status.POSTED);
        replay.setDescription(description);
        replay.setQuantity(1);
        return replay;
    }

    private PocketCard findCardByUid(String uid) {
        return em.createQuery("select c from PocketCard c where c.cardUid = :uid", PocketCard.class)
                .setParameter("uid", uid)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    private PocketTransaction findByProviderReference(String reference) {
        return em.createQuery(
                        "select t from PocketTransaction t where t.providerReference = :reference",
                        PocketTransaction.class)
                .setParameter("reference", reference)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    private <T> T find(Class<T> type, UUID id) {
        if (id == null) {
            return null;
        }
        return em.find(type, id);
    }

    private Instant startOfDay(Instant now) {
        return LocalDate.ofInstant(now, ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    private Instant startOfWeek(Instant now) {
        return LocalDate.ofInstant(now, ZoneOffset.UTC)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant();
    }

    private Instant startOfMonth(Instant now) {
        return LocalDate.ofInstant(now, ZoneOffset.UTC)
                .withDayOfMonth(1)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant();
    }
}
