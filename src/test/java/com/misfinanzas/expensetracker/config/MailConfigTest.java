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
            sender.send(new OutboundEmail("a@example.com", "s", "b"));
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
    void theServerIsReachedWithStartTlsAndTheCredentialsAreOptional() {
        JavaMailSenderImpl authenticated = MailConfig.smtp("smtp.resend.com", 587, "resend", "secret-key");
        assertThat(authenticated.getHost()).isEqualTo("smtp.resend.com");
        assertThat(authenticated.getPort()).isEqualTo(587);
        assertThat(authenticated.getUsername()).isEqualTo("resend");
        assertThat(authenticated.getJavaMailProperties()).containsEntry("mail.smtp.auth", "true")
                .containsEntry("mail.smtp.starttls.enable", "true")
                .containsEntry("mail.smtp.starttls.required", "true")
                .containsKeys("mail.smtp.connectiontimeout", "mail.smtp.timeout", "mail.smtp.writetimeout");

        JavaMailSenderImpl local = MailConfig.smtp("localhost", 1025, "", "");
        assertThat(local.getUsername()).isNull();
        assertThat(local.getJavaMailProperties()).containsEntry("mail.smtp.auth", "false")
                .containsEntry("mail.smtp.starttls.required", "false");
    }
}
