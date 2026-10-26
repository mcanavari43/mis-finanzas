package com.misfinanzas.expensetracker.config;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.Consumer;

/**
 * Rejection handler of the password-reset mail pool: the task is dropped (the queue is full), and a warning with the
 * number dropped since the last one is written at most once a minute, so a flood cannot flood the log. The message
 * says nothing about the task: it may concern an address and carries a reset link.
 */
class DroppedTaskWarner implements RejectedExecutionHandler {

    static final Duration EVERY = Duration.ofMinutes(1);

    private final Clock clock;
    private final Consumer<String> warn;
    private long dropped;
    private Instant lastWarning;

    DroppedTaskWarner(Clock clock, Consumer<String> warn) {
        this.clock = clock;
        this.warn = warn;
    }

    @Override
    public synchronized void rejectedExecution(Runnable task, ThreadPoolExecutor executor) {
        dropped++;
        Instant now = clock.instant();
        if (lastWarning == null || !now.isBefore(lastWarning.plus(EVERY))) {
            warn.accept(dropped + " password reset email task(s) dropped because the queue is full");
            lastWarning = now;
            dropped = 0;
        }
    }
}
