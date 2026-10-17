package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountToken;
import com.misfinanzas.expensetracker.domain.AuditAction;
import com.misfinanzas.expensetracker.domain.ContactChannel;
import com.misfinanzas.expensetracker.domain.ContactMethod;
import com.misfinanzas.expensetracker.domain.ContactRequest;
import com.misfinanzas.expensetracker.repository.AccountTokenRepository;
import com.misfinanzas.expensetracker.repository.ContactRequestRepository;
import com.misfinanzas.expensetracker.service.ContactRequestService.InvitationState;
import com.misfinanzas.expensetracker.service.ContactRequestService.Remaining;
import com.misfinanzas.expensetracker.service.ContactRequestService.Row;
import com.misfinanzas.expensetracker.service.ContactRequestService.Submission;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ContactRequestServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-14T10:00:00Z");

    private ContactRequestRepository repository;
    private AccountTokenRepository tokens;
    private AccountAuditRecorder recorder;
    private ContactRequestService service;

    @BeforeEach
    void setUp() {
        repository = mock(ContactRequestRepository.class);
        tokens = mock(AccountTokenRepository.class);
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        recorder = mock(AccountAuditRecorder.class);
        service = new ContactRequestService(repository, tokens, recorder, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static AccountToken invitation(long id, Instant expiresAt, Instant usedAt, Instant revokedAt) {
        AccountToken token = mock(AccountToken.class);
        when(token.getId()).thenReturn(id);
        when(token.getExpiresAt()).thenReturn(expiresAt);
        when(token.getUsedAt()).thenReturn(usedAt);
        when(token.getRevokedAt()).thenReturn(revokedAt);
        return token;
    }

    private static ContactRequest request(String name, Long invitationId) {
        ContactRequest request = new ContactRequest(name, "x", ContactChannel.EMAIL, Set.of(ContactMethod.NONE), null, null, "y", "es", NOW);
        if (invitationId != null) {
            request.linkInvitation(invitationId);
        }
        return request;
    }

    private ContactRequest stored(Submission submission, Locale locale) {
        service.submit(submission, locale);
        ArgumentCaptor<ContactRequest> captor = ArgumentCaptor.forClass(ContactRequest.class);
        verify(repository).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void aSubmissionIsAuditedAsRequestReceivedWithNoActorAndAReferenceNotTheName() {
        when(repository.save(any())).thenAnswer(invocation -> {
            ContactRequest request = invocation.getArgument(0);
            org.springframework.test.util.ReflectionTestUtils.setField(request, "id", 5L);
            return request;
        });
        service.submit(new Submission("Lucía", "lucia@example.com", ContactChannel.EMAIL,
                Set.of(ContactMethod.NONE), null, null, "Quiero probarla."), Locale.forLanguageTag("es"));

        verify(recorder).record(null, null, AuditAction.REQUEST_RECEIVED, "request:5");
    }

    @Test
    void aFailingAuditNeverLosesTheRequest() {
        when(repository.save(any())).thenAnswer(invocation -> {
            ContactRequest request = invocation.getArgument(0);
            org.springframework.test.util.ReflectionTestUtils.setField(request, "id", 5L);
            return request;
        });
        org.mockito.Mockito.doThrow(new IllegalStateException("audit down")).when(recorder)
                .record(any(), any(), any(), any());

        ContactRequest saved = service.submit(new Submission("Lucía", "lucia@example.com", ContactChannel.EMAIL,
                Set.of(ContactMethod.NONE), null, null, "Quiero probarla."), Locale.forLanguageTag("es"));

        assertThat(saved.getName()).isEqualTo("Lucía");
        verify(repository).save(any());
    }

    @Test
    void aSubmissionIsStoredWithTheDateAndTheLanguageAndOpen() {
        ContactRequest request = stored(new Submission("Ana", "ana@example.com", ContactChannel.EMAIL, Set.of(ContactMethod.PAPER), null,
                "Muy complicadas.", "Que sea simple."), Locale.ITALIAN);

        assertThat(request.getName()).isEqualTo("Ana");
        assertThat(request.getContact()).isEqualTo("ana@example.com");
        assertThat(request.getContactChannel()).isEqualTo(ContactChannel.EMAIL);
        assertThat(request.getCurrentMethods()).containsExactly(ContactMethod.PAPER);
        assertThat(request.getOtherAppsFeedback()).isEqualTo("Muy complicadas.");
        assertThat(request.getWish()).isEqualTo("Que sea simple.");
        assertThat(request.getLocale()).isEqualTo("it");
        assertThat(request.getCreatedAt()).isEqualTo(NOW);
        assertThat(request.isHandled()).isFalse();
    }

    @Test
    void anyLanguageOtherThanItalianIsStoredAsSpanish() {
        assertThat(stored(new Submission("A", "B", ContactChannel.EMAIL, Set.of(ContactMethod.NONE), null, null, "C"), Locale.FRENCH).getLocale())
                .isEqualTo("es");
    }

    @Test
    void whichAppIsKeptOnlyForOtherAppAndBlankOptionalTextsBecomeNull() {
        ContactRequest spreadsheet = stored(new Submission("A", "B", ContactChannel.EMAIL, Set.of(ContactMethod.SPREADSHEET), "Fintonic", "  ",
                "C"), Locale.forLanguageTag("es"));

        assertThat(spreadsheet.getOtherApp()).isNull();
        assertThat(spreadsheet.getOtherAppsFeedback()).isNull();
    }

    @Test
    void whichAppIsKeptForOtherApp() {
        assertThat(stored(new Submission("A", "B", ContactChannel.EMAIL, Set.of(ContactMethod.OTHER_APP), "Fintonic", null, "C"), Locale.ITALIAN)
                .getOtherApp()).isEqualTo("Fintonic");
    }

    @Test
    void togglingMarksAnOpenRequestAnsweredAndBackAgain() {
        ContactRequest request = new ContactRequest("A", "B", ContactChannel.EMAIL, Set.of(ContactMethod.NONE), null, null, "C", "es", NOW);
        when(repository.findById(7L)).thenReturn(Optional.of(request));

        assertThat(service.toggleHandled(7)).contains(true);
        assertThat(request.getHandledAt()).isEqualTo(NOW);
        assertThat(service.toggleHandled(7)).contains(false);
        assertThat(request.getHandledAt()).isNull();
    }

    @Test
    void togglingOrDeletingAnUnknownRequestReportsIt() {
        when(repository.findById(any())).thenReturn(Optional.empty());

        assertThat(service.toggleHandled(9)).isEmpty();
        assertThat(service.delete(9)).isFalse();
        verify(repository, never()).delete(any());
    }

    @Test
    void deletingRemovesTheRequest() {
        ContactRequest request = new ContactRequest("A", "B", ContactChannel.EMAIL, Set.of(ContactMethod.NONE), null, null, "C", "es", NOW);
        when(repository.findById(3L)).thenReturn(Optional.of(request));

        assertThat(service.delete(3)).isTrue();
        verify(repository).delete(request);
    }

    @Test
    void neitherTheSubmissionNorTheRequestPrintsWhatTheVisitorWrote() {
        Submission submission = new Submission("Ana Secreta", "ana@example.com", ContactChannel.EMAIL, Set.of(ContactMethod.NONE), null, null,
                "deseo");
        ContactRequest request = new ContactRequest("Ana Secreta", "ana@example.com", ContactChannel.EMAIL, Set.of(ContactMethod.NONE), null, null,
                "deseo", "es", NOW);

        assertThat(submission.toString() + request).doesNotContain("Ana").doesNotContain("ana@example.com")
                .doesNotContain("deseo");
    }

    // ---- invitations ------------------------------------------------------------------------------

    @Test
    void theInvitationStateComesFromTheInvitationItself() {
        Instant later = NOW.plusSeconds(3600);
        assertThat(ContactRequestService.stateOf(null, NOW)).isEqualTo(InvitationState.NONE);
        assertThat(ContactRequestService.stateOf(invitation(1, later, null, null), NOW))
                .isEqualTo(InvitationState.PENDING);
        assertThat(ContactRequestService.stateOf(invitation(1, NOW, null, null), NOW))
                .isEqualTo(InvitationState.EXPIRED);
        assertThat(ContactRequestService.stateOf(invitation(1, later, null, NOW), NOW))
                .isEqualTo(InvitationState.REVOKED);
        assertThat(ContactRequestService.stateOf(invitation(1, NOW.minusSeconds(60), NOW.minusSeconds(120), null),
                NOW)).isEqualTo(InvitationState.ACCEPTED);
    }

    @Test
    void onlyARequestWithoutALiveOrAcceptedInvitationCanBeInvited() {
        assertThat(InvitationState.NONE.canInvite()).isTrue();
        assertThat(InvitationState.EXPIRED.canInvite()).isTrue();
        assertThat(InvitationState.REVOKED.canInvite()).isTrue();
        assertThat(InvitationState.PENDING.canInvite()).isFalse();
        assertThat(InvitationState.ACCEPTED.canInvite()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "PT48H, 48, false",
            "PT31H59M, 31, false",
            "PT1H, 1, false",
            "PT59M59S, 60, true",
            "PT12M, 12, true",
            "PT11M1S, 12, true",
            "PT1S, 1, true"})
    void theTimeLeftIsWholeHoursOrMinutesRoundedUpUnderAnHour(String left, long amount, boolean minutes) {
        assertThat(Remaining.between(NOW, NOW.plus(Duration.parse(left))))
                .isEqualTo(new Remaining(amount, minutes));
    }

    @Test
    void theListLooksUpTheLinkedInvitationsInOneQueryAndCountsDown() {
        ContactRequest pending = request("Ana", 7L);
        ContactRequest none = request("Ben", null);
        when(repository.findNotAccepted(any())).thenReturn(List.of(pending, none));
        AccountToken token = invitation(7, NOW.plusSeconds(31 * 3600 + 5), null, null);
        when(tokens.findByIdIn(List.of(7L))).thenReturn(List.of(token));

        List<Row> rows = service.list(false);

        assertThat(rows).extracting(Row::invitation).containsExactly(InvitationState.PENDING, InvitationState.NONE);
        assertThat(rows.get(0).remaining()).isEqualTo(new Remaining(31, false));
        assertThat(rows.get(1).remaining()).isNull();
        verify(repository, never()).findTop200ByOrderByCreatedAtDescIdDesc();
    }

    @Test
    void anAcceptedInvitationMakesTheRequestHandledAndTheFullListIncludesIt() {
        ContactRequest accepted = request("Ana", 7L);
        when(repository.findTop200ByOrderByCreatedAtDescIdDesc()).thenReturn(List.of(accepted));
        AccountToken token = invitation(7, NOW, NOW.minusSeconds(5), null);
        when(tokens.findByIdIn(List.of(7L))).thenReturn(List.of(token));

        Row row = service.list(true).get(0);

        assertThat(row.invitation()).isEqualTo(InvitationState.ACCEPTED);
        assertThat(row.handled()).isTrue();
        assertThat(accepted.isHandled()).isFalse(); // derived, nothing was written
    }

    @Test
    void theOpenListUsesTheOpenQueryAndNeverTheFullOne() {
        ContactRequest ana = request("Ana", null);
        when(repository.findOpen(any())).thenReturn(List.of(ana));

        assertThat(service.listOpen()).extracting(Row::request).containsExactly(ana);
        verify(repository, never()).findNotAccepted(any());
        verify(repository, never()).findTop200ByOrderByCreatedAtDescIdDesc();
    }

    private static String initials(String name) {
        return new Row(request(name, null), InvitationState.NONE, null).initials();
    }

    @Test
    void theAvatarInitialsAreTheFirstLettersOfTheFirstTwoWords() {
        assertThat(initials("maría rossi")).isEqualTo("MR");
        assertThat(initials("  Ana  ")).isEqualTo("A");
        assertThat(initials("Juan Carlos Pérez")).isEqualTo("JC");
        assertThat(initials("Éva")).isEqualTo("É");
    }

    @Test
    void theInitialsSplitOnAnyWhitespaceIncludingTabsAndNoBreakSpaces() {
        assertThat(initials("Ana\tRossi")).isEqualTo("AR");
        assertThat(initials("Ana Rossi")).isEqualTo("AR");
        assertThat(initials("Ana Rossi\nLuca")).isEqualTo("AR");
        assertThat(initials("  Ana \t")).isEqualTo("A");
    }

    @Test
    void theInitialsFallBackToAQuestionMarkForABlankName() {
        assertThat(initials("   ")).isEqualTo("?");
        assertThat(initials(" \t")).isEqualTo("?");
    }

    @Test
    void theInitialsKeepOneLetterPerWordForSpecialCases() {
        assertThat(initials("ßeta")).isEqualTo("ß"); // upper-casing the whole string would give "SS"
        assertThat(initials("李 小龍")).isEqualTo("李小");
        assertThat(initials("Ольга Иванова")).isEqualTo("ОИ");
        String emoji = new String(Character.toChars(0x1F600)); // a surrogate pair is not cut in half
        assertThat(initials(emoji + " Ana")).isEqualTo(emoji + "A");
    }

    @Test
    void aFirstInvitationIsLinkedOnlyToARequestWithoutOne() {
        when(repository.linkFirstInvitation(5, 9)).thenReturn(1);

        assertThat(service.linkInvitation(5, null, 9)).isTrue();
        verify(repository, never()).replaceInvitation(anyLong(), anyLong(), anyLong());
    }

    @Test
    void aNewInvitationReplacesOnlyTheOneTheAdminSaw() {
        when(repository.replaceInvitation(5, 3, 9)).thenReturn(1);

        assertThat(service.linkInvitation(5, 3L, 9)).isTrue();
    }

    @Test
    void linkingFailsWhenTheRequestIsGoneOrWasLinkedMeanwhile() {
        when(repository.linkFirstInvitation(anyLong(), anyLong())).thenReturn(0);
        when(repository.replaceInvitation(anyLong(), anyLong(), anyLong())).thenReturn(0);

        assertThat(service.linkInvitation(5, null, 9)).isFalse();
        assertThat(service.linkInvitation(5, 3L, 9)).isFalse();
    }
}
