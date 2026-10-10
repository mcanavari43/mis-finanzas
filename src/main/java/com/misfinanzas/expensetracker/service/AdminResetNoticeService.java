package com.misfinanzas.expensetracker.service;

import com.misfinanzas.expensetracker.repository.UserRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Tells a user that their password was reset through a link an administrator issued (decision #119).
 * The notice stays visible for a short window after the reset (or until the user changes their own password) and is not dismissable on purpose: whoever
 * redeemed the link knows the new password and could sign in as the user and dismiss it, which would
 * defeat the transparency this notice exists for. It is read per user id only.
 */
public class AdminResetNoticeService {

    private final UserRepository users;
    private final Clock clock;
    private final Duration window;

    public AdminResetNoticeService(UserRepository users, Clock clock, Duration window) {
        this.users = users;
        this.clock = clock;
        this.window = window;
    }

    /** The moment (in the application's zone) the account's password was reset by admin link, while the notice is due. */
    public Optional<LocalDateTime> noticeFor(long userId) {
        Instant earliest = clock.instant().minus(window);
        return users.findPasswordResetByAdminAtById(userId)
                .filter(at -> at.isAfter(earliest))
                .map(at -> LocalDateTime.ofInstant(at, clock.getZone()));
    }
}
