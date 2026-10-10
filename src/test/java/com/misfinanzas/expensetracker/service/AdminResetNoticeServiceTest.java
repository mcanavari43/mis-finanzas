package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminResetNoticeServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-10T10:00:00Z");
    private static final Duration WINDOW = Duration.ofHours(2);

    @Mock
    private UserRepository users;

    private AdminResetNoticeService service() {
        return new AdminResetNoticeService(users, Clock.fixed(NOW, ZoneOffset.UTC), WINDOW);
    }

    @Test
    void aRecentAdminResetIsReportedWithItsDateAndTime() {
        when(users.findPasswordResetByAdminAtById(7L)).thenReturn(Optional.of(NOW.minus(Duration.ofMinutes(90))));

        assertThat(service().noticeFor(7L)).contains(LocalDateTime.of(2026, 10, 10, 8, 30));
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
    void theTimeIsTheLocalTimeOfTheClockZone() {
        when(users.findPasswordResetByAdminAtById(7L)).thenReturn(Optional.of(Instant.parse("2026-10-10T09:30:00Z")));
        AdminResetNoticeService madrid = new AdminResetNoticeService(users,
                Clock.fixed(NOW, java.time.ZoneId.of("Europe/Madrid")), WINDOW);

        assertThat(madrid.noticeFor(7L)).contains(LocalDateTime.of(2026, 10, 10, 11, 30));
    }
}
