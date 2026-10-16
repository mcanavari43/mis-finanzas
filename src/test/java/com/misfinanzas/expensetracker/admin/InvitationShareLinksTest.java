package com.misfinanzas.expensetracker.admin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class InvitationShareLinksTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "+39 333 123 4567      | 393331234567",
            "+54 9 11 2345-6789    | 5491123456789",
            "(011) 4567-8901       | 01145678901",
            "0039 333.123.4567     | 393331234567",
            "12345678              | 12345678",
            "+123456789012345      | 123456789012345",
            "'  +39 333 1234567  ' | 393331234567"})
    void aPhoneNumberBecomesItsInternationalDigits(String contact, String digits) {
        assertThat(InvitationShareLinks.phoneDigits(contact)).contains(digits);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1234567", "+1234567890123456", "ana@example.com", "333 123 4567 o ana@example.com",
            "+39 333 abc 4567", "++39 333 1234567", "39+3331234567", "", "   ", "WhatsApp"})
    void anythingElseIsNotAPhoneNumber(String contact) {
        assertThat(InvitationShareLinks.phoneDigits(contact)).isEmpty();
    }

    @Test
    void noContactIsNeitherAPhoneNorAnEmail() {
        assertThat(InvitationShareLinks.phoneDigits(null)).isEmpty();
        assertThat(InvitationShareLinks.email(null)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "ana@example.com                     | ana@example.com",
            "Ana.Perez+finanzas@mail.example.it  | Ana.Perez+finanzas@mail.example.it",
            "Escribime a ana@example.com, gracias | ana@example.com",
            "Ana <ana@example.com>               | ana@example.com",
            "+39 333 1234567 / luca@example.it   | luca@example.it"})
    void anEmailAddressIsFoundInsideTheContact(String contact, String email) {
        assertThat(InvitationShareLinks.email(contact)).contains(email);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ana@example", "ana@", "@example.com", "ana at example.com", "ana@-example.com",
            "ana@example.c", "ana%x@example.com", "+39 333 1234567"})
    void textWithoutAPlainAddressHasNoEmail(String contact) {
        assertThat(InvitationShareLinks.email(contact)).isEmpty();
    }

    @Test
    void whatsAppOpensThePersonsChatWhenTheContactIsANumber() {
        assertThat(InvitationShareLinks.whatsApp("+39 333 123 4567", "Ciao! Link: https://x.example/register?token=a+b&c"))
                .isEqualTo("https://wa.me/393331234567?text=Ciao%21%20Link%3A%20https%3A%2F%2Fx.example%2F"
                        + "register%3Ftoken%3Da%2Bb%26c");
    }

    @Test
    void whatsAppLetsTheAdminPickTheChatOtherwise() {
        assertThat(InvitationShareLinks.whatsApp("ana@example.com", "Hola"))
                .isEqualTo("https://wa.me/?text=Hola");
    }

    @Test
    void theMailtoLinkCarriesAnEncodedSubjectAndBody() {
        String body = "¡Hola! Te invito a Mis Finanzas. Creá tu cuenta con este enlace: "
                + "https://finanzas.example.org/register?token=Ab_c-1&x=y#z";

        String mailto = InvitationShareLinks.mailto("Ana <ana@example.com>", "Tu invitación a Mis Finanzas", body)
                .orElseThrow();

        assertThat(mailto).startsWith("mailto:ana@example.com?subject=Tu%20invitaci%C3%B3n%20a%20Mis%20Finanzas&body=")
                .doesNotContain("+").doesNotContain(" ").doesNotContain("#").doesNotContain("&x=");
        URI uri = URI.create(mailto);
        String query = uri.getRawSchemeSpecificPart().substring(uri.getRawSchemeSpecificPart().indexOf('?') + 1);
        String encodedBody = query.substring(query.indexOf("&body=") + "&body=".length());
        assertThat(URLDecoder.decode(encodedBody, StandardCharsets.UTF_8)).isEqualTo(body);
    }

    @Test
    void thereIsNoMailtoLinkWithoutAnEmail() {
        assertThat(InvitationShareLinks.mailto("+39 333 1234567", "s", "b")).isEmpty();
    }
}
