package com.finsight.accountservice.repository;

import com.finsight.accountservice.entity.Transfer;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface TransferRepository extends JpaRepository<Transfer, UUID> {

    Optional<Transfer> findByUserIdAndIdempotencyKey(UUID userId, UUID idempotencyKey);
}
