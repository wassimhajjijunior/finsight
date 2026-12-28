package com.finsight.accountservice.repository;

import com.finsight.accountservice.entity.Payment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    Optional<Payment> findByUserIdAndIdempotencyKey(UUID userId, UUID idempotencyKey);

    Optional<Payment> findByIdAndAccountIdAndUserId(UUID id, UUID accountId, UUID userId);

    // SKIP LOCKED: a second instance takes the next payment instead of waiting for this one
    @Query(value = """
            SELECT * FROM payments
            WHERE status = 'PENDING' AND next_attempt_at <= :now
            ORDER BY next_attempt_at
            LIMIT 1
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    Optional<Payment> findNextDueForUpdate(@Param("now") Instant now);

    // Changes nothing when the payment is already settled, so a refund cannot happen twice
    @Modifying
    @Query("UPDATE Payment p SET p.status = :status, p.refusalReason = :refusalReason, " +
            "p.updatedAt = local datetime " +
            "WHERE p.id = :id AND p.status = PENDING")
    int settle(@Param("id") UUID id, @Param("status") Payment.PaymentStatus status,
               @Param("refusalReason") String refusalReason);
}
