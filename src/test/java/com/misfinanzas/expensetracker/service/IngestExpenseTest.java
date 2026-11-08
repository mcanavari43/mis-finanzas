package com.misfinanzas.expensetracker.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** The description an ingested expense is stored with: merchant first, the note only as far as it fits. */
class IngestExpenseTest {

    private static final ParsedAmount AMOUNT = new ParsedAmount(new BigDecimal("10.00"), null, false);

    private static IngestExpense expense(String merchant, String note) {
        return new IngestExpense(AMOUNT, null, merchant, null, note, null);
    }

    @Test
    void theConceptIsTheMerchantAloneWhenThereIsNoNote() {
        assertThat(expense("Mercadona", null).concept()).isEqualTo("Mercadona");
    }

    @Test
    void theConceptJoinsMerchantAndNote() {
        assertThat(expense("Mercadona", "weekly shop").concept()).isEqualTo("Mercadona - weekly shop");
    }

    @Test
    void aLongNoteIsCutSoTheConceptFitsTheColumnAndTheMerchantIsNeverCut() {
        String merchant = "M".repeat(200);

        String concept = expense(merchant, "n".repeat(255)).concept();

        assertThat(concept).hasSize(255).startsWith(merchant + " - n");
    }

    @Test
    void aMerchantThatFillsTheColumnLeavesNoRoomForTheNote() {
        String merchant = "M".repeat(255);

        assertThat(expense(merchant, "anything").concept()).isEqualTo(merchant);
        assertThat(expense("M".repeat(253), "anything").concept()).isEqualTo("M".repeat(253));
    }

    @Test
    void theNoteIsCutAtACodePointBoundary() {
        String emojis = "😀".repeat(5);

        // 250 + " - " leaves room for exactly one two-unit character.
        String fits = expense("M".repeat(250), emojis).concept();
        assertThat(fits).hasSize(255).endsWith(" - 😀");

        // 251 + " - " leaves one unit: half a character, so the note is dropped, with its separator.
        String dropped = expense("M".repeat(251), emojis).concept();
        assertThat(dropped).isEqualTo("M".repeat(251));
    }
}
