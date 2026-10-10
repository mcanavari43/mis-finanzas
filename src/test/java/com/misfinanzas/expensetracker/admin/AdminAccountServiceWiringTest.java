package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.domain.User;
import com.misfinanzas.expensetracker.domain.UserRole;
import com.misfinanzas.expensetracker.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Without {@code app.public-base-url} (or APP_PUBLIC_BASE_URL) the links point at the local default. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:AdminWiringDefault;MODE=PostgreSQL;"
        + "DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
@Transactional
class AdminAccountServiceWiringTest {

    @Autowired
    private AdminAccountService service;

    @Autowired
    private UserRepository users;

    @Test
    void withoutConfigurationLinksPointAtLocalhost() {
        long admin = users.saveAndFlush(new User("boss@example.com", "$2a$10$hash", UserRole.ADMIN, Instant.now()))
                .getId();

        assertThat(service.issueInvitation(admin, null).url()).startsWith("http://localhost:8080/register?token=");
    }
}
