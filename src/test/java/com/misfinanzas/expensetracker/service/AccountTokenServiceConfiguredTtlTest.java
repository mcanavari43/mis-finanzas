package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.TokenPurpose;
import com.misfinanzas.expensetracker.repository.UserRepository;
import com.misfinanzas.expensetracker.service.AccountTokenService.IssuedToken;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** {@code app.tokens.invitation-ttl} overrides the invitation lifetime. */
@SpringBootTest(properties = "app.tokens.invitation-ttl=2h")
@Transactional
class AccountTokenServiceConfiguredTtlTest {

    @Autowired
    private AccountTokenService tokens;

    @Autowired
    private UserRepository users;

    @Test
    void invitationsExpireAfterTheConfiguredTtl() {
        long admin = Owners.create(users, "admin@example.com");

        IssuedToken issued = tokens.issueInvitation(admin, "short ttl");

        assertThat(issued.expiresAt()).isCloseTo(Instant.now().plus(Duration.ofHours(2)), within(1, ChronoUnit.MINUTES));
        assertThat(tokens.isRedeemable(issued.rawToken(), TokenPurpose.INVITATION))
                .isTrue();
    }
}
