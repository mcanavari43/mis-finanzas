package com.misfinanzas.expensetracker.architecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * R4.5: admin code must not reach any user's financial data. The rule is an allow-list, not a
 * deny-list: from the application's own persistence, service and extraction layers the
 * admin package may use ONLY the account types named below, so a new financial repository,
 * service or entity is off limits to it without anyone having to remember to extend a list.
 * Framework and JDK types are not restricted.
 */
class AdminIsolationArchTest {

    private static final String ROOT = "com.misfinanzas.expensetracker";

    /** The only application types of the guarded layers that admin code may depend on. */
    private static final Set<String> ACCOUNT_TYPES = Set.of(
            ROOT + ".domain.User",
            ROOT + ".domain.UserRole",
            ROOT + ".domain.AccountToken",
            ROOT + ".domain.TokenPurpose",
            ROOT + ".domain.AccountAudit",
            ROOT + ".domain.AuditAction",
            ROOT + ".repository.UserRepository",
            ROOT + ".repository.AccountTokenRepository",
            ROOT + ".repository.AccountAuditRepository",
            ROOT + ".service.AccountTokenService",
            // The one writer of the audit trail; registration, reset and the contact form use it too.
            ROOT + ".service.AccountAuditRecorder",
            ROOT + ".security.SessionRevoker",
            // The "Quiero usarla" requests: sent by visitors without an account, so nobody's financial data.
            ROOT + ".domain.ContactRequest",
            ROOT + ".domain.ContactMethod",
            ROOT + ".domain.ContactChannel",
            ROOT + ".service.ContactRequestService",
            // Phone/email detection shared by the contact form and the invitation links: pure text, no data access.
            ROOT + ".domain.ContactAddress",
            // The validated public address that invitation and reset links are built from: pure text.
            ROOT + ".service.PublicBaseUrl",
            // Emails an invitation link to an address the admin typed: pure text and mail, no data access.
            ROOT + ".service.InvitationEmailService");

    private static final Set<String> GUARDED_PACKAGES = Set.of(
            ROOT + ".domain", ROOT + ".repository", ROOT + ".service", ROOT + ".extraction");

    private static JavaClasses classes;

    @BeforeAll
    static void importApplicationClasses() {
        classes = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages(ROOT);
    }

    private static boolean isAllowedAccountType(JavaClass target) {
        // Nested types (AccountTokenService$IssuedToken) travel with their outer class.
        String outer = target.getName().split("\\$")[0];
        return ACCOUNT_TYPES.contains(outer);
    }

    private static DescribedPredicate<JavaClass> financialOrUnlistedApplicationType() {
        return new DescribedPredicate<>("application types outside the account types: financial repositories, "
                + "services, entities and extraction code") {
            @Override
            public boolean test(JavaClass target) {
                return GUARDED_PACKAGES.contains(target.getPackageName()) && !isAllowedAccountType(target);
            }
        };
    }

    private static ArchRule isolationRuleFor(String packagePattern) {
        return noClasses().that().resideInAPackage(packagePattern)
                .should().dependOnClassesThat(financialOrUnlistedApplicationType())
                .as("classes in " + packagePattern + " must not depend on financial data types");
    }

    @Test
    void theAdminPackageExistsSoTheRuleIsNotVacuous() {
        assertThat(classes.stream().filter(c -> c.getPackageName().equals(ROOT + ".admin")))
                .extracting(JavaClass::getSimpleName)
                .contains("AdminAccountService", "AdminUserController", "AdminInvitationController",
                        "AdminContactRequestController");
    }

    @Test
    void adminCodeDoesNotDependOnFinancialRepositoriesServicesOrEntities() {
        isolationRuleFor("..admin..").check(classes);
    }

    @Test
    void adminCodeDoesNotUseTheFinancialLayersByNameEither() {
        // Belt and braces next to the allow-list: no application type named after the financial features.
        DescribedPredicate<JavaClass> financialName = DescribedPredicate.describe("an application type named after "
                        + "transactions, categories, budgets, insights or receipts",
                target -> target.getPackageName().startsWith(ROOT) && !target.getPackageName().equals(ROOT + ".admin")
                        && List.of("Transaction", "Category", "Budget", "Insights", "Receipt").stream()
                        .anyMatch(prefix -> target.getSimpleName().startsWith(prefix)));
        noClasses().that().resideInAPackage("..admin..").should().dependOnClassesThat(financialName)
                .check(classes);
    }

    private static ArchRule noPersistenceInfrastructureFor(String packagePattern) {
        return noClasses().that().resideInAPackage(packagePattern)
                .should().dependOnClassesThat().resideInAnyPackage("jakarta.persistence..", "org.springframework.jdbc..")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("javax.sql.DataSource")
                .as("classes in " + packagePattern + " must reach the database only through the account repositories");
    }

    @Test
    void adminCodeHasNoEntityManagerJdbcOrDataSourceToWriteItsOwnQueries() {
        noPersistenceInfrastructureFor("..admin..").check(classes);
    }

    @Test
    void thePersistenceRuleDoesDetectDirectDatabaseAccess() {
        // SecurityConfig takes a DataSource, so the rule must fail for it.
        assertThatThrownBy(() -> noPersistenceInfrastructureFor("..config..").check(classes))
                .isInstanceOf(AssertionError.class).hasMessageContaining("DataSource");
    }

    @Test
    void theRuleDoesDetectFinancialDependencies() {
        // Proof that the rule can fail: the ledger controller does depend on the transaction service.
        assertThatThrownBy(() -> isolationRuleFor("..web..").check(classes))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("TransactionService");
    }

    @Test
    void accountTypesAreStillAllowedAndRealClasses() {
        for (String type : ACCOUNT_TYPES) {
            assertThat(classes.contain(type)).as(type).isTrue();
        }
    }
}
