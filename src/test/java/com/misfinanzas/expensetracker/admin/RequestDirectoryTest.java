package com.misfinanzas.expensetracker.admin;

import com.misfinanzas.expensetracker.admin.RequestDirectory.Filter;
import com.misfinanzas.expensetracker.admin.RequestDirectory.Status;
import com.misfinanzas.expensetracker.domain.ContactChannel;
import com.misfinanzas.expensetracker.domain.ContactMethod;
import com.misfinanzas.expensetracker.domain.ContactRequest;
import com.misfinanzas.expensetracker.service.ContactRequestService.InvitationState;
import com.misfinanzas.expensetracker.service.ContactRequestService.Row;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RequestDirectoryTest {

    private static Row row(String name, String contact, boolean handled, InvitationState invitation) {
        ContactRequest request = new ContactRequest(name, contact, ContactChannel.EMAIL, Set.of(ContactMethod.NONE),
                null, null, "Something simple.", "es", Instant.parse("2026-10-12T09:00:00Z"));
        if (handled) {
            request.setHandledAt(Instant.parse("2026-10-13T09:00:00Z"));
        }
        return new Row(request, invitation, null);
    }

    @Test
    void onlyAllIsTheOtherFilterAndTheDefaultNeverTravels() {
        assertThat(Filter.parse(" ALL ")).isEqualTo(Filter.ALL);
        assertThat(Filter.parse(null)).isEqualTo(Filter.OPEN);
        assertThat(Filter.parse("//evil.example")).isEqualTo(Filter.OPEN);
        assertThat(Filter.OPEN.param()).isNull();
        assertThat(Filter.ALL.param()).isEqualTo("all");
    }

    @Test
    void anAcceptedInvitationWinsOverTheAnsweredMark() {
        assertThat(Status.of(row("Ana", "a@x.org", false, InvitationState.NONE))).isEqualTo(Status.OPEN);
        assertThat(Status.of(row("Ana", "a@x.org", false, InvitationState.PENDING))).isEqualTo(Status.OPEN);
        assertThat(Status.of(row("Ana", "a@x.org", true, InvitationState.EXPIRED))).isEqualTo(Status.HANDLED);
        assertThat(Status.of(row("Ana", "a@x.org", true, InvitationState.ACCEPTED))).isEqualTo(Status.ACCEPTED);
        assertThat(Status.ACCEPTED.tag()).isEqualTo("accepted");
    }

    @Test
    void theSearchMatchesANameOrContactFragmentIgnoringCase() {
        Row maria = row("María Rossi", "+39 333 123 4567", false, InvitationState.NONE);

        assertThat(RequestDirectory.matches(maria, "")).isTrue();
        assertThat(RequestDirectory.matches(maria, "MARÍA")).isTrue();
        assertThat(RequestDirectory.matches(maria, "333 123")).isTrue();
        assertThat(RequestDirectory.matches(maria, "ana")).isFalse();
    }

    @Test
    void theLinksKeepTheFilterAndTheSearch() {
        assertThat(RequestDirectory.links(Filter.OPEN, "").select(5)).isEqualTo("/admin/requests?selected=5");
        assertThat(RequestDirectory.links(Filter.ALL, "a b").select(5))
                .isEqualTo("/admin/requests?filter=all&q=a+b&selected=5");
        assertThat(RequestDirectory.links(Filter.ALL, "a b").filter(null)).isEqualTo("/admin/requests?q=a+b");
        assertThat(RequestDirectory.links(Filter.ALL, "a b").withoutQuery()).isEqualTo("/admin/requests?filter=all");
    }
}
