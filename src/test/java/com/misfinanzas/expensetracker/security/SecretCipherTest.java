package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.domain.AiProvider;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecretCipherTest {

    private static final byte[] MASTER = new byte[32];
    private static final String KEY = "sk-or-v1-abcdef0123456789";

    static {
        for (int i = 0; i < MASTER.length; i++) {
            MASTER[i] = (byte) (i + 1);
        }
    }

    private final SecretCipher cipher = new SecretCipher(MASTER);

    @Test
    void roundTripsTheKey() {
        String stored = cipher.encrypt(KEY, 42L, AiProvider.GEMINI);

        assertThat(cipher.decrypt(stored, 42L, AiProvider.GEMINI).reveal()).isEqualTo(KEY);
    }

    @Test
    void roundTripsNonAsciiText() {
        String stored = cipher.encrypt("clave-ñ-€", 1L, AiProvider.OPENROUTER);

        assertThat(cipher.decrypt(stored, 1L, AiProvider.OPENROUTER).reveal()).isEqualTo("clave-ñ-€");
    }

    @Test
    void storedFormatIsVersionedAndHidesThePlaintext() {
        String stored = cipher.encrypt(KEY, 42L, AiProvider.GEMINI);

        assertThat(stored).startsWith("v1:").doesNotContain(KEY);
        byte[] raw = Base64.getUrlDecoder().decode(stored.substring("v1:".length()));
        // IV (12) + ciphertext (same length as the plaintext) + GCM tag (16)
        assertThat(raw).hasSize(12 + KEY.getBytes(StandardCharsets.UTF_8).length + 16);
    }

    @Test
    void everyEncryptionUsesAFreshIv() {
        String first = cipher.encrypt(KEY, 42L, AiProvider.GEMINI);
        String second = cipher.encrypt(KEY, 42L, AiProvider.GEMINI);

        assertThat(first).isNotEqualTo(second);
        assertThat(cipher.decrypt(second, 42L, AiProvider.GEMINI).reveal()).isEqualTo(KEY);
    }

    @Test
    void anotherUserCannotDecryptTheCiphertext() {
        String stored = cipher.encrypt(KEY, 42L, AiProvider.GEMINI);

        assertThatThrownBy(() -> cipher.decrypt(stored, 43L, AiProvider.GEMINI))
                .isInstanceOf(SecretCipherException.class);
    }

    @Test
    void anotherProviderCannotDecryptTheCiphertext() {
        String stored = cipher.encrypt(KEY, 42L, AiProvider.GEMINI);

        assertThatThrownBy(() -> cipher.decrypt(stored, 42L, AiProvider.OPENROUTER))
                .isInstanceOf(SecretCipherException.class);
    }

    @Test
    void aDifferentMasterKeyCannotDecrypt() {
        String stored = cipher.encrypt(KEY, 42L, AiProvider.GEMINI);
        byte[] other = MASTER.clone();
        other[0] ^= 1;

        assertThatThrownBy(() -> new SecretCipher(other).decrypt(stored, 42L, AiProvider.GEMINI))
                .isInstanceOf(SecretCipherException.class);
    }

    @Test
    void tamperedCiphertextIsRejected() {
        String stored = cipher.encrypt(KEY, 42L, AiProvider.GEMINI);
        byte[] raw = Base64.getUrlDecoder().decode(stored.substring(3));
        raw[raw.length - 20] ^= 1;
        String tampered = "v1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);

        assertThatThrownBy(() -> cipher.decrypt(tampered, 42L, AiProvider.GEMINI))
                .isInstanceOf(SecretCipherException.class);
    }

    @Test
    void malformedInputIsRejectedWithoutLeakingIt() {
        for (String bad : new String[] {null, "", "v1:", "v1:@@@", "v2:AAAA", "plain-key", "v1:AAAA"}) {
            assertThatThrownBy(() -> cipher.decrypt(bad, 42L, AiProvider.GEMINI))
                    .as("input %s", bad)
                    .isInstanceOf(SecretCipherException.class);
        }
    }

    @Test
    void failureMessagesNeverContainKeyMaterial() {
        String stored = cipher.encrypt(KEY, 42L, AiProvider.GEMINI);

        assertThatThrownBy(() -> cipher.decrypt(stored, 43L, AiProvider.GEMINI))
                .hasMessageNotContaining(KEY)
                .hasMessageNotContaining(stored);
    }

    @Test
    void masterKeyMustBeExactly32Bytes() {
        assertThatThrownBy(() -> new SecretCipher(new byte[16])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SecretCipher(new byte[33])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SecretCipher(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void emptyPlaintextIsRefused() {
        assertThatThrownBy(() -> cipher.encrypt("", 42L, AiProvider.GEMINI))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipher.encrypt(null, 42L, AiProvider.GEMINI))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void secretValueMasksItselfEverywhere() {
        SecretValue value = new SecretValue(KEY);

        assertThat(value.toString()).isEqualTo("****").doesNotContain(KEY);
        assertThat(String.valueOf(value)).doesNotContain(KEY);
        assertThat("value=" + value).doesNotContain(KEY);
        assertThat(value.reveal()).isEqualTo(KEY);
    }
}
