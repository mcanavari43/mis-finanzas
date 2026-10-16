package com.misfinanzas.expensetracker.domain;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Stores the set of {@link ContactMethod}s a visitor ticked as one comma-separated string in enum order
 * ({@code SPREADSHEET,BANK_APP}), so the same set always has the same text. The tokens are checked here by enum
 * parsing, not by a database CHECK, which keeps the column portable between H2 and PostgreSQL.
 */
@Converter
public class ContactMethodsConverter implements AttributeConverter<Set<ContactMethod>, String> {

    private static final String SEPARATOR = ",";

    @Override
    public String convertToDatabaseColumn(Set<ContactMethod> methods) {
        if (methods == null) {
            return null;
        }
        return methods.stream().sorted().map(Enum::name).collect(Collectors.joining(SEPARATOR));
    }

    @Override
    public Set<ContactMethod> convertToEntityAttribute(String column) {
        Set<ContactMethod> methods = EnumSet.noneOf(ContactMethod.class);
        if (column != null && !column.isBlank()) {
            Arrays.stream(column.split(SEPARATOR)).map(String::strip).map(ContactMethod::valueOf)
                    .forEach(methods::add);
        }
        return methods;
    }
}
