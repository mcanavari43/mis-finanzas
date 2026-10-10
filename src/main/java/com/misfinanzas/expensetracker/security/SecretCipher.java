package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.domain.AiProvider;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Encrypts per-user API keys with AES-256-GCM.
 *
 * <p>Stored format: {@code v1:} + base64url(IV[12] || ciphertext || tag[16]).
 * The version prefix leaves room for a key rotation. The authenticated data is
 * {@code userId|PROVIDER}, so a row moved to another user, or one whose
 * provider column was edited, no longer decrypts.
 */
public final class SecretCipher {

    static final String VERSION_PREFIX = "v1:";

    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int TAG_BYTES = TAG_BITS / 8;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    /** @param masterKey exactly 32 bytes; only a {@link SecretKeySpec} copy is kept */
    public SecretCipher(byte[] masterKey) {
        if (masterKey == null || masterKey.length != KEY_BYTES) {
            throw new IllegalArgumentException("The master key must be exactly " + KEY_BYTES + " bytes");
        }
        this.key = new SecretKeySpec(masterKey, "AES");
    }

    public String encrypt(String plaintext, long userId, AiProvider provider) {
        if (plaintext == null || plaintext.isEmpty()) {
            throw new IllegalArgumentException("Nothing to encrypt");
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(userId, provider));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array();
            return VERSION_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption failed", e);
        }
    }

    public SecretValue decrypt(String stored, long userId, AiProvider provider) {
        if (stored == null || !stored.startsWith(VERSION_PREFIX)) {
            throw new SecretCipherException("Unrecognized secret format");
        }
        byte[] raw;
        try {
            raw = Base64.getUrlDecoder().decode(stored.substring(VERSION_PREFIX.length()));
        } catch (IllegalArgumentException e) {
            throw new SecretCipherException("Unrecognized secret format");
        }
        if (raw.length < IV_BYTES + TAG_BYTES + 1) {
            throw new SecretCipherException("Unrecognized secret format");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, raw, 0, IV_BYTES));
            cipher.updateAAD(aad(userId, provider));
            byte[] plain = cipher.doFinal(raw, IV_BYTES, raw.length - IV_BYTES);
            return new SecretValue(new String(plain, StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new SecretCipherException("The secret could not be decrypted");
        }
    }

    private static byte[] aad(long userId, AiProvider provider) {
        return (userId + "|" + provider.name()).getBytes(StandardCharsets.UTF_8);
    }
}
