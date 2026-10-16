package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ViewerDatesAdviceTest {

    private static final Locale ES = Locale.forLanguageTag("es");

    private static ViewerDatesAdvice advice(String defaultZone, boolean withMessages) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("clock", Clock.fixed(Instant.parse("2026-10-16T10:00:00Z"), ZoneOffset.UTC));
        if (withMessages) {
            ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
            messages.setBasename("messages");
            messages.setDefaultEncoding("UTF-8");
            beans.addBean("messageSource", messages);
        }
        return new ViewerDatesAdvice(defaultZone, beans.getBeanProvider(Clock.class),
                beans.getBeanProvider(MessageSource.class));
    }

    @Test
    void theDefaultZoneIsEuropeRomeWhenTheCookieIsMissing() {
        ViewerDates dates = advice("Europe/Rome", true).dateTime(new MockHttpServletRequest(), ES);

        assertThat(dates.zone()).isEqualTo(ZoneId.of("Europe/Rome"));
        assertThat(dates.format(Instant.parse("2026-10-10T08:30:00Z"))).isEqualTo("10 oct 10:30");
    }

    @Test
    void thePropertyChangesTheDefault() {
        ViewerDates dates = advice("Asia/Tokyo", true).dateTime(new MockHttpServletRequest(), ES);

        assertThat(dates.zone()).isEqualTo(ZoneId.of("Asia/Tokyo"));
    }

    @Test
    void theCookieZoneIsUsedWhenValid() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie("tz", "America/Argentina/Buenos_Aires"));

        assertThat(advice("Europe/Rome", true).dateTime(request, ES).zone())
                .isEqualTo(ZoneId.of("America/Argentina/Buenos_Aires"));
    }

    @Test
    void withoutAMessageSourceThereIsNoHelperInsteadOfAFailure() {
        assertThat(advice("Europe/Rome", false).dateTime(new MockHttpServletRequest(), ES)).isNull();
    }

    @Test
    void aMisconfiguredDefaultStopsTheApplicationFromStarting() {
        assertThatThrownBy(() -> advice("Nowhere/Land", true)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.default-zone");
    }
}
