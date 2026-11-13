package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.security.AppUserPrincipal;
import com.misfinanzas.expensetracker.security.CurrentUserId;
import com.misfinanzas.expensetracker.service.AdminResetNoticeService;
import com.misfinanzas.expensetracker.service.AiSettingsRejectedException;
import com.misfinanzas.expensetracker.service.AiSettingsService;
import com.misfinanzas.expensetracker.service.AiSettingsService.AiSettingsView;
import com.misfinanzas.expensetracker.service.DefaultCurrency;
import com.misfinanzas.expensetracker.service.DefaultCurrencyRejectedException;
import com.misfinanzas.expensetracker.service.DefaultCurrencyService;
import com.misfinanzas.expensetracker.service.IngestTokenRejectedException;
import com.misfinanzas.expensetracker.service.IngestTokenService;
import com.misfinanzas.expensetracker.service.PasswordChangeService;
import com.misfinanzas.expensetracker.service.PasswordChangedNoticeService;
import com.misfinanzas.expensetracker.service.PasswordRejectedException;
import com.misfinanzas.expensetracker.service.PublicBaseUrl;
import com.misfinanzas.expensetracker.domain.AiProvider;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Locale;
import java.util.Optional;

/**
 * The signed-in user's settings: the receipt-reading provider and API key, the
 * default currency, the ingest tokens and the password. The key field is write-only: a blank value
 * keeps the stored key, the stored key is shown only as a masked hint, and
 * nothing here logs or echoes the submitted value. A new ingest token's secret travels once, as a flash
 * attribute of the redirect that follows its creation, and is gone after that page is rendered.
 */
@Controller
@RequestMapping("/settings")
public class SettingsController {

    private static final String MASK = "••••";

    private static final String REMEMBER_ME_COOKIE = "remember-me";

    private final AiSettingsService aiSettings;
    private final PasswordChangeService passwordChange;
    private final AdminResetNoticeService resetNotice;
    private final PasswordChangedNoticeService passwordChangedNotice;
    private final DefaultCurrencyService currencyPreference;
    private final ViewerCurrencyResolver viewerCurrency;
    private final IngestTokenService ingestTokens;
    private final ViewerZoneResolver viewerZone;
    private final PublicBaseUrl publicBaseUrl;

    public SettingsController(AiSettingsService aiSettings, PasswordChangeService passwordChange,
                              AdminResetNoticeService resetNotice, PasswordChangedNoticeService passwordChangedNotice,
                              DefaultCurrencyService currencyPreference, ViewerCurrencyResolver viewerCurrency,
                              IngestTokenService ingestTokens, PublicBaseUrl publicBaseUrl,
                              @Value("${app.default-zone:Europe/Rome}") String defaultZone) {
        this.aiSettings = aiSettings;
        this.passwordChange = passwordChange;
        this.resetNotice = resetNotice;
        this.passwordChangedNotice = passwordChangedNotice;
        this.currencyPreference = currencyPreference;
        this.viewerCurrency = viewerCurrency;
        this.ingestTokens = ingestTokens;
        this.publicBaseUrl = publicBaseUrl;
        this.viewerZone = ViewerZoneResolver.withDefault(defaultZone);
    }

    /** The signed-in account's email, for the username field next to the new-password inputs. */
    @ModelAttribute("accountEmail")
    String accountEmail(@AuthenticationPrincipal AppUserPrincipal principal) {
        return principal == null ? null : principal.getUsername();
    }

    @GetMapping
    public String show(@CurrentUserId long userId, HttpServletRequest request, Model model) {
        Optional<AiSettingsView> current = aiSettings.find(userId);
        if (!model.containsAttribute("form")) {
            AiSettingsForm form = new AiSettingsForm();
            form.setProvider(current.map(AiSettingsView::provider).orElse(AiProvider.OPENROUTER));
            model.addAttribute("form", form);
        }
        if (!model.containsAttribute("passwordForm")) {
            model.addAttribute("passwordForm", new PasswordChangeForm());
        }
        if (!model.containsAttribute("currencyForm")) {
            DefaultCurrencyForm currencyForm = new DefaultCurrencyForm();
            currencyForm.setCurrency(currencyPreference.preference(userId).orElse(""));
            model.addAttribute("currencyForm", currencyForm);
        }
        if (!model.containsAttribute("ingestForm")) {
            model.addAttribute("ingestForm", new IngestTokenForm());
        }
        model.addAttribute("ingestTokens", ingestTokens.all(userId));
        model.addAttribute("currencyChoices", DefaultCurrency.CHOICES);
        // What "automatic" means right now, in this browser, so the user can tell whether they need to choose.
        model.addAttribute("automaticCurrency", viewerCurrency.automatic(request));
        resetNotice.noticeFor(userId).ifPresent(day -> model.addAttribute("adminResetNotice", day));
        model.addAttribute("providers", AiProvider.values());
        model.addAttribute("maskedKey", current.map(view -> MASK + view.keyHint()).orElse(null));
        return "settings";
    }

    /**
     * How to set up the phone automation. The endpoint is built from the configured public address, never from
     * the request's Host header; the page carries no token, so there is no URL with a secret to copy.
     */
    @GetMapping("/ingest-guide")
    public String ingestGuide(Model model) {
        model.addAttribute("endpointUrl", publicBaseUrl.absolute("/api/ingest/expenses"));
        return "ingest-guide";
    }

