package com.misfinanzas.expensetracker.service;

import java.time.ZoneId;
import java.util.List;
import java.util.Set;

/**
 * The currency a user's new movements start with (issue #147). A stored preference always wins; without one the
 * default is "automatic": ARS for a viewer whose browser reports an Argentine time zone, EUR for everyone else
 * (including a first visit, where the zone is the configured default, Europe/Rome).
 *
 * <p>Pure: no I/O, so the rule is unit-tested on its own and every caller applies exactly the same one.
 */
public final class DefaultCurrency {

    /** The fallback for a viewer outside Argentina, and what the app used for everyone before the preference. */
    public static final String EUR = "EUR";
    public static final String ARS = "ARS";

    /**
     * The codes the settings page offers, in display order. Deliberately short: the currencies the app's users
     * actually keep accounts in. Anything else can still be typed on a single movement.
     */
    public static final List<String> CHOICES =
            List.of("ARS", "EUR", "USD", "BRL", "CLP", "UYU", "MXN", "GBP", "CHF");

    private static final String ARGENTINA_PREFIX = "America/Argentina/";

    /**
     * Pre-2008 tzdb ids, still accepted as links to the {@code America/Argentina/*} zones and still reported by
     * some systems. {@code ZoneId.of} keeps the id it was given, so they have to be listed. (A JDK whose tzdb
     * lacks one, as most lack {@code America/ComodRivadavia}, never builds it: the viewer's cookie then falls back
     * to the configured zone in {@code ViewerZoneResolver}. Listing it costs nothing if a future tzdb has it.)
     */
    private static final Set<String> ARGENTINA_LEGACY_IDS = Set.of(
            "America/Buenos_Aires", "America/Catamarca", "America/ComodRivadavia", "America/Cordoba",
            "America/Jujuy", "America/Mendoza", "America/Rosario");

    private DefaultCurrency() {
    }

    /**
     * The preference when there is one, else the automatic default for the viewer's zone.
     *
     * @param preference the stored code, or null (or blank) for "automatic"
     * @param viewerZone the viewer's time zone, or null when unknown (then EUR)
     */
    public static String resolve(String preference, ZoneId viewerZone) {
        if (preference != null && !preference.isBlank()) {
            return preference;
        }
        return automatic(viewerZone);
    }

    /** What "automatic" means for the zone: ARS in Argentina, EUR everywhere else (and for an unknown zone). */
    public static String automatic(ZoneId viewerZone) {
        return isArgentine(viewerZone) ? ARS : EUR;
    }

    static boolean isArgentine(ZoneId zone) {
        if (zone == null) {
            return false;
        }
        String id = zone.getId();
        return id.startsWith(ARGENTINA_PREFIX) || ARGENTINA_LEGACY_IDS.contains(id);
    }

    /** Whether the settings page may store the code: exactly one of {@link #CHOICES}, case-sensitive. */
    public static boolean isChoice(String code) {
        return code != null && CHOICES.contains(code);
    }
}
