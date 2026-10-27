package com.misfinanzas.expensetracker.mail;

import com.misfinanzas.expensetracker.service.EmailDeliveryException;
import com.misfinanzas.expensetracker.service.OutboundEmail;
import jakarta.mail.Message;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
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

    private static final OutboundEmail EMAIL = new OutboundEmail("ana@example.com", "Subject", "Body with a link",
            "<p>Body with a <a href=\"https://example.org\">link</a></p>");

    private final JavaMailSender mailSender = mock(JavaMailSender.class);
    private final SmtpEmailSender sender = new SmtpEmailSender(mailSender, "no-reply@mail.example.org");

    @Test
    void itIsEnabled() {
        assertThat(sender.enabled()).isTrue();
    }

    @Test
    void itSendsFromTheConfiguredAddressToTheRecipient() throws Exception {
        MimeMessage sent = send();

        assertThat(sent.getFrom()[0]).hasToString("no-reply@mail.example.org");
        assertThat(sent.getRecipients(Message.RecipientType.TO)[0]).hasToString("ana@example.com");
        assertThat(sent.getSubject()).isEqualTo("Subject");
    }

    @Test
    void itSendsAMultipartAlternativeWithTheTextPartBeforeTheHtmlPart() throws Exception {
        MimeMessage sent = send();

        assertThat(sent.getContentType()).startsWith("multipart/alternative");
        MimeMultipart parts = (MimeMultipart) sent.getContent();
        assertThat(parts.getCount()).isEqualTo(2);
        assertThat(parts.getBodyPart(0).getContentType()).startsWith("text/plain").containsIgnoringCase("utf-8");
        assertThat(parts.getBodyPart(0).getContent()).isEqualTo("Body with a link");
        assertThat(parts.getBodyPart(1).getContentType()).startsWith("text/html").containsIgnoringCase("utf-8");
        assertThat(parts.getBodyPart(1).getContent()).isEqualTo(EMAIL.html());
    }

    private MimeMessage send() throws Exception {
        MimeMessage message = new JavaMailSenderImpl().createMimeMessage();
        when(mailSender.createMimeMessage()).thenReturn(message);

        sender.send(EMAIL);

        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mailSender).send(sent.capture());
        sent.getValue().saveChanges();
        return sent.getValue();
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