    @PostMapping("/ai")
    public String saveAi(@CurrentUserId long userId, @Valid @ModelAttribute("form") AiSettingsForm form,
                         BindingResult bindingResult, HttpServletRequest request, Model model,
                         RedirectAttributes redirect) {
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
        return show(userId, request, model);
    }

    @PostMapping("/ai/delete")
    public String deleteAi(@CurrentUserId long userId, RedirectAttributes redirect) {
        aiSettings.remove(userId);
        redirect.addFlashAttribute("notice", "settings.ai.removedNotice");
        return "redirect:/settings";
    }

    /**
     * Stores the default currency new movements start with, or clears it back to "automatic" (the empty option).
     * A code outside the offered list (only a hand-made request can send one) is a field error, never a 500.
     */
    @PostMapping("/currency")
    public String saveCurrency(@CurrentUserId long userId, @ModelAttribute("currencyForm") DefaultCurrencyForm form,
                               BindingResult bindingResult, HttpServletRequest request, Model model,
                               RedirectAttributes redirect) {
        try {
            currencyPreference.save(userId, form.getCurrency());
        } catch (DefaultCurrencyRejectedException e) {
            // The rejected value is not echoed back: the select falls back to the stored choice.
            form.setCurrency(currencyPreference.preference(userId).orElse(""));
            bindingResult.rejectValue("currency", e.getMessageKey());
            return show(userId, request, model);
        }
        redirect.addFlashAttribute("notice", "settings.currency.savedNotice");
        return "redirect:/settings";
    }

    /**
     * Creates an ingest token. The language and time zone of this browser are snapshotted on it (the device that
     * later calls the endpoint has neither). The raw secret goes to the redirected page as a flash attribute, so it
     * is shown once and never rides in a URL; a refused label or the five-token limit is a field error.
     */
    @PostMapping("/ingest-tokens")
    public String createIngestToken(@CurrentUserId long userId, @ModelAttribute("ingestForm") IngestTokenForm form,
                                    BindingResult bindingResult, HttpServletRequest request, Locale locale,
                                    Model model, RedirectAttributes redirect) {
        try {
            IngestTokenService.Created created = ingestTokens.create(userId, form.getLabel(), locale,
                    viewerZone.resolve(request));
            redirect.addFlashAttribute("ingestTokenRaw", created.rawToken());
            redirect.addFlashAttribute("notice", "settings.ingest.createdNotice");
            return "redirect:/settings#ingest-tokens";
        } catch (IngestTokenRejectedException e) {
            bindingResult.rejectValue("label", e.getMessageKey());
            return show(userId, request, model);
        }
    }

    /** Revokes one of the signed-in user's tokens; an id that is not theirs is a 404, like an unknown one. */
    @PostMapping("/ingest-tokens/{id}/revoke")
    public String revokeIngestToken(@CurrentUserId long userId, @PathVariable long id, RedirectAttributes redirect) {
        ingestTokens.revoke(userId, id);
        redirect.addFlashAttribute("notice", "settings.ingest.revokedNotice");
        return "redirect:/settings#ingest-tokens";
    }

    /** The password form lives on the settings page; this keeps the bookmarkable URL working. */
    @GetMapping("/password")
    public String passwordPage() {
        return "redirect:/settings#password";
    }

    /**
     * Changes the signed-in user's password. The current session stays signed in; every other session,
     * every remember-me token and every pending reset link of the account is revoked, and the account is told by
     * email (when a mail server is configured). No password is ever echoed back or logged.
     */
    @PostMapping("/password")
    public String changePassword(@CurrentUserId long userId,
                                 @ModelAttribute("passwordForm") PasswordChangeForm form, BindingResult bindingResult,
                                 HttpServletRequest request, HttpServletResponse response, Locale locale,
                                 Model model, RedirectAttributes redirect) {
        String current = form.getCurrentPassword();
        String next = form.getNewPassword();
        boolean mismatch = next == null || !next.equals(form.getConfirmPassword());
        // Whatever happens next, no password may travel back to the page or into a binding error.
        form.setCurrentPassword(null);
        form.setNewPassword(null);
        form.setConfirmPassword(null);
        if (mismatch) {
            bindingResult.rejectValue("confirmPassword", "register.password.mismatch");
            return show(userId, request, model);
        }
        HttpSession session = request.getSession(false);
        try {
            passwordChange.change(userId, current, next, session == null ? null : session.getId());
        } catch (PasswordRejectedException e) {
            if ("throttle".equals(e.getField())) {
                response.setStatus(429);
                bindingResult.reject(e.getMessageKey());
            } else {
                bindingResult.rejectValue(e.getField(), e.getMessageKey());
            }
            return show(userId, request, model);
        }
        passwordChangedNotice.notifyChanged(userId, locale);
        clearRememberMeCookie(request, response);
        redirect.addFlashAttribute("notice", "settings.password.savedNotice");
        return "redirect:/settings";
    }

    /** All remember-me tokens were just deleted, so the browser's cookie is dead weight. */
    private static void clearRememberMeCookie(HttpServletRequest request, HttpServletResponse response) {
        Cookie cookie = new Cookie(REMEMBER_ME_COOKIE, null);
        cookie.setMaxAge(0);
        cookie.setPath(request.getContextPath().isEmpty() ? "/" : request.getContextPath());
        cookie.setHttpOnly(true);
        response.addCookie(cookie);
    }
}
