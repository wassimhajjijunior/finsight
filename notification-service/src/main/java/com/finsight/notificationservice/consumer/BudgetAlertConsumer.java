package com.finsight.notificationservice.consumer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finsight.notificationservice.dto.EmailNotification;
import com.finsight.notificationservice.service.EmailService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class BudgetAlertConsumer {

    private final EmailService emailService;
    private final ProcessedEvents processedEvents;
    private final ObjectMapper objectMapper;

    @KafkaListener(
            topics = "budget.threshold.exceeded",
            groupId = "notification-service-group"
    )
    @Transactional
    public void handleBudgetAlert(
            @Payload String payload) {

        String eventId = null;
        try {
            Map<String, Object> event = objectMapper.readValue(
                    payload, new TypeReference<>() {});

            eventId = (String) event.get("eventId");
            if (!processedEvents.markProcessed(eventId, "budget.threshold.exceeded")) {
                log.info("Duplicate budget alert skipped: {}", eventId);
                return;
            }

            // Extract event data
            String userId = (String) event.get("userId");
            String budgetName = (String) event.get("budgetName");
            String category = (String) event.get("category");
            String currency = (String) event.get("currency");
            Object amountLimitObj = event.get("amountLimit");
            Object spentAmountObj = event.get("spentAmount");
            Object spentPctObj = event.get("spentPercentage");
            Object alertThresholdObj = event.get("alertThreshold");

            BigDecimal amountLimit = new BigDecimal(
                    amountLimitObj.toString());
            BigDecimal spentAmount = new BigDecimal(
                    spentAmountObj.toString());
            BigDecimal remaining = amountLimit.subtract(spentAmount);
            double spentPct = Double.parseDouble(
                    spentPctObj.toString());

            // Build template variables
            Map<String, Object> variables = new HashMap<>();
            variables.put("budgetName", budgetName);
            variables.put("category", category);
            variables.put("currency", currency);
            variables.put("amountLimit",
                    amountLimit.setScale(2, RoundingMode.HALF_UP));
            variables.put("spentAmount",
                    spentAmount.setScale(2, RoundingMode.HALF_UP));
            variables.put("remainingAmount",
                    remaining.setScale(2, RoundingMode.HALF_UP));
            variables.put("spentPercentage",
                    String.format("%.1f", spentPct));
            variables.put("alertThreshold", alertThresholdObj);

            // In a real system, you would look up the user's email
            // from auth-service via Feign. For now we use a placeholder
            // that works with Mailhog — update this when you add
            // a user lookup Feign client
            String userEmail = "user-" + userId + "@finsight.dev";

            EmailNotification notification = EmailNotification.builder()
                    .to(userEmail)
                    .subject("⚠ Budget Alert: " + budgetName +
                            " is " + String.format("%.0f", spentPct) +
                            "% spent")
                    .templateName("budget-alert")
                    .variables(variables)
                    .eventId(eventId)
                    .eventType("budget.threshold.exceeded")
                    .build();

            emailService.sendEmail(notification);

        } catch (Exception e) {
            log.error("Error processing budget alert: {}",
                    eventId, e);
            throw new RuntimeException(
                    "Failed to process budget alert", e);
        }
    }
}