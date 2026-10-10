package com.misfinanzas.expensetracker.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class ContactLinksTest {

    @Test
    void anEmptyOrBlankValueMeansNoTelegramButton() {
        assertThat(new ContactLinks("").telegramUrl()).isEmpty();
        assertThat(new ContactLinks("   ").telegramUrl()).isEmpty();
        assertThat(new ContactLinks(null).telegramUrl()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://t.me/misfinanzas", "https://t.me/MisFinanzas_bot", "https://t.me/+AbCdEf123"})
    void aTelegramAddressIsKeptAsIs(String url) {
        assertThat(new ContactLinks(" " + url + " ").telegramUrl()).isEqualTo(url);
    }

    @ParameterizedTest
    @ValueSource(strings = {"t.me/someone", "https://T.ME.evil.example/x", "https://t.me/someone?start=x",
            "https://t.me/someone#x", "https://t.me:8443/someone", "https://t.me/a\"b"})
    void anythingElseIsRejectedWithoutEchoingTheValue(String url) {
        assertThatIllegalStateException().isThrownBy(() -> new ContactLinks(url))
                .withMessageContaining("app.contact-telegram-url")
                .withMessageContaining("APP_CONTACT_TELEGRAM_URL")
                .withMessageNotContaining(url);
    }
}
