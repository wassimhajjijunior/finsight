package com.finsight.notificationservice.support;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** Keeps emails in memory, and can refuse the next ones for a given recipient. */
public class FakeMailSender extends JavaMailSenderImpl {

    private final Map<String, List<String>> subjects = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> failures = new ConcurrentHashMap<>();

    public List<String> subjectsSentTo(String recipient) {
        return subjects.getOrDefault(recipient, List.of());
    }

    public void failNext(String recipient, int times) {
        failures.put(recipient, new AtomicInteger(times));
    }

    @Override
    protected void doSend(MimeMessage[] messages, Object[] originalMessages) {
        for (MimeMessage message : messages) {
            try {
                String recipient = message.getAllRecipients()[0].toString();
                AtomicInteger remaining = failures.get(recipient);
                if (remaining != null && remaining.getAndDecrement() > 0) {
                    throw new MailSendException("mail server unavailable");
                }
                subjects.computeIfAbsent(recipient, r -> new CopyOnWriteArrayList<>())
                        .add(message.getSubject());
            } catch (MessagingException e) {
                throw new MailSendException("unreadable message", e);
            }
        }
    }
}
