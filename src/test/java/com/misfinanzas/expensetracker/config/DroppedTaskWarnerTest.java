package com.misfinanzas.expensetracker.config;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class DroppedTaskWarnerTest {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-10-26T10:00:00Z"));
    private final Clock clock = new Clock() {
        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    };
    private final List<String> warnings = new ArrayList<>();
    private final DroppedTaskWarner warner = new DroppedTaskWarner(clock, warnings::add);

    @Test
    void theTaskIsDroppedNotRun() {
        AtomicBoolean ran = new AtomicBoolean();

        warner.rejectedExecution(() -> ran.set(true), null);

        assertThat(ran).isFalse();
    }

    @Test
    void aFloodLogsOncePerMinuteWithTheDroppedCountAndNothingElse() {
        for (int i = 0; i < 100; i++) {
            warner.rejectedExecution(() -> { }, null);
        }
        assertThat(warnings).hasSize(1);
        assertThat(warnings.get(0)).contains("1 ").contains("email task(s) dropped").doesNotContain("password");

        now.set(now.get().plus(Duration.ofSeconds(59)));
        warner.rejectedExecution(() -> { }, null);
        assertThat(warnings).hasSize(1);

        now.set(now.get().plus(Duration.ofSeconds(2)));
        warner.rejectedExecution(() -> { }, null);
        assertThat(warnings).hasSize(2);
        assertThat(warnings.get(1)).contains("101 ").contains("dropped"); // 99 + 1 + this one
    }

    @Test
    void theMessageCarriesNoTaskDetails() {
        warner.rejectedExecution(() -> { }, null);

        assertThat(warnings.get(0)).doesNotContain("@").doesNotContain("token").doesNotContain("http");
    }
}
