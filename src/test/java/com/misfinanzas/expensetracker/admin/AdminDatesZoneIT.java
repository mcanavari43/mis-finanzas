package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.security.AppUserPrincipal;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The admin pages print every date in the viewer's time zone: the {@code tz} cookie when it is a zone, else the
 * configured {@code app.default-zone} (set to Tokyo here so it cannot be mistaken for the built-in Europe/Rome).
 * The audit row is pinned to a past instant, and the year is not asserted, so the test does not age.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:AdminDatesZoneIT;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
                + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "app.public-base-url=https://finanzas.example.org",
        "app.default-zone=Asia/Tokyo"})
@AutoConfigureMockMvc
class AdminDatesZoneIT {

    private static final Pattern TIME = Pattern.compile(
            "<time datetime=\"2026-01-05T08:30:00Z\" title=\"([^\"]*)\">([^<]*)</time>");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    private AppUserPrincipal admin;

    @BeforeEach
    void seed() {
        cleanUp();
        long boss = users.saveAndFlush(new User("boss@example.com", "$2a$10$hash", UserRole.ADMIN,
                Instant.parse("2026-01-01T08:00:00Z"))).getId();
        admin = new AppUserPrincipal(boss, "boss@example.com", "{noop}unused", UserRole.ADMIN, true);
        jdbc.update("INSERT INTO account_audit (actor_user_id, target_user_id, action, detail, created_at)"
                + " VALUES (?, NULL, 'INVITATION_ISSUED', 'Ana', ?)", boss,
                java.sql.Timestamp.from(Instant.parse("2026-01-05T08:30:00Z")));
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM account_audit");
        jdbc.update("DELETE FROM users");
    }

    private Matcher activity(Cookie... cookies) throws Exception {
        var request = get("/admin/activity").with(user(admin));
        if (cookies.length > 0) {
            request.cookie(cookies);
        }
        String body = mockMvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        Matcher matcher = TIME.matcher(body);
        assertThat(matcher.find()).as("a <time> element for the entry in %s", body).isTrue();
        return matcher;
    }

    @Test
    void withoutACookieTheConfiguredDefaultZoneApplies() throws Exception {
        Matcher time = activity();

        assertThat(time.group(2)).endsWith("17:30");
        assertThat(time.group(1)).contains("17:30");
    }

    @Test
    void theTzCookieWinsOverTheDefault() throws Exception {
        Matcher time = activity(new Cookie("tz", "America/Argentina/Buenos_Aires"));

        assertThat(time.group(2)).endsWith("05:30");
    }

    @Test
    void aCookieThatIsNotAZoneFallsBackToTheDefault() throws Exception {
        Matcher time = activity(new Cookie("tz", "Mars/Phobos"));

        assertThat(time.group(2)).endsWith("17:30");
    }

    @Test
    void thePageNoLongerPrintsAUtcSuffixOrAFixedFormat() throws Exception {
        String body = mockMvc.perform(get("/admin/activity").with(user(admin))).andReturn().getResponse()
                .getContentAsString();

        assertThat(body).doesNotContain(" UTC<").doesNotContain("2026-01-05 08:30");
    }
}
