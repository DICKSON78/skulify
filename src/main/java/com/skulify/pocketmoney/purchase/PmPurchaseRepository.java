package com.skulify.pocketmoney.purchase;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PmPurchaseRepository extends JpaRepository<PmPurchase, UUID> {

    Optional<PmPurchase> findByIdempotencyKey(String idempotencyKey);

    List<PmPurchase> findByWalletIdOrderByCreatedAtDesc(UUID walletId);

    @Query("""
            select coalesce(sum(p.amount), 0)
            from PmPurchase p
            where p.walletId = :walletId
              and p.status = com.skulify.pocketmoney.purchase.PmPurchaseStatus.APPROVED
              and upper(p.category) = upper(:category)
              and p.createdAt >= :since
            """)
    long sumApprovedCategorySpendSince(
            @Param("walletId") UUID walletId,
            @Param("category") String category,
            @Param("since") Instant since);
}
