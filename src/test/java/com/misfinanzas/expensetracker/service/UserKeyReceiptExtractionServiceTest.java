package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AiProvider;
import com.misfinanzas.expensetracker.domain.UserAiSettings;
import com.misfinanzas.expensetracker.extraction.ExtractionResult;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractor;
import com.misfinanzas.expensetracker.extraction.ReceiptExtractorFactory;
import com.misfinanzas.expensetracker.repository.UserAiSettingsRepository;
import com.misfinanzas.expensetracker.security.SecretCipher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class UserKeyReceiptExtractionServiceTest {

    private static final String KEY = "sk-or-v1-abcdef0123456789";
    private static final byte[] IMAGE = {1, 2, 3};

    private final UserAiSettingsRepository repository = mock(UserAiSettingsRepository.class);
    private final ReceiptExtractorFactory factory = mock(ReceiptExtractorFactory.class);
    private final ReceiptExtractor extractor = mock(ReceiptExtractor.class);
    private final TransactionService transactions = mock(TransactionService.class);
    private SecretCipher cipher;
    private UserKeyReceiptExtractionService service;

    private static byte[] masterKey(int fill) {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte) fill);
        return key;
    }

    @BeforeEach
    void setUp() {
        cipher = new SecretCipher(masterKey(7));
        service = new UserKeyReceiptExtractionService(repository, cipher, factory, transactions);
    }

    private void storeKey(long userId, AiProvider provider, SecretCipher with) {
        when(repository.findByUserId(userId)).thenReturn(Optional.of(new UserAiSettings(userId, provider,
                with.encrypt(KEY, userId, provider), KEY.substring(KEY.length() - 4), Instant.EPOCH)));
    }

    @Test
    void decryptsTheUsersKeyBuildsTheirExtractorAndPassesTheirCategories() {
        storeKey(5L, AiProvider.GEMINI, cipher);
        when(factory.create(AiProvider.GEMINI, KEY)).thenReturn(extractor);
        when(transactions.categoryNames(5L)).thenReturn(List.of("Zapatos"));
        ExtractionResult expected = new ExtractionResult("Shop", new BigDecimal("1.00"), LocalDate.of(2026, 6, 1),
                "Zapatos", "EUR", 0.9, true);
        when(extractor.extract(IMAGE, "image/png", List.of("Zapatos"))).thenReturn(expected);

        assertThat(service.extract(5L, IMAGE, "image/png")).isEqualTo(expected);
        verify(transactions, never()).categoryNames(1L);
    }

    @Test
    void withoutSettingsTheResultIsUnreadableAndNothingIsBuilt() {
        when(repository.findByUserId(5L)).thenReturn(Optional.empty());

        assertThat(service.extract(5L, IMAGE, "image/png").readable()).isFalse();
        verifyNoInteractions(factory);
    }

    @Test
    void aKeyThatNoLongerDecryptsIsUnreadableAndLogsAWarningWithoutSecrets(CapturedOutput output) {
        storeKey(5L, AiProvider.OPENROUTER, new SecretCipher(masterKey(9))); // as after a master-key change

        assertThat(service.extract(5L, IMAGE, "image/png").readable()).isFalse();

        verifyNoInteractions(factory);
        assertThat(output).contains("could not be decrypted").contains("userId=5").contains("OPENROUTER")
                .doesNotContain(KEY).doesNotContain("v1:");
    }

    @Test
    void aRowMovedToAnotherUserDoesNotDecrypt() {
        UserAiSettings moved = new UserAiSettings(6L, AiProvider.GEMINI, cipher.encrypt(KEY, 5L, AiProvider.GEMINI),
                "6789", Instant.EPOCH);
        when(repository.findByUserId(6L)).thenReturn(Optional.of(moved));

        assertThat(service.extract(6L, IMAGE, "image/png").readable()).isFalse();
        verifyNoInteractions(factory);
    }

    @Test
    void aFactoryFailureDegradesToUnreadable() {
        storeKey(5L, AiProvider.GEMINI, cipher);
        when(factory.create(any(), anyString())).thenThrow(new IllegalArgumentException("boom"));

        assertThat(service.extract(5L, IMAGE, "image/png").readable()).isFalse();
    }

    @Test
    void hasKeyReflectsWhetherTheUserSavedSettings() {
        when(repository.findByUserId(5L)).thenReturn(Optional.empty());
        storeKey(6L, AiProvider.GEMINI, cipher);

        assertThat(service.hasKey(5L)).isFalse();
        assertThat(service.hasKey(6L)).isTrue();
        assertThat(service.isDisabled()).isFalse();
    }
}
