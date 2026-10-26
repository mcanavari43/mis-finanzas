package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.mail.DisabledEmailSender;
import com.misfinanzas.expensetracker.mail.SmtpEmailSender;
import com.misfinanzas.expensetracker.service.EmailSender;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.util.Locale;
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
                                   @Value("${app.mail.from:}") String from,
                                   @Value("${app.mail.starttls:true}") boolean startTls) {
        if (host.isBlank()) {
            return new DisabledEmailSender();
        }
        if (from.isBlank()) {
            throw new IllegalStateException("app.mail.from (MAIL_FROM) is not set. It is the sender address of the "
                    + "emails, required when app.mail.host (MAIL_HOST) is set, for example "
                    + "MAIL_FROM=no-reply@mail.example.org (see deploy/README.md, section 13.13).");
        }
        return new SmtpEmailSender(smtp(host.strip(), port, username, password, startTls), from.strip());
    }

    /**
     * STARTTLS is required and the server certificate is checked, whether or not credentials are sent: the reset
     * link travels in the message. Only a loopback relay (a local mail catcher) may turn STARTTLS off.
     */
    static JavaMailSenderImpl smtp(String host, int port, String username, String password, boolean startTls) {
        if (!startTls && !isLoopback(host)) {
            throw new IllegalStateException("app.mail.starttls (MAIL_STARTTLS) may be turned off only when "
                    + "app.mail.host is localhost, 127.0.0.1 or ::1");
        }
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
        properties.put("mail.smtp.starttls.enable", String.valueOf(startTls));
        properties.put("mail.smtp.starttls.required", String.valueOf(startTls));
        properties.put("mail.smtp.ssl.checkserveridentity", "true");
        properties.put("mail.smtp.connectiontimeout", String.valueOf(TIMEOUT_MILLIS));
        properties.put("mail.smtp.timeout", String.valueOf(TIMEOUT_MILLIS));
        properties.put("mail.smtp.writetimeout", String.valueOf(TIMEOUT_MILLIS));
        return sender;
    }

    private static boolean isLoopback(String host) {
        String name = host.toLowerCase(Locale.ROOT);
        return name.equals("localhost") || name.equals("::1") || name.equals("[::1]")
                || name.matches("127(\\.\\d{1,3}){3}");
    }
}
