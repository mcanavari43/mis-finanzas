package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.DefaultCurrency;
import com.misfinanzas.expensetracker.service.DefaultCurrencyService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The signed-in user's default currency for this request (issue #147): their stored preference, else the
 * automatic one for the zone their browser reports in the {@code tz} cookie (see {@link ViewerZoneResolver};
 * without the cookie that is {@code app.default-zone}, so a first visit gets EUR). The single place pages ask,
 * so the new-movement form, the receipt flow, the dashboard, insights and budgets agree.
 */
@Component
public class ViewerCurrencyResolver {

    private final DefaultCurrencyService preferences;
    private final ViewerZoneResolver zones;

    public ViewerCurrencyResolver(DefaultCurrencyService preferences,
                                  @Value("${app.default-zone:Europe/Rome}") String defaultZone) {
        this.preferences = preferences;
        this.zones = ViewerZoneResolver.withDefault(defaultZone);
    }

    /** The user's default currency, as seen from this request's browser. */
    public String resolve(long userId, HttpServletRequest request) {
        return DefaultCurrency.resolve(preferences.preference(userId).orElse(null), zones.resolve(request));
    }

    /** What "automatic" resolves to for this request's browser, for the settings page to show. */
    public String automatic(HttpServletRequest request) {
        return DefaultCurrency.automatic(zones.resolve(request));
    }
}
