package com.misfinanzas.expensetracker.config;

import com.misfinanzas.expensetracker.mail.DisabledEmailSender;
import com.misfinanzas.expensetracker.mail.SmtpEmailSender;
import com.misfinanzas.expensetracker.service.EmailSender;
import com.misfinanzas.expensetracker.service.OutboundEmail;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import static org.assertj.core.api.Assertions.assertThat;

class MailConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(MailConfig.class);

    @Test
    void withoutAMailHostTheFallbackSenderIsUsedAndItDoesNotFail() {
        runner.withPropertyValues("app.mail.host=", "app.mail.from=").run(context -> {
            EmailSender sender = context.getBean(EmailSender.class);
            assertThat(sender).isInstanceOf(DisabledEmailSender.class);
            assertThat(sender.enabled()).isFalse();
            sender.send(new OutboundEmail("a@example.com", "s", "b", "<p>b</p>"));
        });
    }

    @Test
    void withAMailHostTheSmtpSenderIsUsed() {
        runner.withPropertyValues("app.mail.host=smtp.resend.com", "app.mail.port=587", "app.mail.username=resend",
                        "app.mail.password=secret-key", "app.mail.from=no-reply@mail.example.org")
                .run(context -> assertThat(context.getBean(EmailSender.class)).isInstanceOf(SmtpEmailSender.class));
    }

    @Test
    void aMailHostWithoutASenderAddressStopsTheApplicationWithoutEchoingSecrets() {
        runner.withPropertyValues("app.mail.host=smtp.resend.com", "app.mail.password=secret-key").run(context -> {
            assertThat(context).hasFailed();
            Throwable root = context.getStartupFailure();
            while (root.getCause() != null) {
                root = root.getCause();
            }
            assertThat(root.getMessage()).contains("MAIL_FROM").doesNotContain("secret-key");
        });
    }

    @Test
    void theServerIsAlwaysReachedWithRequiredStartTlsAndAVerifiedCertificate() {
        for (String user : new String[] {"resend", ""}) {
            JavaMailSenderImpl sender = MailConfig.smtp("smtp.resend.com", 587, user, "secret-key", true);
            assertThat(sender.getHost()).isEqualTo("smtp.resend.com");
            assertThat(sender.getPort()).isEqualTo(587);
            assertThat(sender.getJavaMailProperties()).containsEntry("mail.smtp.starttls.enable", "true")
                    .containsEntry("mail.smtp.starttls.required", "true")
                    .containsEntry("mail.smtp.ssl.checkserveridentity", "true")
                    .containsEntry("mail.smtp.auth", String.valueOf(!user.isEmpty()))
                    .containsKeys("mail.smtp.connectiontimeout", "mail.smtp.timeout", "mail.smtp.writetimeout");
        }
        assertThat(MailConfig.smtp("smtp.resend.com", 587, "", "", true).getUsername()).isNull();
    }

    @Test
    void aLoopbackRelayMayOptOutOfStartTls() {
        for (String host : new String[] {"localhost", "127.0.0.1", "::1", "[::1]"}) {
            assertThat(MailConfig.smtp(host, 1025, "", "", false).getJavaMailProperties())
                    .as(host).containsEntry("mail.smtp.starttls.enable", "false")
                    .containsEntry("mail.smtp.starttls.required", "false");
        }
    }

    @Test
    void anyOtherHostCannotOptOutOfStartTls() {
        runner.withPropertyValues("app.mail.host=smtp.resend.com", "app.mail.from=no-reply@mail.example.org",
                        "app.mail.starttls=false")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.mail.host=localhost.evil.com", "app.mail.from=a@example.org",
                        "app.mail.starttls=false")
                .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("app.mail.host=localhost", "app.mail.from=a@example.org", "app.mail.starttls=false")
                .run(context -> assertThat(context).hasNotFailed());
    }
}
