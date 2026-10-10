package com.misfinanzas.expensetracker.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class LoginEmailMemoryTest {

    @Test
    void aRememberedEmailIsRecalledOnceAndThenGone() {
        MockHttpServletRequest request = new MockHttpServletRequest();

        LoginEmailMemory.remember(request, "ana@example.com");

        assertThat(LoginEmailMemory.recall(request)).isEqualTo("ana@example.com");
        assertThat(LoginEmailMemory.recall(request)).isNull();
    }

    @Test
    void theEmailIsTrimmedAndCappedToTheFieldLength() {
        MockHttpServletRequest request = new MockHttpServletRequest();

        LoginEmailMemory.remember(request, "  " + "a".repeat(2_000_000) + "  ");

        assertThat(LoginEmailMemory.recall(request)).hasSize(LoginEmailMemory.MAX_LENGTH);
    }

    @Test
    void aBlankOrMissingEmailCreatesNoSession() {
        for (String email : new String[] {null, "", "   "}) {
            MockHttpServletRequest request = new MockHttpServletRequest();

            LoginEmailMemory.remember(request, email);

            assertThat(request.getSession(false)).as("[" + email + "]").isNull();
        }
    }

    @Test
    void recallingWithoutASessionDoesNotCreateOne() {
        MockHttpServletRequest request = new MockHttpServletRequest();

        assertThat(LoginEmailMemory.recall(request)).isNull();
        assertThat(request.getSession(false)).isNull();
    }

    @Test
    void aNewAttemptReplacesThePreviousEmail() {
        MockHttpServletRequest request = new MockHttpServletRequest();

        LoginEmailMemory.remember(request, "ana@example.com");
        LoginEmailMemory.remember(request, "ben@example.com");

        assertThat(LoginEmailMemory.recall(request)).isEqualTo("ben@example.com");
    }
}
