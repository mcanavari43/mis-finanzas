package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.mail.DisabledEmailSender;
import com.misfinanzas.expensetracker.mail.SmtpEmailSender;
import com.misfinanzas.expensetracker.service.EmailSender;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.util.Properties;

/**
 * Outgoing email. {@code app.mail.*} (MAIL_HOST, MAIL_PORT, MAIL_USERNAME, MAIL_PASSWORD, MAIL_FROM) is read here
 * instead of {@code spring.mail.*}: Boot's mail auto-configuration treats an empty host as a configured one, and
 * with no host at all (local runs, tests, CI) the app must simply not send mail. The SMTP sender is not exposed as
 * a bean of its own, so no mail health check can take the container health probe down with the provider.
 */
@Configuration
public class MailConfig {

    private static final int TIMEOUT_MILLIS = 10_000;

    @Bean
    public EmailSender emailSender(@Value("${app.mail.host:}") String host,
                                   @Value("${app.mail.port:587}") int port,
                                   @Value("${app.mail.username:}") String username,
                                   @Value("${app.mail.password:}") String password,
                                   @Value("${app.mail.from:}") String from) {
        if (host.isBlank()) {
            return new DisabledEmailSender();
        }
        if (from.isBlank()) {
            throw new IllegalStateException("app.mail.from (MAIL_FROM) is not set. It is the sender address of the "
                    + "emails, required when app.mail.host (MAIL_HOST) is set, for example "
                    + "MAIL_FROM=no-reply@mail.example.org (see deploy/README.md, section 13.13).");
        }
        return new SmtpEmailSender(smtp(host.strip(), port, username, password), from.strip());
    }

    /** STARTTLS is mandatory whenever credentials are sent, so they never travel in the clear. */
    static JavaMailSenderImpl smtp(String host, int port, String username, String password) {
        boolean authenticated = !username.isBlank();
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(host);
        sender.setPort(port);
        sender.setDefaultEncoding("UTF-8");
        if (authenticated) {
            sender.setUsername(username);
            sender.setPassword(password);
        }
        Properties properties = sender.getJavaMailProperties();
        properties.put("mail.smtp.auth", String.valueOf(authenticated));
        properties.put("mail.smtp.starttls.enable", "true");
        properties.put("mail.smtp.starttls.required", String.valueOf(authenticated));
        properties.put("mail.smtp.connectiontimeout", String.valueOf(TIMEOUT_MILLIS));
        properties.put("mail.smtp.timeout", String.valueOf(TIMEOUT_MILLIS));
        properties.put("mail.smtp.writetimeout", String.valueOf(TIMEOUT_MILLIS));
        return sender;
    }
}
