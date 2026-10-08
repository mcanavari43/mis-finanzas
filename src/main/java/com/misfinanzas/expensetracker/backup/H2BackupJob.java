package com.misfinanzas.expensetracker.backup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Online backup of the embedded H2 file database with H2's own
 * {@code BACKUP TO}, which writes a consistent zip while the app keeps
 * running. One file per run ({@code expenses-yyyyMMdd-HHmm.zip}, in the
 * clock's zone), then the oldest are rotated away.
 *
 * <p>Wired only when {@code app.backup.enabled=true} (see {@link BackupConfig}).
 */
public class H2BackupJob {

    private static final Logger log = LoggerFactory.getLogger(H2BackupJob.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");

    private final JdbcTemplate jdbcTemplate;
    private final Path directory;
    private final BackupRotation rotation;
    private final Clock clock;

    public H2BackupJob(JdbcTemplate jdbcTemplate, Path directory, BackupRotation rotation, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.directory = directory;
        this.rotation = rotation;
        this.clock = clock;
    }

    @Scheduled(cron = "${app.backup.cron:0 30 3 * * *}", zone = "${app.backup.zone:Europe/Madrid}")
    public void scheduledBackup() {
        try {
            backup();
        } catch (RuntimeException e) {
            // Never log the path or SQL: only that it failed and why.
            log.error("Database backup failed: {}", e.getClass().getSimpleName());
        }
    }

    /** Writes one backup, rotates the old ones and returns the new file. */
    public Path backup() {
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not create the backup directory", e);
        }
        String fileName = "expenses-" + ZonedDateTime.now(clock).format(STAMP) + ".zip";
        Path target = directory.resolve(fileName).toAbsolutePath();
        // The path is built from configuration and the clock, never from user
        // input; quotes are still escaped for the SQL string literal.
        jdbcTemplate.execute("BACKUP TO '" + target.toString().replace("'", "''") + "'");
        List<Path> deleted = rotation.rotate(directory);
        log.info("Database backup written: {} ({} old backup(s) removed)", fileName, deleted.size());
        return target;
    }
}
