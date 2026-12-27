package com.finsight.notificationservice.service;

import com.finsight.notificationservice.dto.EmailNotification;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class NotificationAudit {

    private final JdbcTemplate jdbcTemplate;

    /**
     * Uses its own transaction: a failed email rolls back the consumer's
     * transaction, and the record of that failure must survive the rollback.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(EmailNotification notification, String status, String errorMessage) {
        jdbcTemplate.update(
                "INSERT INTO notification_log " +
                        "(event_id, event_type, recipient_email, subject, " +
                        " status, error_message) " +
                        "VALUES (?, ?, ?, ?, ?, ?)",
                notification.getEventId(),
                notification.getEventType(),
                notification.getTo(),
                notification.getSubject(),
                status,
                errorMessage
        );
    }
}
