package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;

/**
 * Reads and stores a user's default currency ({@code users.default_currency}). Every method takes the
 * authenticated account's id, so no request can read or change another account's preference. A stored NULL is
 * "automatic" (see {@link DefaultCurrency}); turning it into a code needs the viewer's zone, which is the web
 * layer's {@code ViewerCurrencyResolver}.
 */
public class DefaultCurrencyService {

    private static final Logger log = LoggerFactory.getLogger(DefaultCurrencyService.class);

    private final UserRepository users;

    public DefaultCurrencyService(UserRepository users) {
        this.users = users;
    }

    /** The code the user chose; empty when the preference is "automatic". */
    public Optional<String> preference(long userId) {
        return users.findDefaultCurrencyById(userId);
    }

    /**
     * Stores the choice: one of {@link DefaultCurrency#CHOICES}, or null/blank to go back to "automatic".
     *
     * @throws DefaultCurrencyRejectedException for any other value (only a hand-made request can send one)
     */
    public void save(long userId, String code) {
        String value = code == null || code.isBlank() ? null : code.strip();
        if (value != null && !DefaultCurrency.isChoice(value)) {
            throw new DefaultCurrencyRejectedException("settings.currency.invalid");
        }
        users.updateDefaultCurrency(userId, value);
        log.info("Default currency saved: {}", value == null ? "automatic" : value);
    }
}
