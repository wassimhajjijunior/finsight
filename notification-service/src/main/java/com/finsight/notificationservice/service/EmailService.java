package com.finsight.notificationservice.service;

import com.finsight.notificationservice.dto.EmailNotification;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

@Slf4j
@Service
@RequiredArgsConstructor
public class EmailService {

    private final JavaMailSender mailSender;
    private final TemplateEngine templateEngine;
    private final NotificationAudit notificationAudit;

    /**
     * Send an HTML email using a Thymeleaf template.
     *
     * Records the notification in the audit log regardless of
     * success or failure. This gives you a full history of
     * every notification attempt — essential for debugging
     * "I didn't receive the email" reports.
     *
     * A failure is recorded and then thrown, so the Kafka error handler
     * retries the event instead of treating it as handled.
     */
    public void sendEmail(EmailNotification notification) {
        try {
            // Render HTML from Thymeleaf template
            Context context = new Context();
            notification.getVariables().forEach(context::setVariable);

            String htmlContent = templateEngine.process(
                    notification.getTemplateName(), context);

            // Build MIME message with HTML content
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(
                    message, true, "UTF-8");

            helper.setTo(notification.getTo());
            helper.setSubject(notification.getSubject());
            helper.setText(htmlContent, true); // true = HTML
            helper.setFrom("noreply@finsight.com");

            mailSender.send(message);

            log.info("Email sent: to={} subject={} eventId={}",
                    notification.getTo(),
                    notification.getSubject(),
                    notification.getEventId());

        } catch (MessagingException | MailException e) {
            notificationAudit.record(notification, "FAILED", e.getMessage());
            throw new MailSendException("Failed to send email for event "
                    + notification.getEventId(), e);
        }

        notificationAudit.record(notification, "SENT", null);
    }
}