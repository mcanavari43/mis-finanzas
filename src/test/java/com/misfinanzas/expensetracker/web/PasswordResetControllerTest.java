package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.RateLimiter;
import com.misfinanzas.expensetracker.service.PasswordChangedNoticeService;
import com.misfinanzas.expensetracker.service.PasswordRejectedException;
import com.misfinanzas.expensetracker.service.PasswordResetService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * The reset page in isolation (security filters off; the real chain, CSRF and the permitAll rule
 * are exercised in {@code PasswordResetFlowIntegrationTest}).
 */
@WebMvcTest(PasswordResetController.class)
@AutoConfigureMockMvc(addFilters = false)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class PasswordResetControllerTest {

    private static final String TOKEN = "T0kenT0kenT0kenT0kenT0kenT0kenT0kenT0kenT0k";
    private static final String PASSWORD = "correct-horse-battery";
    private static final String ADDRESS = "203.0.113.9";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PasswordResetService reset;

    @MockitoBean
    private PasswordChangedNoticeService passwordChangedNotice;

    @MockitoBean
    private RateLimiter limiter;

    @BeforeEach
    void validTokenByDefault() {
        when(reset.isRedeemable(TOKEN)).thenReturn(true);
        when(limiter.tryAcquire(anyString(), anyInt(), any())).thenReturn(true);
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor from(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    private void postWith(String token, String password, String confirm) throws Exception {
        mockMvc.perform(post("/reset").with(from(ADDRESS)).param("token", token).param("password", password)
                .param("confirmPassword", confirm));
    }

    @Test
    void aValidLinkShowsTheFormWithTheTokenInAHiddenFieldAndNoEmailField() throws Exception {
        mockMvc.perform(get("/reset").param("token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(view().name("reset"))
                .andExpect(content().string(containsString("name=\"password\"")))
                .andExpect(content().string(containsString("name=\"confirmPassword\"")))
                .andExpect(content().string(containsString("type=\"hidden\"")))
                .andExpect(content().string(containsString(TOKEN)))
                .andExpect(content().string(not(containsString("name=\"email\""))));
    }

    @Test
    void theFormLetsPasswordManagersSaveThePasswordForTheTargetAccount() throws Exception {
        when(reset.accountEmail(TOKEN)).thenReturn(java.util.Optional.of("ana@example.com"));

        String html = mockMvc.perform(get("/reset").param("token", TOKEN)).andReturn().getResponse()
                .getContentAsString();

        assertThat(html).doesNotContain("autocomplete=\"off\"");
        assertThat(html).containsPattern("name=\"username\"[^>]*autocomplete=\"username\"|autocomplete=\"username\"[^>]*name=\"username\"");
        assertThat(html).contains("value=\"ana@example.com\"");
        assertThat(html).contains("passwordrules=\"minlength: 12; maxlength: 64;\"");
    }

    @Test
    void withoutAKnownAccountThereIsNoUsernameField() throws Exception {
        mockMvc.perform(get("/reset").param("token", TOKEN))
                .andExpect(content().string(not(containsString("autocomplete=\"username\""))));
    }

    @Test
    void theFormPostsToResetAndNeverPutsTheTokenInTheActionUrl() throws Exception {
        mockMvc.perform(get("/reset").param("token", TOKEN))
                .andExpect(content().string(containsString("action=\"/reset\"")))
                .andExpect(content().string(not(containsString("/reset?token"))));
    }

    @Test
    void anInvalidLinkIsA404WithTheLinkIsNotValidTextAndNoForm() throws Exception {
        when(reset.isRedeemable("expired")).thenReturn(false);

        mockMvc.perform(get("/reset").param("token", "expired"))
                .andExpect(status().isNotFound())
                .andExpect(view().name("reset"))
                .andExpect(content().string(containsString("enlace no es válido")))
                .andExpect(content().string(not(containsString("name=\"password\""))))
                .andExpect(content().string(not(containsString("expired"))));
    }

    @Test
    void aMissingTokenIsTheSameAsAnInvalidOne() throws Exception {
        mockMvc.perform(get("/reset"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(containsString("enlace no es válido")));
    }

    @Test
    void theInvalidLinkPageSendsTheVisitorToForgotPasswordAndNamesTheAdminOnlyAsAFallback() throws Exception {
        String es = mockMvc.perform(get("/reset"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(containsString("href=\"/forgot-password\"")))
                .andReturn().getResponse().getContentAsString();
        assertThat(es).contains("Pedir un enlace nuevo")
                .contains("Pedí uno nuevo con «¿Olvidaste tu contraseña?»")
                .contains("si no podés, escribile al administrador")
                .doesNotContain("nuevo al administrador");

        String it = mockMvc.perform(get("/reset").header("Accept-Language", "it"))
                .andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();
        assertThat(it).contains("href=\"/forgot-password\"").contains("Richiedi un nuovo link")
                .contains("Chiedine uno nuovo con «Hai dimenticato la password?»")
                .contains("se non ci riesci, scrivi all&#39;amministratore")
                .doesNotContain("nuovo all&#39;amministratore");
    }

    @Test
    void aSuccessfulResetRedirectsToLoginWithoutSigningIn() throws Exception {
        mockMvc.perform(post("/reset").param("token", TOKEN).param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?reset"));

        verify(reset).reset(TOKEN, PASSWORD);
    }

    @Test
    void aSuccessfulResetQueuesTheNoticeForTheAccountWhosePasswordChanged() throws Exception {
        when(reset.reset(TOKEN, PASSWORD)).thenReturn(42L);

        mockMvc.perform(post("/reset").param("token", TOKEN).param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD).header("Accept-Language", "it"))
                .andExpect(redirectedUrl("/login?reset"));

        verify(passwordChangedNotice).notifyChanged(eq(42L), argThat(locale -> "it".equals(locale.getLanguage())));
    }

    @Test
    void noNoticeGoesOutWhenTheResetIsRejectedOrTheConfirmationDiffers() throws Exception {
        doThrow(new PasswordRejectedException("token", "reset.token.invalid")).when(reset).reset(eq(TOKEN), anyString());

        mockMvc.perform(post("/reset").param("token", TOKEN).param("password", PASSWORD)
                .param("confirmPassword", PASSWORD)).andExpect(status().isNotFound());
        mockMvc.perform(post("/reset").param("token", TOKEN).param("password", PASSWORD)
                .param("confirmPassword", "something-else-entirely")).andExpect(status().isOk());

        verifyNoInteractions(passwordChangedNotice);
    }

    @Test
    void theRedirectNeverCarriesTheTokenOrThePassword() throws Exception {
        mockMvc.perform(post("/reset").param("token", TOKEN).param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(redirectedUrl("/login?reset"))
                .andExpect(model().attributeDoesNotExist("token", "password"));
    }

    @Test
    void aPolicyViolationIsAFieldErrorOnThePasswordAndTheFormKeepsTheToken() throws Exception {
        doThrow(new PasswordRejectedException("newPassword", "register.password.tooShort"))
                .when(reset).reset(eq(TOKEN), anyString());

        mockMvc.perform(post("/reset").param("token", TOKEN).param("password", "short-pw-1")
                        .param("confirmPassword", "short-pw-1"))
                .andExpect(status().isOk())
                .andExpect(view().name("reset"))
                .andExpect(model().attributeHasFieldErrorCode("form", "password", "register.password.tooShort"))
                .andExpect(content().string(containsString(TOKEN)))
                .andExpect(content().string(not(containsString("short-pw-1"))));
    }

    @Test
    void aMismatchedConfirmationIsRejectedWithoutCallingTheService() throws Exception {
        mockMvc.perform(post("/reset").param("token", TOKEN).param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD + "x"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("form", "confirmPassword", "register.password.mismatch"))
                .andExpect(content().string(not(containsString(PASSWORD))));

        verifyNoInteractions(reset);
    }

    @Test
    void anInvalidTokenOnPostShowsTheInvalidLinkPageWithoutEchoingIt() throws Exception {
        doThrow(new PasswordRejectedException("token", "reset.token.invalid"))
                .when(reset).reset(anyString(), anyString());

        mockMvc.perform(post("/reset").param("token", "used-token").param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(status().isNotFound())
                .andExpect(view().name("reset"))
                .andExpect(content().string(containsString("enlace no es válido")))
                .andExpect(content().string(not(containsString("used-token"))))
                .andExpect(content().string(not(containsString(PASSWORD))));
    }

    @Test
    void theFormObjectNeverPrintsThePasswordOrTheToken() {
        ResetForm form = new ResetForm();
        form.setToken(TOKEN);
        form.setPassword(PASSWORD);
        form.setConfirmPassword(PASSWORD);

        assertThat(form.toString()).doesNotContain(PASSWORD).doesNotContain(TOKEN);
    }

    @Test
    void aValidLinkIsCheckedAgainstTheBlockButNeverCounted() throws Exception {
        mockMvc.perform(get("/reset").param("token", TOKEN).with(from(ADDRESS)))
                .andExpect(status().isOk());

        verify(limiter).isBlocked("reset:" + ADDRESS, PasswordResetController.ATTEMPT_LIMIT,
                PasswordResetController.WINDOW);
        verify(limiter, never()).tryAcquire(anyString(), anyInt(), any());
        verify(limiter, never()).record(anyString(), any());
        assertThat(PasswordResetController.WINDOW).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void aSuccessfulResetIsNotCounted() throws Exception {
        postWith(TOKEN, PASSWORD, PASSWORD);

        verify(limiter, never()).tryAcquire(anyString(), anyInt(), any());
    }

    @Test
    void anInvalidLinkCountsAsOneFailedAttemptPerAddress() throws Exception {
        mockMvc.perform(get("/reset").param("token", "expired").with(from(ADDRESS)))
                .andExpect(status().isNotFound());

        verify(limiter).tryAcquire("reset:" + ADDRESS, PasswordResetController.ATTEMPT_LIMIT,
                PasswordResetController.WINDOW);
    }

    @Test
    void aRejectedPasswordCountsAsAFailedAttempt() throws Exception {
        doThrow(new PasswordRejectedException("newPassword", "register.password.common"))
                .when(reset).reset(anyString(), anyString());

        postWith(TOKEN, PASSWORD, PASSWORD);

        verify(limiter).tryAcquire("reset:" + ADDRESS, PasswordResetController.ATTEMPT_LIMIT,
                PasswordResetController.WINDOW);
    }

    @Test
    void aBadTokenOnPostCountsAsAFailedAttempt() throws Exception {
        doThrow(new PasswordRejectedException("token", "reset.token.invalid"))
                .when(reset).reset(anyString(), anyString());

        postWith("used", PASSWORD, PASSWORD);

        verify(limiter).tryAcquire(eq("reset:" + ADDRESS), anyInt(), any());
    }

    @Test
    void aTypoInThePasswordConfirmationIsNotCounted() throws Exception {
        postWith(TOKEN, PASSWORD, PASSWORD + "x");

        verify(limiter, never()).tryAcquire(anyString(), anyInt(), any());
    }

    @Test
    void theFailureThatReachesTheLimitIsAnswered429() throws Exception {
        when(limiter.tryAcquire(anyString(), anyInt(), any())).thenReturn(false);

        mockMvc.perform(get("/reset").param("token", "expired"))
                .andExpect(status().isTooManyRequests())
                .andExpect(view().name("reset"));
    }

    @Test
    void aBlockedAddressGets429OnBothVerbsAndNothingIsRedeemedOrChecked() throws Exception {
        when(limiter.isBlocked(anyString(), eq(PasswordResetController.ATTEMPT_LIMIT), any())).thenReturn(true);

        mockMvc.perform(get("/reset").param("token", TOKEN))
                .andExpect(status().isTooManyRequests())
                .andExpect(view().name("reset"))
                .andExpect(content().string(containsString("Demasiados intentos")))
                .andExpect(content().string(not(containsString(TOKEN))));
        mockMvc.perform(post("/reset").param("token", TOKEN).param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(status().isTooManyRequests());

        verifyNoInteractions(reset);
        verify(limiter, never()).tryAcquire(anyString(), anyInt(), any());
    }

    @Test
    void theTokenNeverReachesTheLogs(CapturedOutput output) throws Exception {
        mockMvc.perform(get("/reset").param("token", TOKEN));
        mockMvc.perform(post("/reset").param("token", TOKEN).param("password", PASSWORD)
                .param("confirmPassword", PASSWORD));

        assertThat(output.getAll()).doesNotContain(TOKEN).doesNotContain(PASSWORD);
    }
}
