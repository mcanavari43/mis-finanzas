package com.misfinanzas.expensetracker.mail;

import com.misfinanzas.expensetracker.service.EmailDeliveryException;
import com.misfinanzas.expensetracker.service.EmailSender;
import com.misfinanzas.expensetracker.service.OutboundEmail;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;

/** Sends plain-text messages through an SMTP server (a transactional provider such as Resend). */
public class SmtpEmailSender implements EmailSender {

    private final JavaMailSender mailSender;
    private final String from;

    public SmtpEmailSender(JavaMailSender mailSender, String from) {
        this.mailSender = mailSender;
        this.from = from;
    }

    @Override
    public boolean enabled() {
        return true;
    }

    @Override
    public void send(OutboundEmail email) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, "UTF-8");
            helper.setFrom(from);
            helper.setTo(email.to());
            helper.setSubject(email.subject());
            helper.setText(email.text(), false);
            mailSender.send(message);
        } catch (MailException | MessagingException e) {
            throw new EmailDeliveryException();
        }
    }
}
