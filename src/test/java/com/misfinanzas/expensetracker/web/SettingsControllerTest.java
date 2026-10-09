package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.domain.AiProvider;
import com.misfinanzas.expensetracker.service.AiSettingsRejectedException;
import com.misfinanzas.expensetracker.service.AiSettingsService;
import com.misfinanzas.expensetracker.service.AiSettingsService.AiSettingsView;
import com.misfinanzas.expensetracker.support.TestUsers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(SettingsController.class)
@ImportAutoConfiguration(MessageSourceAutoConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class SettingsControllerTest {

    private static final String KEY = "sk-or-v1-abcdef0123456789";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private AiSettingsService aiSettings;

    @Test
    void settingsWithoutAKeyOffersBothProvidersAndNoHint() throws Exception {
        when(aiSettings.find(1L)).thenReturn(Optional.empty());

        mockMvc.perform(get("/settings").with(user(TestUsers.principal(1))))
                .andExpect(status().isOk())
                .andExpect(view().name("settings"))
                .andExpect(content().string(containsString("OpenRouter")))
                .andExpect(content().string(containsString("Gemini")))
                .andExpect(content().string(containsString("name=\"apiKey\"")))
                .andExpect(content().string(containsString("Todavía no has guardado ninguna clave")));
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
}
