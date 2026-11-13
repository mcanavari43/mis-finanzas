package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.DefaultCurrencyService;
import com.misfinanzas.expensetracker.domain.AiProvider;
import com.misfinanzas.expensetracker.service.AiSettingsRejectedException;
import com.misfinanzas.expensetracker.service.AiSettingsService;
import com.misfinanzas.expensetracker.service.AiSettingsService.AiSettingsView;
import com.misfinanzas.expensetracker.service.IngestTokenRejectedException;
import com.misfinanzas.expensetracker.service.IngestTokenService;
import com.misfinanzas.expensetracker.domain.IngestToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import com.misfinanzas.expensetracker.service.PasswordChangeService;
import com.misfinanzas.expensetracker.service.PasswordChangedNoticeService;
import com.misfinanzas.expensetracker.service.PasswordRejectedException;
import org.springframework.mock.web.MockHttpSession;
import com.misfinanzas.expensetracker.support.PinnedClockConfig;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(SettingsController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@org.springframework.context.annotation.Import({PinnedClockConfig.class, ViewerCurrencyResolver.class})
@ExtendWith(OutputCaptureExtension.class)
class SettingsControllerTest {

    private static final String KEY = "sk-or-v1-abcdef0123456789";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DefaultCurrencyService currencyPreference;

    @MockitoBean
    private AiSettingsService aiSettings;

    @MockitoBean
    private PasswordChangeService passwordChange;

    @MockitoBean
    private PasswordChangedNoticeService passwordChangedNotice;

    @MockitoBean
    private com.misfinanzas.expensetracker.service.AdminResetNoticeService resetNotice;

    @MockitoBean
    private IngestTokenService ingestTokens;

    @MockitoBean
    private com.misfinanzas.expensetracker.service.PublicBaseUrl publicBaseUrl;

    @Test
    void currencySectionOffersAutomaticFirst_showingWhatItResolvesToInThisBrowser() throws Exception {
        when(aiSettings.find(1L)).thenReturn(Optional.empty());

        String html = mockMvc.perform(get("/settings").with(user(TestUsers.principal(1)))
                        .cookie(new jakarta.servlet.http.Cookie("tz", "America/Argentina/Buenos_Aires")))
                .andExpect(status().isOk())
                .andExpect(model().attribute("automaticCurrency", "ARS"))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("action=\"/settings/currency\"", "Moneda predeterminada",
                "Automática (según tu zona horaria): ARS");
        assertThat(html.indexOf("value=\"\"", html.indexOf("id=\"defaultCurrency\"")))
                .isLessThan(html.indexOf("value=\"ARS\"", html.indexOf("id=\"defaultCurrency\"")));
        for (String code : com.misfinanzas.expensetracker.service.DefaultCurrency.CHOICES) {
            assertThat(html).contains("<option value=\"" + code + "\">" + code + "</option>");
        }
    }

    @Test
    void currencySectionPreselectsTheStoredChoice() throws Exception {
        when(aiSettings.find(1L)).thenReturn(Optional.empty());
        when(currencyPreference.preference(1L)).thenReturn(Optional.of("USD"));

        mockMvc.perform(get("/settings").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<option value=\"USD\" selected=\"selected\">USD</option>")));
    }

    @Test
    void savingADefaultCurrencyStoresItForTheSignedInUserAndRedirectsWithANotice() throws Exception {
        mockMvc.perform(post("/settings/currency").with(csrf()).with(user(TestUsers.principal(7)))
                        .param("currency", "ARS"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash()
                        .attribute("notice", "settings.currency.savedNotice"));

        verify(currencyPreference).save(7L, "ARS");
    }

    @Test
    void choosingAutomaticClearsTheStoredCurrency() throws Exception {
        mockMvc.perform(post("/settings/currency").with(csrf()).with(user(TestUsers.principal(7)))
                        .param("currency", ""))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings"));

        verify(currencyPreference).save(7L, "");
    }

    @Test
    void aCurrencyOutsideTheListIsAFieldErrorNotAServerError() throws Exception {
        when(aiSettings.find(1L)).thenReturn(Optional.empty());
        doThrow(new com.misfinanzas.expensetracker.service.DefaultCurrencyRejectedException(
                "settings.currency.invalid")).when(currencyPreference).save(1L, "XYZ");

        mockMvc.perform(post("/settings/currency").with(csrf()).with(user(TestUsers.principal(1)))
                        .param("currency", "XYZ"))
                .andExpect(status().isOk())
                .andExpect(view().name("settings"))
                .andExpect(model().attributeHasFieldErrorCode("currencyForm", "currency", "settings.currency.invalid"))
                .andExpect(content().string(containsString("La moneda elegida no está en la lista.")))
                .andExpect(content().string(not(containsString("value=\"XYZ\""))));
    }

    @Test
    void savingADefaultCurrencyWithoutACsrfTokenIsForbidden() throws Exception {
        mockMvc.perform(post("/settings/currency").with(user(TestUsers.principal(1))).param("currency", "ARS"))
                .andExpect(status().isForbidden());

        verify(currencyPreference, never()).save(anyLong(), any());
    }

    @Test
    void settingsWithoutAKeyOffersBothProvidersAndNoHint() throws Exception {
        when(aiSettings.find(1L)).thenReturn(Optional.empty());

        mockMvc.perform(get("/settings").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("settings"))
                .andExpect(content().string(containsString("OpenRouter")))
                .andExpect(content().string(containsString("Gemini")))
                .andExpect(content().string(containsString("name=\"apiKey\"")))
                .andExpect(content().string(containsString("Todavía no guardaste ninguna clave")));
    }

    @Test
    void settingsHoldOnlyTheAccount_theCategoriesAndBudgetsLiveInCustomize() throws Exception {
        when(aiSettings.find(1L)).thenReturn(Optional.empty());

        String html = mockMvc.perform(get("/settings").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        org.assertj.core.api.Assertions.assertThat(html)
                .doesNotContain("href=\"/categories\"", "href=\"/budgets\"")
                .contains("action=\"/settings/ai\"", "action=\"/settings/password\"",
                        "action=\"/settings/currency\"");
    }

    @Test
    void thePasswordFormLetsPasswordManagersSaveWhileTheAiKeyFormStaysOptedOut() throws Exception {
        when(aiSettings.find(1L)).thenReturn(Optional.empty());

        String html = mockMvc.perform(get("/settings").with(user(TestUsers.principal(1)))).andReturn()
                .getResponse().getContentAsString();

        int passwordForm = html.indexOf("action=\"/settings/password\"");
        String aiForm = html.substring(html.indexOf("action=\"/settings/ai\""), passwordForm);
        String passwordPart = html.substring(passwordForm);
        assertThat(aiForm).contains("autocomplete=\"off\"");
        assertThat(passwordPart).doesNotContain("autocomplete=\"off\"");
        assertThat(passwordPart).contains("autocomplete=\"username\"").contains("value=\"user1@example.com\"");
        assertThat(passwordPart).contains("passwordrules=\"minlength: 12; maxlength: 64;\"");
    }

    @Test
    void settingsWithAKeyShowsOnlyTheMaskedHintAndTheProvider() throws Exception {
        when(aiSettings.find(1L)).thenReturn(Optional.of(new AiSettingsView(AiProvider.GEMINI, "6789")));

        mockMvc.perform(get("/settings").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("••••6789")))
                .andExpect(content().string(containsString("<option value=\"GEMINI\" selected=\"selected\"")));
    }

    @Test
    void theKeyFieldIsWriteOnlyAndNeverPrefilled() throws Exception {
        when(aiSettings.find(1L)).thenReturn(Optional.of(new AiSettingsView(AiProvider.GEMINI, "6789")));

        String html = mockMvc.perform(get("/settings").with(user(TestUsers.principal(1))))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).containsPattern("<input[^>]*type=\"password\"[^>]*name=\"apiKey\"|"
                + "<input[^>]*name=\"apiKey\"[^>]*type=\"password\"");
        assertThat(html).doesNotContainPattern("name=\"apiKey\"[^>]*value=");
        assertThat(html).doesNotContainPattern("value=\"[^\"]*\"[^>]*name=\"apiKey\"");
    }

    @Test
    void savingPassesTheCallersIdTheProviderAndTheKeyThenRedirects() throws Exception {
        mockMvc.perform(post("/settings/ai").with(csrf()).with(user(TestUsers.principal(7)))
                        .param("provider", "OPENROUTER").param("apiKey", KEY))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings"));

        verify(aiSettings).save(7L, AiProvider.OPENROUTER, KEY);
    }

    @Test
    void aBlankKeyIsPassedThroughSoTheStoredOneIsKept() throws Exception {
        mockMvc.perform(post("/settings/ai").with(csrf()).with(user(TestUsers.principal(7)))
                        .param("provider", "GEMINI").param("apiKey", ""))
                .andExpect(status().is3xxRedirection());

        verify(aiSettings).save(7L, AiProvider.GEMINI, "");
    }

    @Test
    void aRejectedKeyRerendersTheFormWithALocalizedErrorAndNeverEchoesTheKey(CapturedOutput output)
            throws Exception {
        when(aiSettings.find(7L)).thenReturn(Optional.empty());
        doThrow(new AiSettingsRejectedException("settings.ai.keyInvalid")).when(aiSettings)
                .save(eq(7L), any(), any());

        mockMvc.perform(post("/settings/ai").with(csrf()).with(user(TestUsers.principal(7)))
                        .param("provider", "GEMINI").param("apiKey", "bad key " + KEY))
                .andExpect(status().isOk())
                .andExpect(view().name("settings"))
                .andExpect(model().attributeHasFieldErrorCode("form", "apiKey", "settings.ai.keyInvalid"))
                .andExpect(content().string(containsString("La clave no es válida")))
                .andExpect(content().string(not(containsString(KEY))))
                .andExpect(content().string(not(containsString("bad key"))));

        assertThat(output.getAll()).doesNotContain(KEY).doesNotContain("bad key");
    }

    @Test
    void aMissingProviderIsAFormErrorAndSavesNothing() throws Exception {
        when(aiSettings.find(7L)).thenReturn(Optional.empty());

        mockMvc.perform(post("/settings/ai").with(csrf()).with(user(TestUsers.principal(7)))
                        .param("apiKey", KEY))
                .andExpect(status().isOk())
                .andExpect(view().name("settings"))
                .andExpect(model().attributeHasFieldErrors("form", "provider"))
                .andExpect(content().string(not(containsString(KEY))));

        verify(aiSettings, never()).save(anyLong(), any(), any());
    }

    @Test
    void anUnknownProviderIsAFormErrorAndSavesNothing() throws Exception {
        when(aiSettings.find(7L)).thenReturn(Optional.empty());

        mockMvc.perform(post("/settings/ai").with(csrf()).with(user(TestUsers.principal(7)))
                        .param("provider", "CLAUDE").param("apiKey", KEY))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrors("form", "provider"))
                .andExpect(content().string(not(containsString(KEY))));

        verify(aiSettings, never()).save(anyLong(), any(), any());
    }

    @Test
    void deletingRemovesTheCallersKeyAndRedirects() throws Exception {
        mockMvc.perform(post("/settings/ai/delete").with(csrf()).with(user(TestUsers.principal(7))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings"));

        verify(aiSettings).remove(7L);
    }

    @Test
    void writesWithoutACsrfTokenAreForbidden() throws Exception {
        mockMvc.perform(post("/settings/ai").with(user(TestUsers.principal(7)))
                        .param("provider", "GEMINI").param("apiKey", KEY))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/settings/ai/delete").with(user(TestUsers.principal(7))))
                .andExpect(status().isForbidden());

        verify(aiSettings, never()).save(anyLong(), any(), any());
        verify(aiSettings, never()).remove(anyLong());
    }

    @Test
    void theFormObjectNeverPrintsTheKey() {
        AiSettingsForm form = new AiSettingsForm();
        form.setProvider(AiProvider.GEMINI);
        form.setApiKey(KEY);

        assertThat(form.toString()).doesNotContain(KEY);
    }

    private static final String CURRENT = "current-horse-battery";
    private static final String NEXT = "another-horse-battery";

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder passwordPost(
            String current, String next, String confirm) {
        return post("/settings/password").with(csrf()).with(user(TestUsers.principal(7)))
                .param("currentPassword", current).param("newPassword", next).param("confirmPassword", confirm);
    }

    @Test
    void thePageOffersAPasswordFormWhoseFieldsAreNeverPrefilled() throws Exception {
        when(aiSettings.find(1L)).thenReturn(Optional.empty());

        String html = mockMvc.perform(get("/settings").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("action=\"/settings/password\"")))
                .andReturn().getResponse().getContentAsString();

        for (String field : new String[]{"currentPassword", "newPassword", "confirmPassword"}) {
            assertThat(html).containsPattern("<input[^>]*type=\"password\"[^>]*name=\"" + field + "\"|"
                    + "<input[^>]*name=\"" + field + "\"[^>]*type=\"password\"");
            assertThat(html).doesNotContainPattern("name=\"" + field + "\"[^>]*value=");
        }
    }

    @Test
    void changingThePasswordPassesTheCallerAndTheCurrentSessionThenRedirectsWithANotice() throws Exception {
        MockHttpSession session = new MockHttpSession();

        mockMvc.perform(passwordPost(CURRENT, NEXT, NEXT).session(session))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash()
                        .attribute("notice", "settings.password.savedNotice"));

        verify(passwordChange).change(7L, CURRENT, NEXT, session.getId());
    }

    @Test
    void aSuccessfulChangeQueuesTheNoticeForTheCallerInTheRequestLanguage() throws Exception {
        mockMvc.perform(passwordPost(CURRENT, NEXT, NEXT).header("Accept-Language", "it"))
                .andExpect(redirectedUrl("/settings"));

        verify(passwordChangedNotice).notifyChanged(eq(7L), argThat(locale -> "it".equals(locale.getLanguage())));
    }

    @Test
    void noNoticeGoesOutWhenTheChangeIsRejectedOrTheConfirmationDiffers() throws Exception {
        doThrow(new PasswordRejectedException("currentPassword", "settings.password.current.invalid"))
                .when(passwordChange).change(anyLong(), any(), any(), any());

        mockMvc.perform(passwordPost("wrong-current-pass", NEXT, NEXT)).andExpect(status().isOk());
        mockMvc.perform(passwordPost(CURRENT, NEXT, "something-else-entirely")).andExpect(status().isOk());

        verifyNoInteractions(passwordChangedNotice);
    }

    @Test
    void theRememberMeCookieIsClearedOnSuccess() throws Exception {
        mockMvc.perform(passwordPost(CURRENT, NEXT, NEXT).session(new MockHttpSession()))
                .andExpect(cookie().maxAge("remember-me", 0));
    }

    @Test
    void aWrongCurrentPasswordIsAFieldErrorAndNothingIsEchoed(CapturedOutput output) throws Exception {
        when(aiSettings.find(7L)).thenReturn(Optional.empty());
        doThrow(new PasswordRejectedException("currentPassword", "settings.password.current.invalid"))
                .when(passwordChange).change(eq(7L), any(), any(), any());

        mockMvc.perform(passwordPost("wrong-current-pass", NEXT, NEXT))
                .andExpect(status().isOk())
                .andExpect(view().name("settings"))
                .andExpect(model().attributeHasFieldErrorCode("passwordForm", "currentPassword",
                        "settings.password.current.invalid"))
                .andExpect(content().string(containsString("contraseña actual no es correcta")))
                .andExpect(content().string(not(containsString("wrong-current-pass"))))
                .andExpect(content().string(not(containsString(NEXT))));

        assertThat(output.getAll()).doesNotContain("wrong-current-pass").doesNotContain(NEXT);
    }

    @Test
    void aPolicyViolationIsAFieldErrorOnTheNewPassword() throws Exception {
        when(aiSettings.find(7L)).thenReturn(Optional.empty());
        doThrow(new PasswordRejectedException("newPassword", "register.password.common"))
                .when(passwordChange).change(eq(7L), any(), any(), any());

        mockMvc.perform(passwordPost(CURRENT, "qwerty123456", "qwerty123456"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("passwordForm", "newPassword",
                        "register.password.common"))
                .andExpect(content().string(not(containsString("qwerty123456"))));
    }

    @Test
    void aMismatchedConfirmationIsRejectedWithoutCallingTheService() throws Exception {
        when(aiSettings.find(7L)).thenReturn(Optional.empty());

        mockMvc.perform(passwordPost(CURRENT, NEXT, NEXT + "x"))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("passwordForm", "confirmPassword",
                        "register.password.mismatch"))
                .andExpect(content().string(not(containsString(NEXT))));

        verify(passwordChange, never()).change(anyLong(), any(), any(), any());
    }

    @Test
    void theThrottleIsAnswered429WithAMessage() throws Exception {
        when(aiSettings.find(7L)).thenReturn(Optional.empty());
        doThrow(new PasswordRejectedException("throttle", "settings.password.throttled"))
                .when(passwordChange).change(eq(7L), any(), any(), any());

        mockMvc.perform(passwordPost(CURRENT, NEXT, NEXT))
                .andExpect(status().isTooManyRequests())
                .andExpect(view().name("settings"))
                .andExpect(content().string(containsString("Demasiados intentos")));
    }

    @Test
    void aPasswordWriteWithoutACsrfTokenIsForbidden() throws Exception {
        mockMvc.perform(post("/settings/password").with(user(TestUsers.principal(7)))
                        .param("currentPassword", CURRENT).param("newPassword", NEXT).param("confirmPassword", NEXT))
                .andExpect(status().isForbidden());

        verify(passwordChange, never()).change(anyLong(), any(), any(), any());
    }

    @Test
    void getOnThePasswordUrlLeadsToTheSettingsPage() throws Exception {
        mockMvc.perform(get("/settings/password").with(user(TestUsers.principal(7))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings#password"));
    }

    @Test
    void thePasswordFormObjectNeverPrintsAPassword() {
        PasswordChangeForm form = new PasswordChangeForm();
        form.setCurrentPassword(CURRENT);
        form.setNewPassword(NEXT);
        form.setConfirmPassword(NEXT);

        assertThat(form.toString()).doesNotContain(CURRENT).doesNotContain(NEXT);
    }

    @Test
    void settingsShowsTheAdminResetNoticeOnlyToTheUserItBelongsTo() throws Exception {
        when(aiSettings.find(anyLong())).thenReturn(Optional.empty());
        java.time.Instant resetAt = PinnedClockConfig.clockAt(PinnedClockConfig.TODAY).instant().minusSeconds(3 * 3600);
        when(resetNotice.noticeFor(1L)).thenReturn(Optional.of(resetAt));

        mockMvc.perform(get("/settings").with(user(TestUsers.principal(1))))
                .andExpect(model().attribute("adminResetNotice", resetAt))
                .andExpect(content().string(containsString("enlace emitido por el administrador")))
                .andExpect(content().string(containsString("(hace 3 h)")));
        mockMvc.perform(get("/settings").with(user(TestUsers.principal(2))))
                .andExpect(model().attributeDoesNotExist("adminResetNotice"))
                .andExpect(content().string(not(containsString("enlace emitido por el administrador"))));
    }

    private static final String RAW_TOKEN = "Zk3-aB9_Qw7xYt2LmN5pRs8VuC1dEf4GhJ6kOq0TiA";

    private static IngestToken token(long id, String label, boolean used, boolean revoked) {
        IngestToken row = new IngestToken(7L, "h".repeat(64), label, "es", "Europe/Rome",
                Instant.parse("2026-10-10T10:00:00Z"));
        ReflectionTestUtils.setField(row, "id", id);
        if (used) {
            ReflectionTestUtils.setField(row, "lastUsedAt", Instant.parse("2026-10-12T10:00:00Z"));
        }
        if (revoked) {
            row.revoke(Instant.parse("2026-10-13T10:00:00Z"));
        }
        return row;
    }

    @Test
    void thePageListsActiveAndRevokedTokensWithTheirLastUseOrNever() throws Exception {
        when(aiSettings.find(7L)).thenReturn(Optional.empty());
        when(ingestTokens.all(7L)).thenReturn(List.of(token(1, "Pixel", false, false), token(2, "Old phone", true, true)));

        String html = mockMvc.perform(get("/settings").with(user(TestUsers.principal(7))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("action=\"/settings/ingest-tokens\"")))
                .andExpect(content().string(containsString("action=\"/settings/ingest-tokens/1/revoke\"")))
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("Pixel", "Old phone", "Activo", "Revocado");
        assertThat(html).doesNotContain("action=\"/settings/ingest-tokens/2/revoke\"");
        assertThat(html.split("Nunca", -1)).hasSize(2);
    }

    @Test
    void aTokenLabelIsRenderedEscapedNeverAsRawMarkup() throws Exception {
        when(aiSettings.find(7L)).thenReturn(Optional.empty());
        when(ingestTokens.all(7L)).thenReturn(List.of(token(1, "<script>alert(1)</script>", false, false)));

        String html = mockMvc.perform(get("/settings").with(user(TestUsers.principal(7))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).doesNotContain("<script>alert(1)</script>");
        assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;");
    }

    @Test
    void withoutTokensThePageSaysSoAndShowsNoRawToken() throws Exception {
        when(aiSettings.find(7L)).thenReturn(Optional.empty());

        mockMvc.perform(get("/settings").with(user(TestUsers.principal(7))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Todavía no creaste ningún token")))
                .andExpect(content().string(not(containsString("id=\"ingestTokenRaw\""))));
    }

    @Test
    void creatingATokenSnapshotsTheLanguageAndTheTimeZoneOfTheBrowser() throws Exception {
        when(ingestTokens.create(anyLong(), any(), any(), any())).thenReturn(new IngestTokenService.Created(3, RAW_TOKEN));

        mockMvc.perform(post("/settings/ingest-tokens").with(csrf()).with(user(TestUsers.principal(7)))
                        .header("Accept-Language", "it")
                        .cookie(new jakarta.servlet.http.Cookie("tz", "America/Argentina/Buenos_Aires"))
                        .param("label", "My phone"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings#ingest-tokens"));

        verify(ingestTokens).create(eq(7L), eq("My phone"), argThat(locale -> "it".equals(locale.getLanguage())),
                eq(ZoneId.of("America/Argentina/Buenos_Aires")));
    }

    @Test
    void withoutATimeZoneCookieTheDefaultZoneIsSnapshotted() throws Exception {
        when(ingestTokens.create(anyLong(), any(), any(), any())).thenReturn(new IngestTokenService.Created(3, RAW_TOKEN));

        mockMvc.perform(post("/settings/ingest-tokens").with(csrf()).with(user(TestUsers.principal(7)))
                        .param("label", "My phone"))
                .andExpect(status().is3xxRedirection());

        verify(ingestTokens).create(eq(7L), eq("My phone"), any(), eq(ZoneId.of("Europe/Rome")));
    }

    @Test
    void theRawTokenIsShownOnceAfterTheRedirectAndNeverOnTheNextVisit() throws Exception {
        when(aiSettings.find(7L)).thenReturn(Optional.empty());
        when(ingestTokens.create(anyLong(), any(), any(), any())).thenReturn(new IngestTokenService.Created(3, RAW_TOKEN));
        MockHttpSession session = new MockHttpSession();

        MvcResult created = mockMvc.perform(post("/settings/ingest-tokens").with(csrf())
                        .with(user(TestUsers.principal(7))).session(session).param("label", "My phone"))
                .andExpect(status().is3xxRedirection())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash()
                        .attribute("ingestTokenRaw", RAW_TOKEN))
                .andReturn();
        assertThat(created.getResponse().getRedirectedUrl()).doesNotContain(RAW_TOKEN);

        mockMvc.perform(get("/settings").with(user(TestUsers.principal(7))).session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(RAW_TOKEN)))
                .andExpect(content().string(containsString("id=\"ingestTokenRaw\"")))
                .andExpect(content().string(containsString("data-copy-target=\"ingestTokenRaw\"")));
        mockMvc.perform(get("/settings").with(user(TestUsers.principal(7))).session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(RAW_TOKEN))));
    }

    @Test
    void theRawTokenIsNeverLogged(CapturedOutput output) throws Exception {
        when(ingestTokens.create(anyLong(), any(), any(), any())).thenReturn(new IngestTokenService.Created(3, RAW_TOKEN));

        mockMvc.perform(post("/settings/ingest-tokens").with(csrf()).with(user(TestUsers.principal(7)))
                .param("label", "My phone"));

        assertThat(output.getAll()).doesNotContain(RAW_TOKEN);
    }

    @Test
    void reachingTheLimitIsAFieldErrorAndNothingIsShown() throws Exception {
        when(aiSettings.find(7L)).thenReturn(Optional.empty());
        when(ingestTokens.create(anyLong(), any(), any(), any()))
                .thenThrow(new IngestTokenRejectedException("settings.ingest.limit"));

        mockMvc.perform(post("/settings/ingest-tokens").with(csrf()).with(user(TestUsers.principal(7)))
                        .param("label", "sixth"))
                .andExpect(status().isOk())
                .andExpect(view().name("settings"))
                .andExpect(model().attributeHasFieldErrorCode("ingestForm", "label", "settings.ingest.limit"))
                .andExpect(content().string(containsString("Ya tenés 5 tokens activos")))
                .andExpect(content().string(not(containsString("id=\"ingestTokenRaw\""))));
    }

    @Test
    void anInvalidLabelIsAFieldError() throws Exception {
        when(aiSettings.find(7L)).thenReturn(Optional.empty());
        when(ingestTokens.create(anyLong(), any(), any(), any()))
                .thenThrow(new IngestTokenRejectedException("settings.ingest.label.invalid"));

        mockMvc.perform(post("/settings/ingest-tokens").with(csrf()).with(user(TestUsers.principal(7)))
                        .param("label", " "))
                .andExpect(status().isOk())
                .andExpect(model().attributeHasFieldErrorCode("ingestForm", "label", "settings.ingest.label.invalid"))
                .andExpect(content().string(containsString("Escribí un nombre de 1 a 60 caracteres")));
    }

    @Test
    void revokingATokenPassesTheCallerAndTheIdThenRedirectsWithANotice() throws Exception {
        mockMvc.perform(post("/settings/ingest-tokens/5/revoke").with(csrf()).with(user(TestUsers.principal(7))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings#ingest-tokens"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash()
                        .attribute("notice", "settings.ingest.revokedNotice"));

        verify(ingestTokens).revoke(7L, 5L);
    }

    @Test
    void revokingAnUnknownOrForeignTokenIsA404() throws Exception {
        doThrow(new java.util.NoSuchElementException("Ingest token not found: 99")).when(ingestTokens).revoke(7L, 99L);

        mockMvc.perform(post("/settings/ingest-tokens/99/revoke").with(csrf()).with(user(TestUsers.principal(7))))
                .andExpect(status().isNotFound());
    }

    @Test
    void creatingOrRevokingATokenWithoutACsrfTokenIsForbidden() throws Exception {
        mockMvc.perform(post("/settings/ingest-tokens").with(user(TestUsers.principal(7))).param("label", "x"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/settings/ingest-tokens/5/revoke").with(user(TestUsers.principal(7))))
                .andExpect(status().isForbidden());

        verifyNoInteractions(ingestTokens);
    }

    @Test
    void theIngestGuideShowsTheEndpointOfThisInstanceAndHowToCallIt() throws Exception {
        when(publicBaseUrl.absolute("/api/ingest/expenses")).thenReturn("https://finanzas.example.org/api/ingest/expenses");

        mockMvc.perform(get("/settings/ingest-guide").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("ingest-guide"))
                .andExpect(content().string(containsString("https://finanzas.example.org/api/ingest/expenses")))
                .andExpect(content().string(containsString("Authorization")))
                .andExpect(content().string(containsString("Bearer")))
                .andExpect(content().string(containsString("Idempotency-Key")))
                .andExpect(content().string(containsString("\"merchant\"")))
                .andExpect(content().string(containsString("href=\"/settings#ingest-tokens\"")));
    }

    @Test
    void theIngestGuideNeverOffersACopyableUrlThatCarriesTheSecret() throws Exception {
        when(publicBaseUrl.absolute("/api/ingest/expenses")).thenReturn("https://finanzas.example.org/api/ingest/expenses");

        mockMvc.perform(get("/settings/ingest-guide").with(user(TestUsers.principal(1))))
                .andExpect(content().string(not(containsString("?token="))))
                .andExpect(content().string(not(containsString("&token="))));
    }

    @Test
    void theIngestGuideIsTranslated() throws Exception {
        when(publicBaseUrl.absolute("/api/ingest/expenses")).thenReturn("https://finanzas.example.org/api/ingest/expenses");

        mockMvc.perform(get("/settings/ingest-guide").with(user(TestUsers.principal(1)))
                        .header("Accept-Language", "it"))
                .andExpect(content().string(containsString("Comandi rapidi")));
    }

    @Test
    void theIngestTokenCardLinksToTheGuide() throws Exception {
        when(ingestTokens.all(1L)).thenReturn(List.of());

        mockMvc.perform(get("/settings").with(user(TestUsers.principal(1))))
                .andExpect(content().string(containsString("href=\"/settings/ingest-guide\"")));
    }
}
