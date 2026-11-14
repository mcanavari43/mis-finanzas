package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.security.RegistrationSignIn;
import com.misfinanzas.expensetracker.service.AccountTokenService;
import com.misfinanzas.expensetracker.service.OpenRegistrationPolicy;
import com.misfinanzas.expensetracker.service.RegistrationRejectedException;
import com.misfinanzas.expensetracker.service.RegistrationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * The registration page in isolation (security filters off; the real chain, CSRF and the
 * permitAll rule are exercised in {@code RegistrationFlowIntegrationTest}).
 */
@WebMvcTest(RegistrationController.class)
@AutoConfigureMockMvc(addFilters = false)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
@Import(RegistrationControllerTest.SystemClock.class)
class RegistrationControllerTest {

    @TestConfiguration
    static class SystemClock {
        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }
    }

    private static final String TOKEN = "T0kenT0kenT0kenT0kenT0kenT0kenT0kenT0kenT0k";
    private static final String PASSWORD = "correct-horse-battery";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RegistrationService registration;

    @MockitoBean
    private AccountTokenService tokens;

    @MockitoBean
    private RateLimiter limiter;

    @MockitoBean
    private RegistrationSignIn signIn;

    @BeforeEach
    void validTokenByDefault() {
        when(tokens.isRedeemable(TOKEN, TokenPurpose.INVITATION)).thenReturn(true);
        when(limiter.tryAcquire(anyString(), anyInt(), any())).thenReturn(true);
    }

    @Test
    void theFormLetsPasswordManagersSaveAndGenerateThePassword() throws Exception {
        String html = mockMvc.perform(get("/register").param("token", TOKEN)).andReturn().getResponse()
                .getContentAsString();

        assertThat(html).doesNotContain("autocomplete=\"off\"");
        assertThat(html).contains("autocomplete=\"username\"").contains("autocomplete=\"new-password\"");
        assertThat(html).contains("passwordrules=\"minlength: 12; maxlength: 64;\"");
    }

    @Test
    void aValidLinkShowsTheFormWithTheTokenInAHiddenField() throws Exception {
        mockMvc.perform(get("/register").param("token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(view().name("register"))
                .andExpect(content().string(containsString("name=\"email\"")))
                .andExpect(content().string(containsString("name=\"password\"")))
                .andExpect(content().string(containsString("name=\"confirmPassword\"")))
                .andExpect(content().string(containsString("type=\"hidden\"")))
                .andExpect(content().string(containsString(TOKEN)));
    }

    @Test
    void theFormPostsToRegisterAndNeverPutsTheTokenInTheActionUrl() throws Exception {
        mockMvc.perform(get("/register").param("token", TOKEN))
                .andExpect(content().string(containsString("action=\"/register\"")))
                .andExpect(content().string(not(containsString("/register?token"))));
    }

    @Test
    void anInvalidLinkShowsTheLinkIsNotValidAndNoForm() throws Exception {
        when(tokens.isRedeemable("expired", TokenPurpose.INVITATION)).thenReturn(false);

        mockMvc.perform(get("/register").param("token", "expired"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("register"))
                .andExpect(content().string(containsString("invitación no es válida")))
                .andExpect(content().string(not(containsString("name=\"password\""))))
                .andExpect(content().string(not(containsString("expired"))));
    }

    @Test
    void aMissingTokenIsTheSameAsAnInvalidOne() throws Exception {
        mockMvc.perform(get("/register"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(containsString("invitación no es válida")));
    }

    @Test
    void aSuccessfulRegistrationRedirectsToLoginWithoutSigningIn() throws Exception {
        mockMvc.perform(post("/register").param("token", TOKEN).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/dashboard"));

        verify(registration).register(TOKEN, "ana@example.com", PASSWORD, Locale.forLanguageTag("es"));
    }

    @Test
    void aSuccessfulRegistrationFlashesTheRegistrationCompletedEvent() throws Exception {
        mockMvc.perform(post("/register").param("token", TOKEN).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(flash().attribute("analyticsEvent", "registration-completed"));
    }

    @Test
    void aRejectedRegistrationFlashesNoEvent() throws Exception {
        doThrow(new RegistrationRejectedException("token", "register.token.invalid"))
                .when(registration).register(anyString(), anyString(), anyString(), any(Locale.class));

        mockMvc.perform(post("/register").param("token", "used-token").param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(flash().attributeCount(0));
        mockMvc.perform(post("/register").param("token", TOKEN).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD + "x"))
                .andExpect(flash().attributeCount(0));
    }

    @Test
    void theNewAccountIsCreatedInTheLanguageOfTheRequest() throws Exception {
        mockMvc.perform(post("/register").param("token", TOKEN).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD)
                        .cookie(new jakarta.servlet.http.Cookie("lang", "it")))
                .andExpect(status().is3xxRedirection());

        verify(registration).register(TOKEN, "ana@example.com", PASSWORD, Locale.forLanguageTag("it"));
    }

    @Test
    void aDuplicateEmailIsAFormErrorAndTheFormKeepsTheEmailButNotThePassword() throws Exception {
        doThrow(new RegistrationRejectedException("email", "register.email.taken"))
                .when(registration).register(eq(TOKEN), eq("ana@example.com"), eq(PASSWORD), any(Locale.class));

        mockMvc.perform(post("/register").param("token", TOKEN).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().isOk())
                .andExpect(view().name("register"))
                .andExpect(model().attributeHasFieldErrorCode("form", "email", "register.email.taken"))
                .andExpect(content().string(containsString("ya est")))
                .andExpect(content().string(containsString("value=\"ana@example.com\"")))
                .andExpect(content().string(not(containsString(PASSWORD))))
                .andExpect(content().string(containsString(TOKEN)));
    }

    @Test
    void aPolicyViolationIsAFieldErrorOnThePassword() throws Exception {
        doThrow(new RegistrationRejectedException("password", "register.password.tooShort"))
                .when(registration).register(eq(TOKEN), anyString(), anyString(), any(Locale.class));

        mockMvc.perform(post("/register").param("token", TOKEN).param("email", "ana@example.com")
                        .param("password", "short-pw-1").param("confirmPassword", "short-pw-1"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("form", "password", "register.password.tooShort"))
                .andExpect(content().string(not(containsString("short-pw-1"))));
    }

    @Test
    void aMismatchedConfirmationIsRejectedWithoutCallingTheService() throws Exception {
        mockMvc.perform(post("/register").param("token", TOKEN).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD + "x"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("form", "confirmPassword", "register.password.mismatch"))
                .andExpect(content().string(not(containsString(PASSWORD))));

        verifyNoInteractions(registration);
    }

    @Test
    void anInvalidTokenOnPostShowsTheInvalidLinkPage() throws Exception {
        doThrow(new RegistrationRejectedException("token", "register.token.invalid"))
                .when(registration).register(anyString(), anyString(), anyString(), any(Locale.class));

        mockMvc.perform(post("/register").param("token", "used-token").param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().isNotFound())
                .andExpect(view().name("register"))
                .andExpect(content().string(containsString("invitación no es válida")))
                .andExpect(content().string(not(containsString("used-token"))))
                .andExpect(content().string(not(containsString(PASSWORD))));
    }

    @Test
    void theFormObjectNeverPrintsThePasswordOrTheToken() {
        RegistrationForm form = new RegistrationForm();
        form.setToken(TOKEN);
        form.setEmail("ana@example.com");
        form.setPassword(PASSWORD);
        form.setConfirmPassword(PASSWORD);

        assertThat(form.toString()).doesNotContain(PASSWORD).doesNotContain(TOKEN);
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor from(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    private void postWith(String token, String email, String password, String confirm) throws Exception {
        mockMvc.perform(post("/register").with(from("203.0.113.9")).param("token", token).param("email", email)
                .param("password", password).param("confirmPassword", confirm));
    }

    @Test
    void aValidLinkIsCheckedAgainstTheBlockButNeverCounted() throws Exception {
        mockMvc.perform(get("/register").param("token", TOKEN).with(from("203.0.113.9")))
                .andExpect(status().isOk());

        verify(limiter).isBlocked("register:203.0.113.9", RegistrationController.ATTEMPT_LIMIT,
                RegistrationController.WINDOW);
        verify(limiter, never()).tryAcquire(anyString(), anyInt(), any());
        verify(limiter, never()).record(anyString(), any());
        assertThat(RegistrationController.WINDOW).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void aSuccessfulRegistrationIsNotCounted() throws Exception {
        postWith(TOKEN, "ana@example.com", PASSWORD, PASSWORD);

        verify(limiter, never()).tryAcquire(anyString(), anyInt(), any());
    }

    @Test
    void anInvalidLinkCountsAsOneFailedAttemptPerAddress() throws Exception {
        mockMvc.perform(get("/register").param("token", "expired").with(from("203.0.113.9")))
                .andExpect(status().isNotFound());

        verify(limiter).tryAcquire("register:203.0.113.9", RegistrationController.ATTEMPT_LIMIT,
                RegistrationController.WINDOW);
    }

    @Test
    void aRejectedRegistrationCountsAsAFailedAttempt() throws Exception {
        doThrow(new RegistrationRejectedException("email", "register.email.taken"))
                .when(registration).register(anyString(), anyString(), anyString(), any(Locale.class));

        postWith(TOKEN, "ana@example.com", PASSWORD, PASSWORD);

        verify(limiter).tryAcquire("register:203.0.113.9", RegistrationController.ATTEMPT_LIMIT,
                RegistrationController.WINDOW);
    }

    @Test
    void aBadTokenOnPostCountsAsAFailedAttempt() throws Exception {
        doThrow(new RegistrationRejectedException("token", "register.token.invalid"))
                .when(registration).register(anyString(), anyString(), anyString(), any(Locale.class));

        postWith("used", "ana@example.com", PASSWORD, PASSWORD);

        verify(limiter).tryAcquire(eq("register:203.0.113.9"), anyInt(), any());
    }

    @Test
    void aTypoInThePasswordConfirmationIsNotCounted() throws Exception {
        postWith(TOKEN, "ana@example.com", PASSWORD, PASSWORD + "x");

        verify(limiter, never()).tryAcquire(anyString(), anyInt(), any());
    }

    @Test
    void theFailureThatReachesTheLimitIsAnswered429() throws Exception {
        when(limiter.tryAcquire(anyString(), anyInt(), any())).thenReturn(false);

        mockMvc.perform(get("/register").param("token", "expired"))
                .andExpect(status().isTooManyRequests())
                .andExpect(view().name("register"));
    }

    @Test
    void aBlockedAddressGets429OnBothVerbsAndNothingIsRedeemedOrChecked() throws Exception {
        when(limiter.isBlocked(anyString(), eq(RegistrationController.ATTEMPT_LIMIT), any())).thenReturn(true);

        mockMvc.perform(get("/register").param("token", TOKEN))
                .andExpect(status().isTooManyRequests())
                .andExpect(view().name("register"))
                .andExpect(content().string(containsString("Demasiados intentos")))
                .andExpect(content().string(not(containsString(TOKEN))));
        mockMvc.perform(post("/register").param("token", TOKEN).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().isTooManyRequests());

        verifyNoInteractions(registration);
        verify(tokens, never()).isRedeemable(anyString(), any());
        verify(limiter, never()).tryAcquire(anyString(), anyInt(), any());
    }

    @Test
    void theTokenNeverReachesTheLogs(CapturedOutput output) throws Exception {
        mockMvc.perform(get("/register").param("token", TOKEN));
        mockMvc.perform(post("/register").param("token", TOKEN).param("email", "ana@example.com")
                .param("password", PASSWORD).param("confirmPassword", PASSWORD));

        assertThat(output.getAll()).doesNotContain(TOKEN).doesNotContain(PASSWORD);
    }

    private void openSignUp() {
        when(registration.isOpen()).thenReturn(true);
        when(registration.openPolicy()).thenReturn(new OpenRegistrationPolicy(true, 3, 50));
    }

    @Test
    void withSignUpOpenTheFormWithoutATokenIsShownWithNoHiddenTokenField() throws Exception {
        openSignUp();

        mockMvc.perform(get("/register"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"email\"")))
                .andExpect(content().string(not(containsString("name=\"token\""))));
        verify(tokens, never()).isRedeemable(any(), any());
    }

    @Test
    void withSignUpOpenAPostWithoutATokenCreatesTheAccountAndCountsItForTheAddress() throws Exception {
        openSignUp();

        mockMvc.perform(post("/register")
                        .sessionAttr(RegistrationController.RENDERED_AT, Instant.now().minusSeconds(10)).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(redirectedUrl("/dashboard"));

        verify(registration).registerOpen(eq("ana@example.com"), eq(PASSWORD), any(Locale.class));
        verify(registration, never()).register(any(), any(), any(), any());
        verify(limiter).record(eq(RegistrationController.signUpAccountsKey("127.0.0.1")), any(Duration.class));
    }

    @Test
    void withSignUpOpenAnAddressOverItsAttemptsIsThrottledBeforeAnyWork() throws Exception {
        openSignUp();
        when(limiter.tryAcquire(eq(RegistrationController.signUpAttemptKey("127.0.0.1")), anyInt(), any()))
                .thenReturn(false);

        mockMvc.perform(post("/register")
                        .sessionAttr(RegistrationController.RENDERED_AT, Instant.now().minusSeconds(10)).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().isTooManyRequests());

        verify(registration, never()).registerOpen(any(), any(), any());
    }

    @Test
    void withSignUpOpenAnAddressOverItsDailyAccountsIsThrottled() throws Exception {
        openSignUp();
        when(limiter.isBlocked(eq(RegistrationController.signUpAccountsKey("127.0.0.1")), eq(3), any()))
                .thenReturn(true);

        mockMvc.perform(post("/register")
                        .sessionAttr(RegistrationController.RENDERED_AT, Instant.now().minusSeconds(10)).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().isTooManyRequests());

        verify(registration, never()).registerOpen(any(), any(), any());
    }

    @Test
    void withSignUpOpenTheDailyCapAnswersServiceUnavailableAndCountsNoAccount() throws Exception {
        openSignUp();
        doThrow(new RegistrationRejectedException("capacity", "register.full"))
                .when(registration).registerOpen(any(), any(), any());

        mockMvc.perform(post("/register")
                        .sessionAttr(RegistrationController.RENDERED_AT, Instant.now().minusSeconds(10)).param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().isServiceUnavailable())
                .andExpect(model().attribute("page", "FULL"));

        verify(limiter, never()).record(eq(RegistrationController.signUpAccountsKey("127.0.0.1")), any());
    }

    @Test
    void withSignUpClosedAPostWithoutATokenNeverReachesOpenSignUp() throws Exception {
        doThrow(new RegistrationRejectedException("token", "register.token.invalid"))
                .when(registration).register(any(), any(), any(), any());

        mockMvc.perform(post("/register").param("email", "ana@example.com")
                        .param("password", PASSWORD).param("confirmPassword", PASSWORD))
                .andExpect(status().isNotFound());

        verify(registration, never()).registerOpen(any(), any(), any());
    }
}
