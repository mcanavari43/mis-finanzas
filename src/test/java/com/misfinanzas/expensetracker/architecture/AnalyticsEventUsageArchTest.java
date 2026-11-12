package com.misfinanzas.expensetracker.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Funnel events fire only from the four web controllers that handle a real, user-driven success. Anything else, in
 * particular a machine path such as the API ingest, must not use them: {@code first-transaction-created} would then
 * count a transaction the person never created on the site.
 */
class AnalyticsEventUsageArchTest {

    private static final String WEB = "com.misfinanzas.expensetracker.web.";

    @Test
    void onlyTheFourUserFacingControllersUseTheEvents() {
        JavaClasses classes = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.misfinanzas.expensetracker");

        Set<String> users = new TreeSet<>();
        classes.stream().filter(c -> !c.getName().equals(WEB + "AnalyticsEvent"))
                .filter(c -> c.getDirectDependenciesFromSelf().stream()
                        .anyMatch(d -> d.getTargetClass().getName().equals(WEB + "AnalyticsEvent")))
                .forEach(c -> users.add(c.getName()));

        assertThat(users).containsExactly(WEB + "ContactController", WEB + "ReceiptController",
                WEB + "RegistrationController", WEB + "TransactionController");
    }
}
