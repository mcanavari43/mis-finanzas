package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.ResetView;
import com.misfinanzas.expensetracker.admin.AdminAccountService.UserView;
import com.misfinanzas.expensetracker.admin.UserDirectory.Filter;
import com.misfinanzas.expensetracker.admin.UserDirectory.Links;
import com.misfinanzas.expensetracker.admin.UserDirectory.Row;
import com.misfinanzas.expensetracker.admin.UserDirectory.Status;
import com.misfinanzas.expensetracker.domain.UserRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class UserDirectoryTest {

    private static final Instant NOW = Instant.parse("2026-11-12T10:00:00Z");

    private static UserView user(long id, String email, UserRole role, boolean enabled, int createdDaysAgo,
                                 Integer lastLoginDaysAgo) {
        return new UserView(id, email, role, enabled, NOW.minus(Duration.ofDays(createdDaysAgo)),
                lastLoginDaysAgo == null ? null : NOW.minus(Duration.ofDays(lastLoginDaysAgo)));
    }

    private static Filter only(UserView user) {
        Filter found = null;
        for (Filter filter : new Filter[] {Filter.ACTIVE, Filter.INACTIVE, Filter.DISABLED}) {
            if (filter.matches(user, NOW)) {
                assertThat(found).as("%s is in one filter only", user.email()).isNull();
                found = filter;
            }
        }
        assertThat(Filter.ALL.matches(user, NOW)).isTrue();
        return found;
    }

    /**
     * The definition of "inactive": an enabled account whose last sign-in is more than 30 days ago, or that never
     * signed in and was created more than 30 days ago. Disabled accounts are only "disabled".
     */
    @Test
    void inactiveMeansEnabledButNoSignInForMoreThanThirtyDays() {
        assertThat(only(user(1, "recent@x", UserRole.USER, true, 90, 1))).isEqualTo(Filter.ACTIVE);
        assertThat(only(user(2, "edge@x", UserRole.USER, true, 90, 30))).isEqualTo(Filter.ACTIVE);
        assertThat(only(user(3, "dormant@x", UserRole.USER, true, 90, 31))).isEqualTo(Filter.INACTIVE);
        assertThat(only(user(4, "new@x", UserRole.USER, true, 5, null))).isEqualTo(Filter.ACTIVE);
        assertThat(only(user(5, "never@x", UserRole.USER, true, 31, null))).isEqualTo(Filter.INACTIVE);
        assertThat(only(user(6, "off@x", UserRole.USER, false, 90, 1))).isEqualTo(Filter.DISABLED);
        assertThat(only(user(7, "offold@x", UserRole.ADMIN, false, 90, null))).isEqualTo(Filter.DISABLED);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "NULL", value = {"NULL, ALL", "'', ALL", "all, ALL", "Active, ACTIVE", " inactive , INACTIVE",
            "disabled, DISABLED", "deleted, ALL"})
    void anUnknownFilterIsAll(String value, Filter expected) {
        assertThat(Filter.parse(value)).isEqualTo(expected);
    }

    @Test
    void theSearchMatchesAnExactIdOrAnEmailFragment() {
        UserView ana = user(12, "Ana.B@Example.com", UserRole.USER, true, 1, null);

        assertThat(UserDirectory.matches(ana, "")).isTrue();
        assertThat(UserDirectory.matches(ana, "12")).isTrue();
        assertThat(UserDirectory.matches(ana, "1")).as("an id is exact, not a fragment").isFalse();
        assertThat(UserDirectory.matches(ana, "99999999999999999999")).isFalse();
        assertThat(UserDirectory.matches(ana, "ana.b@")).isTrue();
        assertThat(UserDirectory.matches(ana, "EXAMPLE")).isTrue();
        assertThat(UserDirectory.matches(ana, "ben")).isFalse();
        assertThat(UserDirectory.normalize("  ana  ")).isEqualTo("ana");
        assertThat(UserDirectory.normalize(null)).isEmpty();
        assertThat(UserDirectory.normalize("x".repeat(300))).hasSize(254);
    }

    @Test
    void theStatusTagPrefersDisabledThenAPendingResetThenTheRole() {
        ResetView reset = new ResetView(9, 1, "a@x", NOW, NOW.plusSeconds(3600));

        assertThat(Row.of(user(1, "a@x", UserRole.USER, false, 1, null), reset).status()).isEqualTo(Status.DISABLED);
        assertThat(Row.of(user(1, "a@x", UserRole.USER, true, 1, null), reset).status())
                .isEqualTo(Status.RESET_PENDING);
        assertThat(Row.of(user(1, "a@x", UserRole.ADMIN, true, 1, null), null).status()).isEqualTo(Status.ADMIN);
        assertThat(Row.of(user(1, "a@x", UserRole.USER, true, 1, null), null).status()).isEqualTo(Status.ACTIVE);
        assertThat(Status.RESET_PENDING.tag()).isEqualTo("reset-pending");
        assertThat(Row.of(user(1, "a@x", UserRole.ADMIN, true, 1, null), null).resettable()).isFalse();
        assertThat(Row.of(user(1, "a@x", UserRole.USER, false, 1, null), null).resettable()).isFalse();
        assertThat(Row.of(user(1, "a@x", UserRole.USER, true, 1, null), null).resettable()).isTrue();
    }

    @ParameterizedTest
    @CsvSource({"diego.g@gmail.com, DG", "ana@x.org, AN", "r@x.org, R", "maría_lópez@x.org, ML", "@x.org, ?"})
    void initialsComeFromTheLocalPartOfTheEmail(String email, String initials) {
        assertThat(UserDirectory.initials(email)).isEqualTo(initials);
    }

    @Test
    void theLinksKeepTheFilterAndTheEncodedSearch() {
        Links links = new Links(Filter.INACTIVE, "ana+1@x y");

        assertThat(links.select(7)).isEqualTo("/admin/users?filter=inactive&q=ana%2B1%40x+y&selected=7");
        assertThat(links.list()).isEqualTo("/admin/users?filter=inactive&q=ana%2B1%40x+y");
        assertThat(links.withoutQuery()).isEqualTo("/admin/users?filter=inactive");
        assertThat(links.filter(Filter.ALL)).isEqualTo("/admin/users?q=ana%2B1%40x+y");
        assertThat(new Links(Filter.ALL, "").select(3)).isEqualTo("/admin/users?selected=3");
    }
}
