package com.misfinanzas.expensetracker.domain;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContactMethodsConverterTest {

    private final ContactMethodsConverter converter = new ContactMethodsConverter();

    @Test
    void aSetIsStoredAsCommaSeparatedNamesInEnumOrderWhateverTheInsertionOrder() {
        Set<ContactMethod> ticked = new java.util.LinkedHashSet<>(
                java.util.List.of(ContactMethod.PAPER, ContactMethod.SPREADSHEET, ContactMethod.OTHER_APP));

        assertThat(converter.convertToDatabaseColumn(ticked)).isEqualTo("SPREADSHEET,OTHER_APP,PAPER");
    }

    @Test
    void everySetRoundTrips() {
        for (ContactMethod only : ContactMethod.values()) {
            Set<ContactMethod> single = EnumSet.of(only);
            assertThat(converter.convertToEntityAttribute(converter.convertToDatabaseColumn(single)))
                    .isEqualTo(single);
        }
        Set<ContactMethod> all = EnumSet.allOf(ContactMethod.class);
        assertThat(converter.convertToEntityAttribute(converter.convertToDatabaseColumn(all))).isEqualTo(all);
    }

    @Test
    void theLongestSetFitsTheColumn() {
        assertThat(converter.convertToDatabaseColumn(EnumSet.allOf(ContactMethod.class)).length())
                .isLessThanOrEqualTo(100);
    }

    @Test
    void nothingBecomesTheEmptyStringAndBack() {
        assertThat(converter.convertToDatabaseColumn(Set.of())).isEmpty();
        assertThat(converter.convertToEntityAttribute("")).isEmpty();
        assertThat(converter.convertToEntityAttribute(null)).isEmpty();
        assertThat(converter.convertToDatabaseColumn(null)).isNull();
    }

    @Test
    void aStoredSingleNameFromBeforeTheMigrationReadsAsASetOfOne() {
        assertThat(converter.convertToEntityAttribute("BANK_APP")).containsExactly(ContactMethod.BANK_APP);
    }

    @Test
    void anUnknownNameIsRejectedWhenRead() {
        assertThatThrownBy(() -> converter.convertToEntityAttribute("SPREADSHEET,CRYPTO"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
