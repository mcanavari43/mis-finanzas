package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.ContactChannel;
import org.junit.jupiter.api.Test;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindingResult;

import static org.assertj.core.api.Assertions.assertThat;

class ContactFormTest {

    private static ContactForm form(String channel, String whatsapp, String email) {
        ContactForm form = new ContactForm();
        form.setName("Ana");
        form.setContactChannel(channel);
        form.setContactWhatsapp(whatsapp);
        form.setContactEmail(email);
        form.setCurrentMethod("NONE");
        form.setWish("Algo simple.");
        return form;
    }

    private static BindingResult validate(ContactForm form) {
        BindingResult errors = new BeanPropertyBindingResult(form, "form");
        form.validate(errors);
        return errors;
    }

    @Test
    void aValidWhatsappNumberIsAcceptedAndStoredNormalized() {
        ContactForm form = form("WHATSAPP", " +39 333 123 4567 ", "ignored");

        assertThat(validate(form).hasErrors()).isFalse();
        assertThat(form.toSubmission().contact()).isEqualTo("+393331234567");
        assertThat(form.toSubmission().contactChannel()).isEqualTo(ContactChannel.WHATSAPP);
    }

    @Test
    void aValidEmailIsAcceptedTrimmed() {
        ContactForm form = form("EMAIL", "ignored", "  ana@mail.com ");

        assertThat(validate(form).hasErrors()).isFalse();
        assertThat(form.toSubmission().contact()).isEqualTo("ana@mail.com");
        assertThat(form.toSubmission().contactChannel()).isEqualTo(ContactChannel.EMAIL);
    }

    @Test
    void theWhatsappChannelRejectsWordsEmailsAndBadLengthsOnItsOwnField() {
        for (String bad : new String[] {"", "WhatsApp", "ana@mail.com", "1234567", "1234567890123456"}) {
            BindingResult errors = validate(form("WHATSAPP", bad, "ana@mail.com"));

            assertThat(errors.getFieldError("contactWhatsapp")).as(bad).isNotNull();
            assertThat(errors.getFieldError("contactWhatsapp").getCode()).isEqualTo("contact.error.whatsapp");
            assertThat(errors.getErrorCount()).isEqualTo(1);
        }
    }

    @Test
    void theEmailChannelRejectsWordsPhonesAndTextAroundTheAddress() {
        for (String bad : new String[] {"", "email", "+39 333 123 4567", "ana@mail", "hola ana@mail.com"}) {
            BindingResult errors = validate(form("EMAIL", "+39 333 123 4567", bad));

            assertThat(errors.getFieldError("contactEmail")).as(bad).isNotNull();
            assertThat(errors.getFieldError("contactEmail").getCode()).isEqualTo("contact.error.email");
            assertThat(errors.getErrorCount()).isEqualTo(1);
        }
    }

    @Test
    void aMissingOrUnknownChannelIsAnErrorOnTheChannel() {
        for (String bad : new String[] {null, "", "SMS", "whatsapp"}) {
            BindingResult errors = validate(form(bad, "+39 333 123 4567", "ana@mail.com"));

            assertThat(errors.getFieldError("contactChannel")).as(String.valueOf(bad)).isNotNull();
            assertThat(errors.getFieldError("contactChannel").getCode()).isEqualTo("contact.error.channel");
        }
    }

    @Test
    void toStringPrintsNoContactData() {
        assertThat(form("EMAIL", "+39 333 123 4567", "ana@mail.com").toString()).doesNotContain("ana@mail.com")
                .doesNotContain("333");
    }
}
