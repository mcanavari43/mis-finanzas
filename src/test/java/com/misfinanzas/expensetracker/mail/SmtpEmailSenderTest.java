package com.misfinanzas.expensetracker.mail;

import com.misfinanzas.expensetracker.service.EmailDeliveryException;
import com.misfinanzas.expensetracker.service.OutboundEmail;
import jakarta.mail.Message;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SmtpEmailSenderTest {

    private static final OutboundEmail EMAIL = new OutboundEmail("ana@example.com", "Subject", "Body with a link");

    private final JavaMailSender mailSender = mock(JavaMailSender.class);
    private final SmtpEmailSender sender = new SmtpEmailSender(mailSender, "no-reply@mail.example.org");

    @Test
    void itIsEnabled() {
        assertThat(sender.enabled()).isTrue();
    }

    @Test
    void itSendsAPlainTextMessageFromTheConfiguredAddress() throws Exception {
        MimeMessage message = new JavaMailSenderImpl().createMimeMessage();
        when(mailSender.createMimeMessage()).thenReturn(message);

        sender.send(EMAIL);

        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(sent.capture());
        assertThat(sent.getValue().getFrom()[0]).hasToString("no-reply@mail.example.org");
        assertThat(sent.getValue().getRecipients(Message.RecipientType.TO)[0]).hasToString("ana@example.com");
        assertThat(sent.getValue().getSubject()).isEqualTo("Subject");
        assertThat(sent.getValue().getContent()).isEqualTo("Body with a link");
        assertThat(sent.getValue().getContentType()).startsWith("text/plain");
    }

    @Test
    void aProviderFailureIsReportedWithoutTheRecipientOrTheBody() {
        when(mailSender.createMimeMessage()).thenReturn(new JavaMailSenderImpl().createMimeMessage());
        doThrow(new MailSendException("550 rejected ana@example.com")).when(mailSender).send(any(MimeMessage.class));

        assertThatThrownBy(() -> sender.send(EMAIL)).isInstanceOf(EmailDeliveryException.class)
                .hasMessageNotContaining("ana@example.com").hasMessageNotContaining("link")
                .hasNoCause();
    }
}
