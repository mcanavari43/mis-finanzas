package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.InsightsService.BudgetState;
import com.misfinanzas.expensetracker.service.InsightsService.Message;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import java.time.YearMonth;
import java.util.Locale;

/**
 * Turns tone-independent insights into wording for a {@link Tone}:
 * {@code insight.<type>.<tone>.<variant>}. The variant is a stable hash of
 * (month, subject, type), so a page never flickers between reloads but the
 * phrasing varies across months and categories. Deterministic templates
 * only; numbers come from the arguments and are formatted by MessageFormat
 * with the request locale.
 */
@Component
public class ToneCopy {

    /** Variants per type, tone and language in the message bundles. */
    public static final int VARIANTS = 3;

    private final MessageSource messageSource;

    public ToneCopy(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    public String text(Message message, Tone tone, YearMonth month, Locale locale) {
        return messageSource.getMessage(key(message.type(), tone, month, message.subject()), message.args(), locale);
    }

    /** Label for a budget's state; OK keeps its neutral wording in every tone. */
    public String budgetLabel(BudgetState state, String category, Tone tone, YearMonth month, Locale locale) {
        if (state == BudgetState.OK) {
            return messageSource.getMessage("budgets.state.ok", null, locale);
        }
        String type = state == BudgetState.OVER ? Message.BUDGET_OVER : Message.BUDGET_WARNING;
        return messageSource.getMessage(key(type, tone, month, category), new Object[] {category}, locale);
    }

    public static String key(String type, Tone tone, YearMonth month, String subject) {
        return "insight." + type + "." + tone.key() + "." + variant(month, subject, type);
    }

    /** 1..{@link #VARIANTS}, stable across JVMs (String.hashCode is specified). */
    public static int variant(YearMonth month, String subject, String type) {
        String seed = month + "|" + (subject == null ? "" : subject) + "|" + type;
        return Math.floorMod(seed.hashCode(), VARIANTS) + 1;
    }
}
