package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminResetNoticeServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-10T10:00:00Z");
    private static final Duration WINDOW = Duration.ofDays(30);

    @Mock
    private UserRepository users;

    private AdminResetNoticeService service() {
        return new AdminResetNoticeService(users, Clock.fixed(NOW, ZoneOffset.UTC), WINDOW);
    }

    @Test
    void aRecentAdminResetIsReportedWithItsDate() {
        when(users.findPasswordResetByAdminAtById(7L)).thenReturn(Optional.of(NOW.minus(Duration.ofDays(3))));

        assertThat(service().noticeFor(7L)).contains(LocalDate.of(2026, 10, 7));
    }

    @Test
    void aResetJustInsideTheWindowIsStillReported() {
        when(users.findPasswordResetByAdminAtById(7L))
                .thenReturn(Optional.of(NOW.minus(WINDOW).plusSeconds(1)));

        assertThat(service().noticeFor(7L)).isPresent();
    }

    @Test
    void aResetOlderThanTheWindowIsNotReported() {
        when(users.findPasswordResetByAdminAtById(7L)).thenReturn(Optional.of(NOW.minus(WINDOW).minusSeconds(1)));

        assertThat(service().noticeFor(7L)).isEmpty();
    }

    @Test
    void anAccountNeverResetByAnAdminHasNoNotice() {
        when(users.findPasswordResetByAdminAtById(7L)).thenReturn(Optional.empty());

        assertThat(service().noticeFor(7L)).isEmpty();
    }

    @Test
    void theDateIsTheLocalDayOfTheClockZone() {
        when(users.findPasswordResetByAdminAtById(7L)).thenReturn(Optional.of(Instant.parse("2026-10-09T23:30:00Z")));
        AdminResetNoticeService madrid = new AdminResetNoticeService(users,
                Clock.fixed(NOW, java.time.ZoneId.of("Europe/Madrid")), WINDOW);

        assertThat(madrid.noticeFor(7L)).contains(LocalDate.of(2026, 10, 10));
    }
}
