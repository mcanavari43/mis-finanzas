package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.domain.AccountAudit;
import com.misfinanzas.expensetracker.domain.AuditAction;
import com.misfinanzas.expensetracker.repository.AccountAuditRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class AccountAuditRecorderTest {

    private static final Instant NOW = Instant.parse("2026-10-10T08:30:00Z");

    private final AccountAuditRepository audit = mock(AccountAuditRepository.class);
    private final AccountAuditRecorder recorder = new AccountAuditRecorder(audit, Clock.fixed(NOW, ZoneOffset.UTC));

    private AccountAudit saved() {
        ArgumentCaptor<AccountAudit> captor = ArgumentCaptor.forClass(AccountAudit.class);
        verify(audit).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void recordsActorTargetActionDetailAndTheClockInstant() {
        recorder.record(7L, 8L, AuditAction.INVITATION_USED, "  Ana ");

        AccountAudit entry = saved();
        assertThat(entry.getActorUserId()).isEqualTo(7L);
        assertThat(entry.getTargetUserId()).isEqualTo(8L);
        assertThat(entry.getAction()).isEqualTo(AuditAction.INVITATION_USED);
        assertThat(entry.getDetail()).isEqualTo("Ana");
        assertThat(entry.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void anAnonymousEventHasNoActor() {
        recorder.record(null, null, AuditAction.REQUEST_RECEIVED, "Lucía");

        assertThat(saved().getActorUserId()).isNull();
    }

    @Test
    void aBlankDetailIsStoredAsNone() {
        recorder.record(7L, null, AuditAction.INVITATION_ISSUED, "   ");

        assertThat(saved().getDetail()).isNull();
    }

    @Test
    void aLongDetailIsCutToTheColumnWidth() {
        recorder.record(7L, null, AuditAction.INVITATION_ISSUED, "x".repeat(500));

        assertThat(saved().getDetail()).hasSize(AccountAudit.MAX_DETAIL_LENGTH);
    }

    @Test
    void theShareDetailRoundTripsChannelAndNote() {
        String detail = AccountAuditRecorder.shareDetail("WHATSAPP", "Ana: la prima");

        assertThat(detail).isEqualTo("WHATSAPP: Ana: la prima");
        assertThat(AccountAuditRecorder.shareChannel(detail)).isEqualTo("WHATSAPP");
        assertThat(AccountAuditRecorder.shareLabel(detail)).isEqualTo("Ana: la prima");
    }

    @Test
    void aShareWithoutANoteIsJustTheChannel() {
        String detail = AccountAuditRecorder.shareDetail("EMAIL", null);

        assertThat(detail).isEqualTo("EMAIL");
        assertThat(AccountAuditRecorder.shareChannel(detail)).isEqualTo("EMAIL");
        assertThat(AccountAuditRecorder.shareLabel(detail)).isNull();
        assertThat(AccountAuditRecorder.shareChannel(null)).isNull();
        assertThat(AccountAuditRecorder.shareLabel(null)).isNull();
        verify(audit, org.mockito.Mockito.never()).save(any());
    }
}
