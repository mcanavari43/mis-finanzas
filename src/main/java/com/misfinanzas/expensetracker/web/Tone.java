package com.misfinanzas.expensetracker.web;

import java.util.Locale;

/** Wording style of the insights copy. Only the phrasing changes, never the numbers. */
public enum Tone {
    PASSIVE, NORMAL, ANGRY;

    /** Lower-case form used in message keys, the cookie and form values. */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Parses a cookie or form value; anything missing or unknown means {@link #NORMAL}. */
    public static Tone fromValue(String value) {
        if (value != null) {
            for (Tone tone : values()) {
                if (tone.key().equals(value.trim().toLowerCase(Locale.ROOT))) {
                    return tone;
                }
            }
        }
        return NORMAL;
    }
}
