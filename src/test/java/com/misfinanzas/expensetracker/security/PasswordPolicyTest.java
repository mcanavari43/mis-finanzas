package com.misfinanzas.expensetracker.security;

import com.misfinanzas.expensetracker.security.PasswordPolicy.Violation;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PasswordPolicyTest {

    private static final String EMAIL = "ana.garcia@example.com";

    private final PasswordPolicy policy = PasswordPolicy.bundled();

    @Test
    void acceptsAStrongPassword() {
        assertThat(policy.check("correct-horse-battery", EMAIL)).isEmpty();
    }

    @Test
    void rejectsElevenCharactersButAcceptsTwelve() {
        assertThat(policy.check("a1b2c3d4e5f", EMAIL)).containsExactly(Violation.TOO_SHORT);
        assertThat(policy.check("a1b2c3d4e5f6", EMAIL)).isEmpty();
    }

    @Test
    void acceptsSixtyFourCharactersButRejectsSixtyFive() {
        assertThat(policy.check("x7".repeat(32), EMAIL)).isEmpty();
        assertThat(policy.check("x7".repeat(32) + "y", EMAIL)).containsExactly(Violation.TOO_LONG);
    }

    @Test
    void rejectsPasswordsOverSeventyTwoUtf8BytesEvenWhenShortInCharacters() {
        String fortyAccents = "é".repeat(40); // 40 characters, 80 bytes
        String thirtySixAccents = "é".repeat(36); // 36 characters, exactly 72 bytes

        assertThat(policy.check(fortyAccents, EMAIL)).containsExactly(Violation.TOO_MANY_BYTES);
        assertThat(policy.check(thirtySixAccents, EMAIL)).isEmpty();
    }

    @Test
    void rejectsThePasswordEqualToTheEmailIgnoringCase() {
        assertThat(policy.check("Ana.Garcia@Example.com", EMAIL)).containsExactly(Violation.EQUALS_EMAIL);
        assertThat(policy.check("ana.garcia@example.org", EMAIL)).isEmpty();
    }

    @Test
    void rejectsCommonPasswordsIgnoringCase() {
        assertThat(policy.check("qwerty123456", EMAIL)).containsExactly(Violation.COMMON);
        assertThat(policy.check("QWERTY123456", EMAIL)).containsExactly(Violation.COMMON);
        assertThat(policy.check("qwerty123457", EMAIL)).isEmpty();
    }

    @Test
    void treatsNullAndShortInputsAsTooShort() {
        assertThat(policy.check("short", EMAIL)).containsExactly(Violation.TOO_SHORT);
        assertThat(policy.check(null, EMAIL)).containsExactly(Violation.TOO_SHORT);
    }
}
