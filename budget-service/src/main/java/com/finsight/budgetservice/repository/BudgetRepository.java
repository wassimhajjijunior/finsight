package com.finsight.budgetservice.repository;

import com.finsight.budgetservice.entity.Budget;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface BudgetRepository extends JpaRepository<Budget, UUID> {

    List<Budget> findByUserIdOrderByCreatedAtDesc(UUID userId);

    Optional<Budget> findByIdAndUserId(UUID id, UUID userId);

    // The two queries below lock the rows until the transaction ends, so two
    // recalculations of one budget run one after the other. Without the lock, the
    // slower one could overwrite a newer total with an older one.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Budget b WHERE b.id = :id AND b.userId = :userId")
    Optional<Budget> findByIdAndUserIdForUpdate(
            @Param("id") UUID id, @Param("userId") UUID userId);

    // Budgets affected by a new transaction. The fixed order prevents deadlocks
    // between two transactions that lock the same budgets.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Budget b WHERE b.userId = :userId " +
            "AND b.accountId = :accountId " +
            "AND b.category = :category " +
            "AND b.periodStart <= :date " +
            "AND b.periodEnd >= :date " +
            "ORDER BY b.id")
    List<Budget> findActiveBudgetsForUpdate(
            @Param("userId") UUID userId,
            @Param("accountId") UUID accountId,
            @Param("category") Budget.BudgetCategory category,
            @Param("date") LocalDate date
    );

    // Find budgets that have exceeded threshold
    // and alert has not been sent yet
    @Query("SELECT b FROM Budget b WHERE b.userId = :userId " +
            "AND b.alertSent = false " +
            "AND (b.spentAmount / b.amountLimit * 100) >= b.alertThreshold")
    List<Budget> findBudgetsExceedingThreshold(@Param("userId") UUID userId);

    // Atomic update of spent amount
    // Using @Modifying + @Query avoids loading the entity
    // just to update one field — more efficient
    @Modifying
    @Query("UPDATE Budget b SET b.spentAmount = :spentAmount, " +
            "b.alertSent = :alertSent " +
            "WHERE b.id = :budgetId")
    void updateSpentAmount(@Param("budgetId") UUID budgetId,
                           @Param("spentAmount") java.math.BigDecimal spentAmount,
                           @Param("alertSent") boolean alertSent);
}