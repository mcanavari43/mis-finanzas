package com.misfinanzas.expensetracker.backup;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the real H2 {@code BACKUP TO} statement against a file database in a temp dir. */
@ExtendWith(OutputCaptureExtension.class)
class H2BackupJobTest {

    // 01:30 UTC is 03:30 in Madrid (CEST, UTC+2) on this date.
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-10-08T01:30:00Z"), ZoneId.of("Europe/Madrid"));

    @TempDir
    Path temp;

    private SingleConnectionDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void openDatabase() {
        dataSource = new SingleConnectionDataSource("jdbc:h2:file:" + temp.resolve("db/expenses"), "sa", "", true);
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE t (id INT PRIMARY KEY, concept VARCHAR(50))");
        jdbc.update("INSERT INTO t VALUES (1, 'Mercadona')");
    }

    @AfterEach
    void closeDatabase() {
        jdbc.execute("SHUTDOWN");
        dataSource.destroy();
    }

    @Test
    void writesATimestampedZipOfTheDatabase() throws IOException {
        Path backups = temp.resolve("backups");

        Path written = new H2BackupJob(jdbc, backups, new BackupRotation(14), CLOCK).backup();

        assertThat(written).isEqualTo(backups.resolve("expenses-20261008-0330.zip"));
        assertThat(written).isRegularFile();
        try (ZipFile zip = new ZipFile(written.toFile())) {
            List<String> entries = zip.stream().map(ZipEntry::getName).toList();
            assertThat(entries).anyMatch(name -> name.endsWith("expenses.mv.db"));
        }
    }

    @Test
    void theBackupRestoresTheData() throws IOException {
        Path written = new H2BackupJob(jdbc, temp.resolve("backups"), new BackupRotation(14), CLOCK).backup();

        Path restored = temp.resolve("restored");
        Files.createDirectories(restored);
        try (ZipFile zip = new ZipFile(written.toFile())) {
            ZipEntry db = zip.stream().filter(e -> e.getName().endsWith(".mv.db")).findFirst().orElseThrow();
            Files.copy(zip.getInputStream(db), restored.resolve("expenses.mv.db"));
        }
        SingleConnectionDataSource copy = new SingleConnectionDataSource(
                "jdbc:h2:file:" + restored.resolve("expenses") + ";IFEXISTS=TRUE", "sa", "", true);
        try {
            assertThat(new JdbcTemplate(copy).queryForObject("SELECT concept FROM t WHERE id = 1", String.class))
                    .isEqualTo("Mercadona");
        } finally {
            new JdbcTemplate(copy).execute("SHUTDOWN");
            copy.destroy();
        }
    }

    @Test
    void createsTheBackupDirectory_evenWithAQuoteInItsPath() {
        Path backups = temp.resolve("it's backups");

        Path written = new H2BackupJob(jdbc, backups, new BackupRotation(14), CLOCK).backup();

        assertThat(written).isRegularFile();
    }

    @Test
    void rotatesAfterWriting_keepingTheNewest() throws IOException {
        Path backups = temp.resolve("backups");
        Files.createDirectories(backups);
        List<Path> old = new ArrayList<>();
        for (int day = 1; day <= 3; day++) {
            old.add(Files.writeString(backups.resolve("expenses-202610%02d-0330.zip".formatted(day)), "old"));
        }

        new H2BackupJob(jdbc, backups, new BackupRotation(2), CLOCK).backup();

        try (Stream<Path> files = Files.list(backups)) {
            assertThat(files.map(p -> p.getFileName().toString()))
                    .containsExactlyInAnyOrder("expenses-20261003-0330.zip", "expenses-20261008-0330.zip");
        }
    }

    @Test
    void logsOnlyTheFileName(CapturedOutput output) {
        Path backups = temp.resolve("backups");

        new H2BackupJob(jdbc, backups, new BackupRotation(14), CLOCK).backup();

        assertThat(output.getAll()).contains("expenses-20261008-0330.zip");
        assertThat(output.getAll()).doesNotContain(backups.toString());
    }
}
