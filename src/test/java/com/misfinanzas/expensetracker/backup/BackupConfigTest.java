package com.misfinanzas.expensetracker.backup;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** The backup job exists, and is scheduled, only when app.backup.enabled=true. */
class BackupConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
            .withBean(Clock.class, Clock::systemUTC)
            .withUserConfiguration(BackupConfig.class);

    @Test
    void isOff_byDefault() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(H2BackupJob.class);
            assertThat(context).doesNotHaveBean(ScheduledTaskHolder.class);
        });
    }

    @Test
    void isOff_whenExplicitlyDisabled() {
        runner.withPropertyValues("app.backup.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(H2BackupJob.class));
    }

    @Test
    void isScheduledAt0330Madrid_whenEnabled() {
        runner.withPropertyValues("app.backup.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(H2BackupJob.class);
            assertThat(cronExpressions(context.getBean(ScheduledTaskHolder.class))).containsExactly("0 30 3 * * *");
        });
    }

    @Test
    void takesTheCronFromAProperty() {
        runner.withPropertyValues("app.backup.enabled=true", "app.backup.cron=0 15 2 * * *").run(context ->
                assertThat(cronExpressions(context.getBean(ScheduledTaskHolder.class))).containsExactly("0 15 2 * * *"));
    }

    private static java.util.List<String> cronExpressions(ScheduledTaskHolder holder) {
        return holder.getScheduledTasks().stream()
                .map(scheduled -> scheduled.getTask())
                .filter(CronTask.class::isInstance)
                .map(task -> ((CronTask) task).getExpression())
                .toList();
    }
}
