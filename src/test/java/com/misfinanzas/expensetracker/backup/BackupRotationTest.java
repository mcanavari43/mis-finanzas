package com.misfinanzas.expensetracker.backup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BackupRotationTest {

    @TempDir
    Path dir;

    @Test
    void keepsTheNewestBackups_andDeletesTheOlderOnes() throws IOException {
        // 16 daily backups, 2026-10-01 .. 2026-10-16, created out of order.
        List<String> names = IntStream.rangeClosed(1, 16)
                .mapToObj(day -> "expenses-202610%02d-0330.zip".formatted(day))
                .toList();
        for (int i = names.size() - 1; i >= 0; i--) {
            Files.writeString(dir.resolve(names.get(i)), "zip");
        }

        List<Path> deleted = new BackupRotation(14).rotate(dir);

        assertThat(deleted).extracting(p -> p.getFileName().toString())
                .containsExactlyInAnyOrder("expenses-20261001-0330.zip", "expenses-20261002-0330.zip");
        assertThat(fileNames()).hasSize(14)
                .contains("expenses-20261003-0330.zip", "expenses-20261016-0330.zip");
    }

    @Test
    void ordersByTheTimestampInTheName_includingTheTime() throws IOException {
        Files.writeString(dir.resolve("expenses-20261008-0330.zip"), "zip");
        Files.writeString(dir.resolve("expenses-20261008-2359.zip"), "zip");
        Files.writeString(dir.resolve("expenses-20261007-2359.zip"), "zip");

        new BackupRotation(2).rotate(dir);

        assertThat(fileNames()).containsExactlyInAnyOrder("expenses-20261008-0330.zip", "expenses-20261008-2359.zip");
    }

    @Test
    void neverTouchesFilesThatAreNotBackups() throws IOException {
        Files.writeString(dir.resolve("expenses-20261001-0330.zip"), "zip");
        Files.writeString(dir.resolve("expenses-20261002-0330.zip"), "zip");
        Files.writeString(dir.resolve("notes.txt"), "keep me");
        Files.writeString(dir.resolve("expenses-manual.zip"), "keep me");
        Files.writeString(dir.resolve("expenses-20261001-0330.zip.part"), "keep me");

        new BackupRotation(1).rotate(dir);

        assertThat(fileNames()).containsExactlyInAnyOrder(
                "expenses-20261002-0330.zip", "notes.txt", "expenses-manual.zip", "expenses-20261001-0330.zip.part");
    }

    @Test
    void doesNothing_whenThereAreAtMostKeepBackups() throws IOException {
        Files.writeString(dir.resolve("expenses-20261001-0330.zip"), "zip");

        assertThat(new BackupRotation(14).rotate(dir)).isEmpty();
        assertThat(fileNames()).containsExactly("expenses-20261001-0330.zip");
    }

    @Test
    void rejectsANonPositiveKeepCount() {
        assertThatThrownBy(() -> new BackupRotation(0)).isInstanceOf(IllegalArgumentException.class);
    }

    private List<String> fileNames() throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(p -> p.getFileName().toString()).toList();
        }
    }
}
