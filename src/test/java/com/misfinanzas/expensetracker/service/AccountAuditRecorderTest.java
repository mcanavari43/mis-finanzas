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
        recorder.record(7L, 8L, AuditAction.INVITATION_USED, "  " + AccountAuditRecorder.invitationRef(42) + " ");

        AccountAudit entry = saved();
        assertThat(entry.getActorUserId()).isEqualTo(7L);
        assertThat(entry.getTargetUserId()).isEqualTo(8L);
        assertThat(entry.getAction()).isEqualTo(AuditAction.INVITATION_USED);
        assertThat(entry.getDetail()).isEqualTo("invitation:42");
        assertThat(entry.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void anAnonymousEventHasNoActor() {
        recorder.record(null, null, AuditAction.REQUEST_RECEIVED, AccountAuditRecorder.requestRef(3));

        assertThat(saved().getActorUserId()).isNull();
        assertThat(saved().getDetail()).isEqualTo("request:3");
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
    void aCharacterOutsideTheBasicPlaneIsNeverSplitAtTheCut() {
        // The emoji is two Java chars at indexes 199 and 200: a plain substring(0, 200) would keep a lone high
        // surrogate. The cut moves in front of the whole character instead.
        String emoji = new String(Character.toChars(0x1F600));
        String detail = "x".repeat(AccountAudit.MAX_DETAIL_LENGTH - 1) + emoji + "tail";

        assertThat(AccountAuditRecorder.clip(detail)).isEqualTo("x".repeat(AccountAudit.MAX_DETAIL_LENGTH - 1));
        // One char earlier the pair fits in front of the cut and is kept whole.
        String fits = "x".repeat(AccountAudit.MAX_DETAIL_LENGTH - 2) + emoji + "tail";
        assertThat(AccountAuditRecorder.clip(fits)).isEqualTo("x".repeat(AccountAudit.MAX_DETAIL_LENGTH - 2) + emoji);
        assertThat(Character.isHighSurrogate(AccountAuditRecorder.clip(detail)
                .charAt(AccountAuditRecorder.clip(detail).length() - 1))).isFalse();
    }

    @Test
    void referencesRoundTrip() {
        assertThat(AccountAuditRecorder.parse(AccountAuditRecorder.invitationRef(42)))
                .contains(new AccountAuditRecorder.Reference("invitation", 42, null));
        assertThat(AccountAuditRecorder.parse(AccountAuditRecorder.requestRef(7)))
                .contains(new AccountAuditRecorder.Reference("request", 7, null));
        assertThat(AccountAuditRecorder.parse(AccountAuditRecorder.sharedRef(42, "WHATSAPP")))
                .contains(new AccountAuditRecorder.Reference("invitation", 42, "WHATSAPP"));
    }

    @Test
    void anythingThatIsNotAReferenceParsesAsNone() {
        for (String detail : new String[] {null, "", "Ana", "WHATSAPP: Ana", "invitation:", "invitation:x",
                "request:1:WHATSAPP", "invitation:1:", "other:1", "invitation:1:A:B", "invitation:-1",
                "request:99999999999999999999"}) {
            assertThat(AccountAuditRecorder.parse(detail)).as(String.valueOf(detail)).isEmpty();
        }
    }
}
