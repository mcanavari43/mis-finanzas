package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.UserAiSettings;
import com.misfinanzas.expensetracker.extraction.ExtractionResult;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractionService;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractorFactory;
import com.misfinanzas.expensetracker.repository.UserAiSettingsRepository;
import com.misfinanzas.expensetracker.security.SecretCipher;
import com.misfinanzas.expensetracker.security.SecretCipherException;
import com.misfinanzas.expensetracker.security.SecretValue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;

/**
 * Reads a receipt with the signed-in user's own provider key: loads their
 * settings, decrypts the key (bound to the user and provider), builds the
 * extractor for that call and hands it the user's own category names.
 *
 * <p>Never throws: a user with no key, or whose stored key no longer decrypts
 * (for example after the master key changed), gets
 * {@link ExtractionResult#unreadable()} and so manual entry. Logs never carry
 * the key or the ciphertext.
 */
public class UserKeyReceiptExtractionService implements ReceiptExtractionService {

    private static final Logger log = LoggerFactory.getLogger(UserKeyReceiptExtractionService.class);

    private final UserAiSettingsRepository repository;
    private final SecretCipher cipher;
    private final ReceiptExtractorFactory factory;
    private final TransactionService transactionService;

    public UserKeyReceiptExtractionService(UserAiSettingsRepository repository, SecretCipher cipher,
                                           ReceiptExtractorFactory factory, TransactionService transactionService) {
        this.repository = repository;
        this.cipher = cipher;
        this.factory = factory;
        this.transactionService = transactionService;
    }

    @Override
    public ExtractionResult extract(long userId, byte[] image, String mediaType) {
        Optional<UserAiSettings> settings = repository.findByUserId(userId);
        if (settings.isEmpty()) {
            log.info("Receipt extraction skipped: userId={} has no AI key", userId);
            return ExtractionResult.unreadable();
        }
        UserAiSettings stored = settings.get();
        SecretValue key;
        try {
            key = cipher.decrypt(stored.getApiKeyCiphertext(), userId, stored.getProvider());
        } catch (SecretCipherException e) {
            log.warn("The stored AI key of userId={} provider={} could not be decrypted (was APP_MASTER_KEY "
                    + "changed?); falling back to manual entry", userId, stored.getProvider());
            return ExtractionResult.unreadable();
        }
        try {
            ReceiptExtractor extractor = factory.create(stored.getProvider(), key.reveal());
            return extractor.extract(image, mediaType, transactionService.categoryNames(userId));
        } catch (RuntimeException e) {
            log.warn("Receipt extraction failed for userId={} provider={} ({})", userId, stored.getProvider(),
                    e.getClass().getSimpleName());
            return ExtractionResult.unreadable();
        }
    }

    @Override
    public boolean hasKey(long userId) {
        return repository.findByUserId(userId).isPresent();
    }

    @Override
    public boolean isDisabled() {
        return false;
    }
}
