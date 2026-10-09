package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.service.AiSettingsRejectedException;
import com.misfinanzas.expensetracker.service.AiSettingsService;
import com.misfinanzas.expensetracker.service.AiSettingsService.AiSettingsView;
import com.misfinanzas.expensetracker.domain.AiProvider;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Optional;

/**
 * The signed-in user's settings. Today that is the receipt-reading provider and
 * API key. The key field is write-only: a blank value keeps the stored key, the
 * stored key is shown only as a masked hint, and nothing here logs or echoes the
 * submitted value. Absent in the demo profile (the routes answer 404).
 */
@Controller
@Profile("!demo")
@RequestMapping("/settings")
public class SettingsController {

    private static final String MASK = "••••";

    private final AiSettingsService aiSettings;

    public SettingsController(AiSettingsService aiSettings) {
        this.aiSettings = aiSettings;
    }

    @GetMapping
    public String show(@CurrentUserId long userId, Model model) {
        Optional<AiSettingsView> current = aiSettings.find(userId);
        if (!model.containsAttribute("form")) {
            AiSettingsForm form = new AiSettingsForm();
            form.setProvider(current.map(AiSettingsView::provider).orElse(AiProvider.OPENROUTER));
            model.addAttribute("form", form);
        }
        model.addAttribute("providers", AiProvider.values());
        model.addAttribute("maskedKey", current.map(view -> MASK + view.keyHint()).orElse(null));
        return "settings";
    }

    @PostMapping("/ai")
    public String saveAi(@CurrentUserId long userId, @Valid @ModelAttribute("form") AiSettingsForm form,
                         BindingResult bindingResult, Model model, RedirectAttributes redirect) {
        String key = form.getApiKey();
        // Whatever happens next, the key must not travel back to the page or into a binding error.
        form.setApiKey(null);
        if (!bindingResult.hasErrors()) {
            try {
                aiSettings.save(userId, form.getProvider(), key);
                redirect.addFlashAttribute("notice", "settings.ai.savedNotice");
                return "redirect:/settings";
            } catch (AiSettingsRejectedException e) {
                bindingResult.rejectValue("apiKey", e.getMessageKey());
            }
        }
        return show(userId, model);
    }

    @PostMapping("/ai/delete")
    public String deleteAi(@CurrentUserId long userId, RedirectAttributes redirect) {
        aiSettings.remove(userId);
        redirect.addFlashAttribute("notice", "settings.ai.removedNotice");
        return "redirect:/settings";
    }
}
