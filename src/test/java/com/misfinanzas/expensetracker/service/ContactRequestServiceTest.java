package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.ContactMethod;
import com.misfinanzas.expensetracker.domain.ContactRequest;
import com.misfinanzas.expensetracker.repository.ContactRequestRepository;
import com.misfinanzas.expensetracker.service.ContactRequestService.Submission;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ContactRequestServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-14T10:00:00Z");

    private ContactRequestRepository repository;
    private ContactRequestService service;

    @BeforeEach
    void setUp() {
        repository = mock(ContactRequestRepository.class);
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        service = new ContactRequestService(repository, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private ContactRequest stored(Submission submission, Locale locale) {
        service.submit(submission, locale);
        ArgumentCaptor<ContactRequest> captor = ArgumentCaptor.forClass(ContactRequest.class);
        verify(repository).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void aSubmissionIsStoredWithTheDateAndTheLanguageAndOpen() {
        ContactRequest request = stored(new Submission("Ana", "ana@example.com", ContactMethod.PAPER, null,
                "Muy complicadas.", "Que sea simple."), Locale.ITALIAN);

        assertThat(request.getName()).isEqualTo("Ana");
        assertThat(request.getContact()).isEqualTo("ana@example.com");
        assertThat(request.getCurrentMethod()).isEqualTo(ContactMethod.PAPER);
        assertThat(request.getOtherAppsFeedback()).isEqualTo("Muy complicadas.");
        assertThat(request.getWish()).isEqualTo("Que sea simple.");
        assertThat(request.getLocale()).isEqualTo("it");
        assertThat(request.getCreatedAt()).isEqualTo(NOW);
        assertThat(request.isHandled()).isFalse();
    }

    @Test
    void anyLanguageOtherThanItalianIsStoredAsSpanish() {
        assertThat(stored(new Submission("A", "B", ContactMethod.NONE, null, null, "C"), Locale.FRENCH).getLocale())
                .isEqualTo("es");
    }

    @Test
    void whichAppIsKeptOnlyForOtherAppAndBlankOptionalTextsBecomeNull() {
        ContactRequest spreadsheet = stored(new Submission("A", "B", ContactMethod.SPREADSHEET, "Fintonic", "  ",
                "C"), Locale.forLanguageTag("es"));

        assertThat(spreadsheet.getOtherApp()).isNull();
        assertThat(spreadsheet.getOtherAppsFeedback()).isNull();
    }

    @Test
    void whichAppIsKeptForOtherApp() {
        assertThat(stored(new Submission("A", "B", ContactMethod.OTHER_APP, "Fintonic", null, "C"), Locale.ITALIAN)
                .getOtherApp()).isEqualTo("Fintonic");
    }

    @Test
    void togglingMarksAnOpenRequestAnsweredAndBackAgain() {
        ContactRequest request = new ContactRequest("A", "B", ContactMethod.NONE, null, null, "C", "es", NOW);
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
        ContactRequest request = new ContactRequest("A", "B", ContactMethod.NONE, null, null, "C", "es", NOW);
        when(repository.findById(3L)).thenReturn(Optional.of(request));

        assertThat(service.delete(3)).isTrue();
        verify(repository).delete(request);
    }

    @Test
    void neitherTheSubmissionNorTheRequestPrintsWhatTheVisitorWrote() {
        Submission submission = new Submission("Ana Secreta", "ana@example.com", ContactMethod.NONE, null, null,
                "deseo");
        ContactRequest request = new ContactRequest("Ana Secreta", "ana@example.com", ContactMethod.NONE, null, null,
                "deseo", "es", NOW);

        assertThat(submission.toString() + request).doesNotContain("Ana").doesNotContain("ana@example.com")
                .doesNotContain("deseo");
    }
}
