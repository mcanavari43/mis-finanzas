package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AiProvider;
import com.misfinanzas.expensetracker.domain.UserAiSettings;
import com.misfinanzas.expensetracker.repository.UserAiSettingsRepository;
import com.misfinanzas.expensetracker.security.SecretCipher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.util.Optional;

/**
 * Lets a user choose a receipt-reading provider and keep an API key for it.
 * The key is write-only: it is encrypted straight away (bound to the user and
 * provider) and only the provider and a 4-character hint ever come back out.
 * Nothing here logs or returns the key.
 */
public class AiSettingsService {

    private static final Logger log = LoggerFactory.getLogger(AiSettingsService.class);

    /** Real provider keys are 39+ characters; 20+ keeps the 4-character hint a small fraction of the key. */
    static final int MIN_KEY_LENGTH = 20;
    static final int MAX_KEY_LENGTH = 256;
    private static final int HINT_LENGTH = 4;

    private final UserAiSettingsRepository repository;
    private final SecretCipher cipher;
    private final Clock clock;

    public AiSettingsService(UserAiSettingsRepository repository, SecretCipher cipher, Clock clock) {
        this.repository = repository;
        this.cipher = cipher;
        this.clock = clock;
    }

    /** What the settings page may show: the provider and the last characters of the key. */
    public record AiSettingsView(AiProvider provider, String keyHint) {
    }

    public Optional<AiSettingsView> find(long userId) {
        return repository.findByUserId(userId)
                .map(settings -> new AiSettingsView(settings.getProvider(), settings.getKeyHint()));
    }

    /**
     * Saves the provider and, when {@code rawKey} is not blank, a new key. A blank key
     * keeps the stored one, but only for the same provider: a key is bound to its
     * provider, so switching needs a new key.
     *
     * @throws AiSettingsRejectedException when the key is missing, malformed, or the provider changes without one
     */
    public void save(long userId, AiProvider provider, String rawKey) {
        if (provider == null) {
            throw new IllegalArgumentException("Provider is required");
        }
        String key = rawKey == null ? "" : rawKey.trim();
        Optional<UserAiSettings> current = repository.findByUserId(userId);

        if (key.isEmpty()) {
            if (current.isEmpty()) {
                throw new AiSettingsRejectedException("settings.ai.keyRequired");
            }
            if (current.get().getProvider() != provider) {
                throw new AiSettingsRejectedException("settings.ai.providerNeedsKey");
            }
            return;
        }
        if (!isAcceptable(key)) {
            throw new AiSettingsRejectedException("settings.ai.keyInvalid");
        }

        String ciphertext = cipher.encrypt(key, userId, provider);
        String hint = key.substring(key.length() - HINT_LENGTH);
        UserAiSettings settings = current.orElse(null);
        if (settings == null) {
            settings = new UserAiSettings(userId, provider, ciphertext, hint, clock.instant());
        } else {
            settings.replace(provider, ciphertext, hint, clock.instant());
        }
        repository.save(settings);
        log.info("AI settings saved: userId={} provider={}", userId, provider);
    }

    public void remove(long userId) {
        int removed = repository.deleteByUserId(userId);
        log.info("AI settings removed: userId={} rows={}", userId, removed);
    }

    /** Printable ASCII only (no spaces or controls), within the length the column and the hint allow. */
    private static boolean isAcceptable(String key) {
        if (key.length() < MIN_KEY_LENGTH || key.length() > MAX_KEY_LENGTH) {
            return false;
        }
        return key.chars().allMatch(c -> c > 0x20 && c < 0x7F);
    }
}
