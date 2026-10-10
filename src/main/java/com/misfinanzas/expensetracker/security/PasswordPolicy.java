package com.misfinanzas.expensetracker.security;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The one password policy, applied wherever a password is set: 12-64
 * characters, at most 72 UTF-8 bytes (BCrypt ignores anything beyond), not
 * the account's email, and not in the bundled common-password list.
 */
public final class PasswordPolicy {

    public static final int MIN_LENGTH = 12;
    public static final int MAX_LENGTH = 64;
    public static final int MAX_BYTES = 72;

    private static final String BUNDLED_LIST = "/security/common-passwords.txt";

    public enum Violation {
        TOO_SHORT,
        TOO_LONG,
        TOO_MANY_BYTES,
        EQUALS_EMAIL,
        COMMON
    }

    private final Set<String> common;

    private PasswordPolicy(Set<String> common) {
        this.common = common;
    }

    /** The policy backed by the list shipped in {@code security/common-passwords.txt}. */
    public static PasswordPolicy bundled() {
        try (InputStream in = PasswordPolicy.class.getResourceAsStream(BUNDLED_LIST)) {
            if (in == null) {
                throw new IllegalStateException("Missing classpath resource " + BUNDLED_LIST);
            }
            Set<String> words = new HashSet<>();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                String word = line.strip();
                if (!word.isEmpty() && !word.startsWith("#")) {
                    words.add(word.toLowerCase(Locale.ROOT));
                }
            }
            return new PasswordPolicy(Set.copyOf(words));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Every rule the password breaks; empty when it is acceptable. */
    public List<Violation> check(String password, String email) {
        List<Violation> violations = new ArrayList<>();
        if (password == null || password.codePointCount(0, password.length()) < MIN_LENGTH) {
            violations.add(Violation.TOO_SHORT);
            return violations;
        }
        if (password.codePointCount(0, password.length()) > MAX_LENGTH) {
            violations.add(Violation.TOO_LONG);
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            violations.add(Violation.TOO_MANY_BYTES);
        }
        if (email != null && password.equalsIgnoreCase(email.strip())) {
            violations.add(Violation.EQUALS_EMAIL);
        }
        if (common.contains(password.toLowerCase(Locale.ROOT))) {
            violations.add(Violation.COMMON);
        }
        return violations;
    }
}
