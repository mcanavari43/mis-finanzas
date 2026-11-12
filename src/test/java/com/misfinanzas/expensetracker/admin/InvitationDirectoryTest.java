package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.AdminAccountService.InvitationView;
import com.misfinanzas.expensetracker.admin.InvitationDirectory.Filter;
import com.misfinanzas.expensetracker.admin.InvitationDirectory.InvitationRow;
import com.misfinanzas.expensetracker.admin.InvitationDirectory.Status;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class InvitationDirectoryTest {

    private static final Instant NOW = Instant.parse("2026-11-12T10:00:00Z");
    private static final Instant BEFORE = NOW.minusSeconds(3_600);
    private static final Instant LATER = NOW.plusSeconds(3_600);

    private static InvitationView view(String label, Instant expiresAt, Instant usedAt, Instant revokedAt) {
        return new InvitationView(7, label, BEFORE.minusSeconds(3_600), expiresAt, usedAt, revokedAt);
    }

    @Test
    void usedWinsOverRevokedWhichWinsOverExpired() {
        assertThat(Status.of(view("a", LATER, null, null), NOW)).isEqualTo(Status.PENDING);
        assertThat(Status.of(view("a", BEFORE, null, null), NOW)).isEqualTo(Status.EXPIRED);
        assertThat(Status.of(view("a", NOW, null, null), NOW)).as("expiring now is expired").isEqualTo(Status.EXPIRED);
        assertThat(Status.of(view("a", BEFORE, null, BEFORE), NOW)).isEqualTo(Status.REVOKED);
        assertThat(Status.of(view("a", BEFORE, BEFORE, BEFORE), NOW)).isEqualTo(Status.ACCEPTED);
        assertThat(Status.ACCEPTED.tag()).isEqualTo("accepted");
    }

    @Test
    void onlyAPendingInvitationHasActions() {
        assertThat(InvitationRow.of(view("a", LATER, null, null), NOW).pending()).isTrue();
        assertThat(InvitationRow.of(view("a", LATER, null, BEFORE), NOW).pending()).isFalse();
    }

    @Test
    void theSearchMatchesANoteFragmentIgnoringCaseAndANoteIsNeededForATerm() {
        assertThat(InvitationDirectory.matches(view("Tía Mía", LATER, null, null), "TÍA")).isTrue();
        assertThat(InvitationDirectory.matches(view("Tía Mía", LATER, null, null), "leo")).isFalse();
        assertThat(InvitationDirectory.matches(view(null, LATER, null, null), "")).isTrue();
        assertThat(InvitationDirectory.matches(view(null, LATER, null, null), "a")).isFalse();
    }

    @Test
    void onlyAllIsTheOtherFilter() {
        assertThat(Filter.parse("all")).isEqualTo(Filter.ALL);
        assertThat(Filter.parse("pending")).isEqualTo(Filter.PENDING);
        assertThat(Filter.parse(null).param()).isNull();
        assertThat(InvitationDirectory.links(Filter.ALL, "x").select(3)).isEqualTo("/admin/invitations?filter=all&q=x&selected=3");
    }
}
