package com.finsight.accountservice.repository;

import com.finsight.accountservice.entity.Account;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AccountRepository extends JpaRepository<Account, UUID> {

    // Uses idx_accounts_user_id index
    List<Account> findByUserIdOrderByCreatedAtDesc(UUID userId);

    // Uses idx_accounts_user_status composite index
    List<Account> findByUserIdAndStatus(
            UUID userId, Account.AccountStatus status);

    // Verify ownership before any mutation
    // Critical security check — user can only modify their own accounts
    Optional<Account> findByIdAndUserId(UUID id, UUID userId);

    // Used by transaction-service via Feign to verify account exists
    // and belongs to the requesting user
    @Query("SELECT a FROM Account a WHERE a.id = :id " +
            "AND a.userId = :userId " +
            "AND a.status = :status")
    Optional<Account> findActiveAccountByIdAndUserId(
            @Param("id") UUID id, @Param("userId") UUID userId,
            @Param("status") Account.AccountStatus status);

    // One atomic statement. Loading the account, adding in Java and saving it would
    // lose an amount when two transactions are handled at the same time.
    @Modifying
    @Query("UPDATE Account a SET a.balance = a.balance + :change, " +
            "a.updatedAt = local datetime " +
            "WHERE a.id = :id AND a.userId = :userId")
    int addToBalance(@Param("id") UUID id, @Param("userId") UUID userId,
                     @Param("change") BigDecimal change);

    // Locks the rows until the transaction ends. The fixed order matters: without it,
    // A -> B and B -> A could each lock one account and wait for the other forever.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Account a WHERE a.id IN :ids AND a.userId = :userId ORDER BY a.id")
    List<Account> findAllForUpdate(
            @Param("ids") Collection<UUID> ids, @Param("userId") UUID userId);
}