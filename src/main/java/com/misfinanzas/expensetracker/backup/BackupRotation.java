package com.misfinanzas.expensetracker.backup;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Keeps the newest {@code keep} backups ({@code expenses-yyyyMMdd-HHmm.zip})
 * in a directory and deletes the older ones. The timestamp in the name sorts
 * lexicographically, so file times are never consulted. Any other file is
 * left alone.
 */
public class BackupRotation {

    static final Pattern BACKUP_NAME = Pattern.compile("expenses-\\d{8}-\\d{4}\\.zip");

    private final int keep;

    public BackupRotation(int keep) {
        if (keep < 1) {
            throw new IllegalArgumentException("keep must be at least 1, was " + keep);
        }
        this.keep = keep;
    }

    /** Deletes all but the newest {@code keep} backups and returns the deleted paths. */
    public List<Path> rotate(Path directory) {
        try (Stream<Path> files = Files.list(directory)) {
            List<Path> backups = files
                    .filter(Files::isRegularFile)
                    .filter(p -> BACKUP_NAME.matcher(p.getFileName().toString()).matches())
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .toList();
            List<Path> expired = backups.stream().skip(keep).toList();
            for (Path path : expired) {
                Files.deleteIfExists(path);
            }
            return expired;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not rotate backups", e);
        }
    }
}
