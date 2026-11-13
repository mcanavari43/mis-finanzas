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

    @Test
    void anOldPendingInvitationBeyondTheLatest200IsInBothFiltersAndTheCountsMatchTheRows() {
        // 200 newer invitations, all revoked, and one pending invitation older than all of them.
        java.util.List<InvitationView> recent = java.util.stream.IntStream.rangeClosed(1, 200)
                .mapToObj(i -> new InvitationView(1_000 + i, "new " + i, BEFORE.plusSeconds(i), LATER, null, BEFORE))
                .toList();
        InvitationView old = new InvitationView(5, "old", BEFORE.minusSeconds(86_400), LATER, null, null);

        InvitationDirectory.Listing listing = InvitationDirectory.listing(recent, java.util.List.of(old), "", NOW);

        assertThat(listing.all()).hasSize(201);
        assertThat(listing.all().get(0).invitation().id()).as("newest first").isEqualTo(1_200);
        assertThat(listing.all().get(200).invitation()).isEqualTo(old);
        assertThat(listing.pending()).extracting(row -> row.invitation().id()).containsExactly(5L);
        assertThat(listing.rows(Filter.ALL)).isSameAs(listing.all());
        assertThat(listing.rows(Filter.PENDING)).isSameAs(listing.pending());
    }

    @Test
    void anInvitationInBothListsIsListedOnceAndItsStatusUsesTheOneInstant() {
        InvitationView expiring = new InvitationView(9, "Tía", BEFORE, NOW.plusSeconds(1), null, null);

        InvitationDirectory.Listing atNow = InvitationDirectory.listing(java.util.List.of(expiring),
                java.util.List.of(expiring), "", NOW);
        InvitationDirectory.Listing later = InvitationDirectory.listing(java.util.List.of(expiring),
                java.util.List.of(expiring), "tía", LATER);

        assertThat(atNow.all()).hasSize(1);
        assertThat(atNow.pending()).hasSize(1);
        assertThat(later.all()).singleElement().extracting(InvitationRow::status).isEqualTo(Status.EXPIRED);
        assertThat(later.pending()).as("expired by then: not counted as pending").isEmpty();
        assertThat(InvitationDirectory.listing(java.util.List.of(expiring), java.util.List.of(), "leo", NOW).all())
                .isEmpty();
    }
}
