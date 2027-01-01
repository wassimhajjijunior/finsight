package com.finsight.transactionservice.repository;

import com.finsight.transactionservice.entity.OutboxEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public interface OutboxEventRepository
        extends JpaRepository<OutboxEvent, UUID> {

    // SKIP LOCKED: a second instance takes other events instead of sending these again
    @Query(value = """
            SELECT * FROM outbox_events
            WHERE published = false
            ORDER BY created_at
            LIMIT :max
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<OutboxEvent> lockUnpublished(@Param("max") int max);

    @Modifying
    @Query("DELETE FROM OutboxEvent o WHERE o.published = true AND o.publishedAt < :limit")
    int deletePublishedBefore(@Param("limit") LocalDateTime limit);

    // Efficient bulk mark-published after relay sends them
    @Modifying
    @Query("UPDATE OutboxEvent o SET o.published = true, " +
            "o.publishedAt = :publishedAt WHERE o.id IN :ids")
    void markAsPublished(@Param("ids") List<UUID> ids, @Param("publishedAt") LocalDateTime publishedAt);
}