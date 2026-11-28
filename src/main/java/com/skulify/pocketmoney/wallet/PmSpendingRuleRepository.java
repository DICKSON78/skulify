package com.skulify.pocketmoney.wallet;

import java.util.Optional;
import java.util.UUID;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PmSpendingRuleRepository extends JpaRepository<PmSpendingRule, UUID> {

    Optional<PmSpendingRule> findByWalletId(@Param("walletId") UUID walletId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from PmSpendingRule r where r.walletId = :walletId")
    Optional<PmSpendingRule> findByWalletIdForUpdate(@Param("walletId") UUID walletId);
}
