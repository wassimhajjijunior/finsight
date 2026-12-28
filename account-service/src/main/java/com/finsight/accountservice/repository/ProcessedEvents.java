package com.finsight.accountservice.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class ProcessedEvents {

    private final JdbcTemplate jdbcTemplate;

    /**
     * Returns true the first time an event ID is seen, false for a duplicate.
     *
     * Must run in the same transaction as the balance update: both are saved, or
     * neither is. Otherwise a failure in between would lose the amount or count it twice.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean markProcessed(String eventId) {
        if (eventId == null) {
            throw new IllegalArgumentException("Event has no eventId");
        }
        return jdbcTemplate.update(
                "INSERT INTO processed_events (event_id) VALUES (?) " +
                        "ON CONFLICT (event_id) DO NOTHING", eventId) == 1;
    }
}
