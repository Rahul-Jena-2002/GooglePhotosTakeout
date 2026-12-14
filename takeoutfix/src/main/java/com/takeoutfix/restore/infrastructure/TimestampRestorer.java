package com.takeoutfix.restore.infrastructure;

import org.springframework.stereotype.Component;

import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;

/**
 * Responsible for parsing metadata from JSON files and applying
 * the correct timestamps to the filesystem.
 */
@Component
public class TimestampRestorer {

    /**
     * Reads JSON, determines the best "Date Taken", and applies it to the file.
     *
     * @param mediaToModify The file to update.
     * @param json The metadata JSON file.
     * @param takeoutRef Optional takeout request date to filter out export-time timestamps.
     * @return The timestamp that was applied.
     * @throws IOException If reading the JSON fails.
     */
    public Instant restoreFromJson(File mediaToModify, File json, Optional<Instant> takeoutRef) throws IOException {
        Instant dateTaken = parseInstantFromJson(json, takeoutRef);
        applyFileTimes(mediaToModify.toPath(), dateTaken);

        return dateTaken;
    }

    /**
     * Extracts the target timestamp from the JSON without modifying any file.
     */
    public Instant parseInstantFromJson(File json, Optional<Instant> takeoutRef) throws IOException {
        return TakeoutSidecar.read(json.toPath(), takeoutRef).timestamp()
                .orElseThrow(() -> new IOException("No usable timestamp in metadata."));
    }

    public void applyInstant(File file, Instant when) throws IOException {
        applyFileTimes(file.toPath(), when);
    }

    boolean canStoreFileTimestamp(File file, Instant when) throws IOException {
        int year = when.atZone(ZoneId.systemDefault()).getYear();
        if (year >= 1980 && year <= 2107) return true;
        String fileSystem = Files.getFileStore(file.toPath()).type();
        return !fileSystem.equalsIgnoreCase("exFAT");
    }

    public Optional<Instant> parseJsonTimestamp(File json, Optional<Instant> takeoutRef) {
        try {
            return Optional.of(parseInstantFromJson(json, takeoutRef));
        } catch (IOException | RuntimeException unreadable) {
            return Optional.empty();
        }
    }

    private void applyFileTimes(Path path, Instant when) throws IOException {
        FileTime ft = FileTime.from(when);

        Files.setLastModifiedTime(path, ft);

        try {
            DosFileAttributeView dos = Files.getFileAttributeView(path, DosFileAttributeView.class);
            if (dos != null) {
                dos.setTimes(ft, ft, ft);
                return;
            }
        } catch (Exception ignored) {}

        try {
            BasicFileAttributeView basic = Files.getFileAttributeView(path, BasicFileAttributeView.class);
            if (basic != null) basic.setTimes(ft, ft, ft);
        } catch (Exception ignored) {}
    }
}
