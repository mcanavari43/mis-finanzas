package com.misfinanzas.expensetracker.domain;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class ContactAddressTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "+39 333 123 4567   | 393331234567",
            "0039 333 123 4567  | 393331234567",
            "+54 9 11 2345-6789 | 5491123456789",
            "333-123-4567       | 3331234567",
            "(011) 4567.8901    | 01145678901",
            "12345678           | 12345678",
            "123456789012345    | 123456789012345"})
    void aPhoneNumberIsReducedToItsDigits(String contact, String digits) {
        assertThat(ContactAddress.phoneDigits(contact)).contains(digits);
        assertThat(ContactAddress.isReachable(contact)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1234567", "+1234567", "1234567890123456", "+1234567890123456"})
    void tooShortOrTooLongIsNotAPhoneNumber(String contact) {
        assertThat(ContactAddress.phoneDigits(contact)).isEmpty();
        assertThat(ContactAddress.isReachable(contact)).isFalse();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "ana@mail.com                  | ana@mail.com",
            "Ana.Perez+mf@mail.example.it  | Ana.Perez+mf@mail.example.it",
            "mi mail es ana@mail.com       | ana@mail.com"})
    void anEmailAddressIsFound(String contact, String email) {
        assertThat(ContactAddress.email(contact)).contains(email);
        assertThat(ContactAddress.isReachable(contact)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"WhatsApp", "whatsapp", "email", "Email", "mail", "ana@mail", "x",
            "mi cel 333 123 4567", "WhatsApp +39 333 123 4567"})
    void wordsOrMixedTextWithoutAnAddressAreNotReachable(String contact) {
        assertThat(ContactAddress.phoneDigits(contact)).isEmpty();
        assertThat(ContactAddress.email(contact)).isEmpty();
        assertThat(ContactAddress.isReachable(contact)).isFalse();
    }
}
