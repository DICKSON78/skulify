package com.skulify.pocketmoney.wallet;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PmSpendingCategoryLimitRepository extends JpaRepository<PmSpendingCategoryLimit, UUID> {

    List<PmSpendingCategoryLimit> findByWalletIdAndCategoryIgnoreCase(UUID walletId, String category);

    List<PmSpendingCategoryLimit> findByStudentIdAndCategoryIgnoreCaseAndWalletIdIsNull(UUID studentId, String category);

    List<PmSpendingCategoryLimit> findByWalletId(UUID walletId);

    List<PmSpendingCategoryLimit> findByStudentIdAndWalletIdIsNull(UUID studentId);
}
