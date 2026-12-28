package com.finsight.notificationservice.consumer;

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
     * Must run in the consumer's transaction: if handling fails, the row rolls
     * back with it and the event can be retried. The single INSERT also stops two
     * consumers from both deciding they are first, which SELECT then INSERT allows.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean markProcessed(String eventId, String eventType) {
        if (eventId == null) {
            throw new IllegalArgumentException(eventType + " event has no eventId");
        }
        return jdbcTemplate.update(
                "INSERT INTO processed_events (event_id, event_type) VALUES (?, ?) " +
                        "ON CONFLICT (event_id) DO NOTHING",
                eventId, eventType) == 1;
    }
}
