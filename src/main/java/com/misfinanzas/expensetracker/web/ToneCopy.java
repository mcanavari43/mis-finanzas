package com.misfinanzas.expensetracker.web;

import com.misfinanzas.expensetracker.service.InsightsService.BudgetState;
import com.misfinanzas.expensetracker.service.InsightsService.Message;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import java.time.YearMonth;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Turns tone-independent insights into wording for a {@link Tone}:
 * {@code insight.<type>.<tone>.<variant>}.
 *
 * <p>Variants are assigned per page with a {@link Page}: for each insight
 * type, a base offset comes from a stable hash of (month, type, tone), and
 * the page's items of that type take base+0, base+1, ... in display order,
 * modulo the variant count. Items of the same type on one page therefore
 * never repeat until the pool is exhausted, and a reload shows the same
 * wording. Deterministic templates only; numbers come from the arguments and
 * are formatted by MessageFormat with the request locale.
 */
@Component
public class ToneCopy {

    /** Variants per type and language for the passive and normal tones. */
    public static final int CALM_VARIANTS = 5;
    /** Variants per type and language for the angry tone. */
    public static final int ANGRY_VARIANTS = 8;

    private final MessageSource messageSource;

    public ToneCopy(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    /** Starts the variant assignment for one rendered page. */
    public Page page(Tone tone, YearMonth month, Locale locale) {
        return new Page(tone, month, locale);
    }

    /** Wording for a single insight shown on its own (it gets the page's first variant). */
    public String text(Message message, Tone tone, YearMonth month, Locale locale) {
        return page(tone, month, locale).text(message);
    }

    public static int variants(Tone tone) {
        return tone == Tone.ANGRY ? ANGRY_VARIANTS : CALM_VARIANTS;
    }

    /**
     * Variant (1-based) of the {@code index}-th item (0-based, display order)
     * of {@code type} on a page. Stable across JVMs: String.hashCode is specified.
     */
    public static int variant(YearMonth month, String type, Tone tone, int index) {
        int count = variants(tone);
        int base = Math.floorMod((month + "|" + type + "|" + tone.key()).hashCode(), count);
        return Math.floorMod(base + index, count) + 1;
    }

    public static String key(String type, Tone tone, int variant) {
        return "insight." + type + "." + tone.key() + "." + variant;
    }

    /**
     * Assigns variants to the items of one page in the order they are
     * requested, which must be the display order. Not thread-safe; create one
     * per request.
     */
    public final class Page {

        private final Tone tone;
        private final YearMonth month;
        private final Locale locale;
        private final Map<String, Integer> nextIndexByType = new HashMap<>();

        private Page(Tone tone, YearMonth month, Locale locale) {
            this.tone = tone;
            this.month = month;
            this.locale = locale;
        }

        public String text(Message message) {
            return messageSource.getMessage(nextKey(message.type()), message.args(), locale);
        }

        /** Label for a budget's state; OK keeps its neutral wording in every tone. */
        public String budgetLabel(BudgetState state, String category) {
            if (state == BudgetState.OK) {
                return messageSource.getMessage("budgets.state.ok", null, locale);
            }
            String type = state == BudgetState.OVER ? Message.BUDGET_OVER : Message.BUDGET_WARNING;
            return messageSource.getMessage(nextKey(type), new Object[] {category}, locale);
        }

        private String nextKey(String type) {
            int index = nextIndexByType.merge(type, 1, Integer::sum) - 1;
            return key(type, tone, variant(month, type, tone, index));
        }
    }
}
