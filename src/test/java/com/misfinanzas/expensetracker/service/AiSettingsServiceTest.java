package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AiProvider;
import com.misfinanzas.expensetracker.domain.UserAiSettings;
import com.misfinanzas.expensetracker.repository.UserAiSettingsRepository;
import com.misfinanzas.expensetracker.security.SecretCipher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class AiSettingsServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-09T10:00:00Z");
    private static final String KEY = "sk-or-v1-abcdef0123456789";

    private final UserAiSettingsRepository repository = mock(UserAiSettingsRepository.class);
    private final SecretCipher cipher = new SecretCipher(new byte[32]);
    private AiSettingsService service;

    @BeforeEach
    void setUp() {
        service = new AiSettingsService(repository, cipher, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private UserAiSettings savedRow() {
        ArgumentCaptor<UserAiSettings> captor = ArgumentCaptor.forClass(UserAiSettings.class);
        verify(repository).save(captor.capture());
        return captor.getValue();
    }

    private UserAiSettings existing(long userId, AiProvider provider, String key) {
        return new UserAiSettings(userId, provider, cipher.encrypt(key, userId, provider),
                key.substring(key.length() - 4), NOW.minusSeconds(3600));
    }

    @Test
    void findReturnsOnlyTheProviderAndTheHint() {
        when(repository.findByUserId(5L)).thenReturn(Optional.of(existing(5L, AiProvider.GEMINI, KEY)));

        AiSettingsService.AiSettingsView view = service.find(5L).orElseThrow();

        assertThat(view.provider()).isEqualTo(AiProvider.GEMINI);
        assertThat(view.keyHint()).isEqualTo("6789");
        assertThat(view.toString()).doesNotContain(KEY);
    }

    @Test
    void findIsEmptyWhenTheUserHasNoKey() {
        when(repository.findByUserId(5L)).thenReturn(Optional.empty());

        assertThat(service.find(5L)).isEmpty();
    }

    @Test
    void aFirstKeyIsEncryptedBoundToTheUserAndProvider() {
        when(repository.findByUserId(5L)).thenReturn(Optional.empty());

        service.save(5L, AiProvider.OPENROUTER, "  " + KEY + "  ");

        UserAiSettings row = savedRow();
        assertThat(row.getUserId()).isEqualTo(5L);
        assertThat(row.getProvider()).isEqualTo(AiProvider.OPENROUTER);
        assertThat(row.getKeyHint()).isEqualTo("6789");
        assertThat(row.getUpdatedAt()).isEqualTo(NOW);
        assertThat(row.getApiKeyCiphertext()).startsWith("v1:").doesNotContain(KEY);
        assertThat(cipher.decrypt(row.getApiKeyCiphertext(), 5L, AiProvider.OPENROUTER).reveal()).isEqualTo(KEY);
        assertThatThrownBy(() -> cipher.decrypt(row.getApiKeyCiphertext(), 6L, AiProvider.OPENROUTER))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> cipher.decrypt(row.getApiKeyCiphertext(), 5L, AiProvider.GEMINI))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void aNewKeyReplacesTheStoredOneAndMayChangeTheProvider() {
        UserAiSettings current = existing(5L, AiProvider.OPENROUTER, KEY);
        when(repository.findByUserId(5L)).thenReturn(Optional.of(current));

        service.save(5L, AiProvider.GEMINI, "AIzaSyNEWKEY-0000-ABCDEF");

        UserAiSettings row = savedRow();
        assertThat(row).isSameAs(current);
        assertThat(row.getProvider()).isEqualTo(AiProvider.GEMINI);
        assertThat(row.getKeyHint()).isEqualTo("CDEF");
        assertThat(row.getUpdatedAt()).isEqualTo(NOW);
        assertThat(cipher.decrypt(row.getApiKeyCiphertext(), 5L, AiProvider.GEMINI).reveal())
                .isEqualTo("AIzaSyNEWKEY-0000-ABCDEF");
    }

    @Test
    void aBlankKeyKeepsTheExistingKeyUntouched() {
        UserAiSettings current = existing(5L, AiProvider.GEMINI, KEY);
        String ciphertext = current.getApiKeyCiphertext();
        when(repository.findByUserId(5L)).thenReturn(Optional.of(current));

        service.save(5L, AiProvider.GEMINI, "   ");
        service.save(5L, AiProvider.GEMINI, null);

        assertThat(current.getApiKeyCiphertext()).isEqualTo(ciphertext);
        verify(repository, never()).save(any());
    }

    @Test
    void aBlankKeyWithoutAnExistingOneIsRejected() {
        when(repository.findByUserId(5L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.save(5L, AiProvider.GEMINI, ""))
                .isInstanceOfSatisfying(AiSettingsRejectedException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("settings.ai.keyRequired"));
        verify(repository, never()).save(any());
    }

    @Test
    void changingTheProviderWithoutANewKeyIsRejected() {
        UserAiSettings current = existing(5L, AiProvider.OPENROUTER, KEY);
        when(repository.findByUserId(5L)).thenReturn(Optional.of(current));

        assertThatThrownBy(() -> service.save(5L, AiProvider.GEMINI, ""))
                .isInstanceOfSatisfying(AiSettingsRejectedException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("settings.ai.providerNeedsKey"));
        assertThat(current.getProvider()).isEqualTo(AiProvider.OPENROUTER);
        verify(repository, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"short", "has space inside-0123456789", "tab\tinside-0123456789012", "\u00f1andu-key-0123456789012", "x", "nineteen-chars-1234"})
    void malformedKeysAreRejectedWithoutEchoingThem(String bad) {
        when(repository.findByUserId(5L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.save(5L, AiProvider.GEMINI, bad))
                .isInstanceOfSatisfying(AiSettingsRejectedException.class, e -> {
                    assertThat(e.getMessageKey()).isEqualTo("settings.ai.keyInvalid");
                    assertThat(String.valueOf(e.getMessage())).doesNotContain(bad.trim());
                });
        verify(repository, never()).save(any());
    }

    @Test
    void aKeyOfExactlyTwentyCharactersIsTheShortestAccepted() {
        when(repository.findByUserId(5L)).thenReturn(Optional.empty());

        service.save(5L, AiProvider.GEMINI, "k".repeat(19) + "Z");

        assertThat(savedRow().getKeyHint()).isEqualTo("kkkZ");
    }

    @Test
    void aKeyLongerThan256CharactersIsRejected() {
        when(repository.findByUserId(5L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.save(5L, AiProvider.GEMINI, "k".repeat(257)))
                .isInstanceOf(AiSettingsRejectedException.class);
        service.save(5L, AiProvider.GEMINI, "k".repeat(256));
        assertThat(savedRow().getApiKeyCiphertext().length()).isLessThan(1024);
    }

    @Test
    void aMissingProviderIsABadRequest() {
        assertThatThrownBy(() -> service.save(5L, null, KEY)).isInstanceOf(IllegalArgumentException.class);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void removeDeletesOnlyThatUsersRow() {
        service.remove(5L);

        verify(repository).deleteByUserId(5L);
        verifyNoMoreInteractions(repository);
    }
}
