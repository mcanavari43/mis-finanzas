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

/** {@code app.tokens.invitation-ttl} and {@code app.tokens.reset-ttl} override the link lifetimes. */
@SpringBootTest(properties = {"app.tokens.invitation-ttl=2h", "app.tokens.reset-ttl=3h"})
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

    @Test
    void resetLinksExpireAfterTheConfiguredTtl() {
        long admin = Owners.create(users, "admin@example.com");
        long target = Owners.create(users, "ben@example.com");

        IssuedToken issued = tokens.issuePasswordReset(admin, target);

        assertThat(issued.expiresAt()).isCloseTo(Instant.now().plus(Duration.ofHours(3)), within(1, ChronoUnit.MINUTES));
        assertThat(tokens.isRedeemable(issued.rawToken(), TokenPurpose.PASSWORD_RESET)).isTrue();
    }
}
