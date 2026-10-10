package com.misfinanzas.expensetracker.repository;

import com.misfinanzas.expensetracker.domain.AccountAudit;
import com.misfinanzas.expensetracker.domain.AuditAction;
import com.misfinanzas.expensetracker.support.Owners;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The audit trail through JPA on H2 in PostgreSQL mode. */
@SpringBootTest
@Transactional
class AccountAuditRepositoryTest {

    private static final Instant NOW = Instant.parse("2026-10-10T10:00:00Z");

    @Autowired
    private AccountAuditRepository audit;

    @Autowired
    private UserRepository users;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    private long admin;
    private long ana;

    @BeforeEach
    void createAccounts() {
        admin = Owners.create(users, "admin@example.com");
        ana = Owners.create(users, "ana@example.com");
    }

    @Test
    void anEntryRoundTripsWithItsActorTargetActionAndTime() {
        audit.save(new AccountAudit(admin, ana, AuditAction.RESET_ISSUED, NOW));
        entityManager.flush();
        entityManager.clear();

        AccountAudit loaded = audit.findTop50ByOrderByCreatedAtDescIdDesc().get(0);

        assertThat(loaded.getActorUserId()).isEqualTo(admin);
        assertThat(loaded.getTargetUserId()).isEqualTo(ana);
        assertThat(loaded.getAction()).isEqualTo(AuditAction.RESET_ISSUED);
        assertThat(loaded.getCreatedAt()).isEqualTo(NOW);
        assertThat(loaded.getId()).isNotNull();
    }

    @Test
    void anInvitationEntryHasNoTarget() {
        audit.save(new AccountAudit(admin, null, AuditAction.INVITATION_ISSUED, NOW));
        entityManager.flush();
        entityManager.clear();

        assertThat(audit.findTop50ByOrderByCreatedAtDescIdDesc().get(0).getTargetUserId()).isNull();
    }

    @Test
    void theLatestFiftyComeNewestFirst() {
        for (int i = 0; i < 55; i++) {
            audit.save(new AccountAudit(admin, ana, AuditAction.USER_DISABLED, NOW.plusSeconds(i)));
        }
        entityManager.flush();
        entityManager.clear();

        List<AccountAudit> latest = audit.findTop50ByOrderByCreatedAtDescIdDesc();

        assertThat(latest).hasSize(50);
        assertThat(latest.get(0).getCreatedAt()).isEqualTo(NOW.plusSeconds(54));
        assertThat(latest.get(49).getCreatedAt()).isEqualTo(NOW.plusSeconds(5));
    }

    @Test
    void entriesWithTheSameInstantAreOrderedByIdNewestFirst() {
        AccountAudit first = audit.save(new AccountAudit(admin, ana, AuditAction.USER_DISABLED, NOW));
        AccountAudit second = audit.save(new AccountAudit(admin, ana, AuditAction.USER_ENABLED, NOW));
        entityManager.flush();
        entityManager.clear();

        assertThat(audit.findTop50ByOrderByCreatedAtDescIdDesc()).extracting(AccountAudit::getId)
                .containsExactly(second.getId(), first.getId());
    }

    @Test
    void searchByUserIdMatchesActorOrTargetNewestFirst() {
        long ben = Owners.create(users, "ben@example.com");
        AccountAudit first = audit.save(new AccountAudit(admin, ana, AuditAction.USER_DISABLED, NOW));
        AccountAudit second = audit.save(new AccountAudit(ana, null, AuditAction.USER_ENABLED, NOW.plusSeconds(1)));
        audit.save(new AccountAudit(admin, ben, AuditAction.USER_DISABLED, NOW.plusSeconds(2)));
        entityManager.flush();
        entityManager.clear();

        assertThat(audit.searchByUserId(ana, org.springframework.data.domain.PageRequest.of(0, 50)))
                .extracting(AccountAudit::getId).containsExactly(second.getId(), first.getId());
        assertThat(audit.searchByUserId(ana, org.springframework.data.domain.PageRequest.of(0, 1))).hasSize(1);
    }

    @Test
    void searchByEmailMatchesLowercasePatternsOnActorOrTargetAndHonoursTheEscape() {
        audit.save(new AccountAudit(admin, ana, AuditAction.USER_DISABLED, NOW));
        entityManager.flush();
        entityManager.clear();
        var page = org.springframework.data.domain.PageRequest.of(0, 50);

        assertThat(audit.searchByEmail("%ana@%", page)).hasSize(1);
        assertThat(audit.searchByEmail("%admin@%", page)).hasSize(1);
        assertThat(audit.searchByEmail("%!%%", page)).isEmpty();
        assertThat(audit.searchByEmail("%a!_a%", page)).isEmpty();
    }

    @Test
    void aNewAccountHasNoAdminResetMarker() {
        entityManager.flush();
        entityManager.clear();

        assertThat(users.findById(ana).orElseThrow().getPasswordResetByAdminAt()).isNull();
    }
}
