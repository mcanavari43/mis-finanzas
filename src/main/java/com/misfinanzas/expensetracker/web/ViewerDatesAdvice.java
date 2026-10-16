package com.misfinanzas.expensetracker.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import java.time.Clock;
import java.util.Locale;

/**
 * Gives every page the {@code dateTime} helper ({@link ViewerDates}) already set to the viewer's time zone (the
 * {@code tz} cookie, else {@code app.default-zone}) and language, so no controller formats an instant itself.
 */
@ControllerAdvice
public class ViewerDatesAdvice {

    private final ViewerZoneResolver zones;
    private final ObjectProvider<Clock> clock;
    private final ObjectProvider<MessageSource> messages;

    public ViewerDatesAdvice(@Value("${app.default-zone:Europe/Rome}") String defaultZone, ObjectProvider<Clock> clock,
                             ObjectProvider<MessageSource> messages) {
        this.zones = ViewerZoneResolver.withDefault(defaultZone);
        this.clock = clock;
        this.messages = messages;
    }

    @ModelAttribute("dateTime")
    public ViewerDates dateTime(HttpServletRequest request, Locale locale) {
        MessageSource source = messages.getIfAvailable();
        if (source == null) {
            return null;
        }
        return new ViewerDates(clock.getIfAvailable(Clock::systemUTC), zones.resolve(request), locale, source);
    }
}
