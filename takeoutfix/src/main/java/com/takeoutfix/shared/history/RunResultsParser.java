package com.takeoutfix.shared.history;

import com.takeoutfix.restore.infrastructure.RestorationCheckpoint;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Lazily parses per-file outcomes from restoration logs and tracks unfinished checkpoints
 * so Operations can render a fast 3-column Results Explorer and resume interrupted runs.
 */
public final class RunResultsParser {

    public enum Outcome { COMPLETED, NEEDS_REVIEW, NO_METADATA, ERROR }
    public enum MediaKind { IMAGE, VIDEO, OTHER }

    public record RunFileEntry(
            String fileName,
            String sourceFolder,
            String sourceRelative,
            String destRelative,
            Outcome outcome,
            MediaKind mediaKind,
            String detail,
            File resolvedOutputFile
    ) {}

    public record ParsedRunResults(
            List<RunFileEntry> entries,
            int completedCount,
            int reviewCount,
            int noMetadataCount,
            int errorCount,
            Map<String, Integer> folderCounts
    ) {}

    public record ResumableRun(
            String sourcePath,
            String outputPath,
            long updatedAtMs
    ) {}

    private static final Set<String> VIDEO_EXTS = Set.of(".mp4", ".mov", ".m4v", ".avi", ".mkv", ".3gp", ".webm");
    private static final Set<String> IMAGE_EXTS = Set.of(".jpg", ".jpeg", ".png", ".heic", ".heif", ".webp", ".gif", ".tif", ".tiff", ".dng", ".raw");

    private RunResultsParser() {}

    // Disk logs include a date. JavaFX exports use just the time. Older reports omit both.
    private static final Pattern TIMESTAMP = Pattern.compile("^\\[(?:\\d{4}-\\d{2}-\\d{2} )?\\d{2}:\\d{2}:\\d{2}] ");

    private static String eventBody(String line) {
        String event = TIMESTAMP.matcher(line).replaceFirst("");
        if (event.startsWith("[SUCCESS] [SUCCESS] ") || event.startsWith("[SUCCESS] [FILENAME DATE] ")) {
            return event.substring("[SUCCESS] ".length());
        }
        if (event.startsWith("[WARN] [")) return event.substring("[WARN] ".length());
        if (event.startsWith("[ERROR] [ERROR] ")) return event.substring("[ERROR] ".length());
        if (event.startsWith("[ERROR] [ZIP WRITE] ")) return "[ERROR] " + event.substring("[ERROR] [ZIP WRITE] ".length());
        return event;
    }

    public static ParsedRunResults parseLog(Path logPath) throws IOException {
        if (logPath == null || !Files.isRegularFile(logPath)) {
            return new ParsedRunResults(List.of(), 0, 0, 0, 0, Map.of());
        }
        Path outputRoot = logPath.toAbsolutePath().getParent().toRealPath();
        List<RunFileEntry> entries = new ArrayList<>();
        Map<String, Integer> folderCounts = new LinkedHashMap<>();
        int completed = 0, reviews = 0, noMeta = 0, errors = 0;

        try (BufferedReader reader = Files.newBufferedReader(logPath, StandardCharsets.UTF_8)) {
            String raw;
            while ((raw = reader.readLine()) != null) {
                String line = eventBody(raw.trim());
                if (line.isEmpty()) continue;

                if (line.startsWith("[SUCCESS] Restored ")) {
                    String payload = afterTag(line, "[SUCCESS] Restored ");
                    String[] parts = payload.split(" -> ", 2);
                    String src = parts[0].trim();
                    String dst = parts.length > 1 ? parts[1].trim() : "";
                    addEntry(entries, folderCounts, outputRoot, src, dst, Outcome.COMPLETED, "EXIF/JSON metadata restored");
                    completed++;
                } else if (line.startsWith("[DATE REVIEW] ") || line.startsWith("[CREATION FALLBACK] ")) {
                    boolean fallback = line.startsWith("[CREATION FALLBACK] ");
                    String[] parts = afterTag(line, fallback ? "[CREATION FALLBACK] " : "[DATE REVIEW] ").split(" -> ", 2);
                    addEntry(entries, folderCounts, outputRoot, parts[0].trim(), parts.length > 1 ? parts[1].trim() : "",
                            Outcome.NEEDS_REVIEW, fallback
                                    ? "The original date was in 1970. Used the Google Photos creation date as an estimate."
                                    : "Kept the 1970 date from Google Takeout. Check whether it’s correct.");
                    reviews++;
                } else if (line.startsWith("[FILENAME DATE] ")) {
                    String payload = afterTag(line, "[FILENAME DATE] ");
                    String[] parts = payload.split(" -> ");
                    String src = parts[0].trim();
                    String dst = parts.length > 2 ? parts[2].trim() : "";
                    addEntry(entries, folderCounts, outputRoot, src, dst, Outcome.COMPLETED, parts.length > 1 ? parts[1].trim() : "Filename date restored");
                    completed++;
                } else if (line.startsWith("[FILE DATE] ")) {
                    // This warning precedes the actual outcome for the same file.
                    if (line.endsWith("The exFAT destination cannot store this date as a filesystem timestamp.")) continue;
                    String payload = afterTag(line, "[FILE DATE] ");
                    String[] parts = payload.split(" -> ", 2);
                    addEntry(entries, folderCounts, outputRoot, parts[0].trim(), "", Outcome.COMPLETED, "Embedded file date restored");
                    completed++;
                } else if (line.startsWith("[ESTIMATED META] ")) {
                    String payload = afterTag(line, "[ESTIMATED META] ");
                    String[] parts = payload.split(" -> ", 2);
                    addEntry(entries, folderCounts, outputRoot, parts[0].trim(), "", Outcome.NO_METADATA, "Estimated from adjacent media");
                    noMeta++;
                } else if (line.startsWith("[NO META] ")) {
                    String payload = afterTag(line, "[NO META] ");
                    String[] parts = payload.split(" -> ", 2);
                    addEntry(entries, folderCounts, outputRoot, parts[0].trim(), "metadata_not_found/" + leafName(parts[0].trim()), Outcome.NO_METADATA, "No JSON sidecar found");
                    noMeta++;
                } else if (line.startsWith("[ERROR] ") && !line.startsWith("[ERROR] Fatal error:")) {
                    String payload = afterTag(line, "[ERROR] ");
                    String[] parts = payload.split(" -> ", 2);
                    String src = parts[0].trim();
                    addEntry(entries, folderCounts, outputRoot, src, "", Outcome.ERROR, parts.length > 1 ? parts[1].trim() : payload);
                    errors++;
                }
            }
        }
        return new ParsedRunResults(List.copyOf(entries), completed, reviews, noMeta, errors, Map.copyOf(folderCounts));
    }

    private static void addEntry(
            List<RunFileEntry> entries,
            Map<String, Integer> folderCounts,
            Path outputRoot,
            String srcRel,
            String dstRel,
            Outcome outcome,
            String detail
    ) {
        String normalizedSrc = srcRel.replace('\\', '/');
        String folder = normalizedSrc.contains("/") ? normalizedSrc.substring(0, normalizedSrc.lastIndexOf('/')) : "Root";
        String name = leafName(normalizedSrc);
        MediaKind kind = classifyMedia(name);
        File resolved = resolveReportedOutput(outputRoot, dstRel);
        folderCounts.merge(folder, 1, Integer::sum);
        entries.add(new RunFileEntry(name, folder, normalizedSrc, dstRel, outcome, kind, detail, resolved));
    }

    private static File resolveReportedOutput(Path root, String destination) {
        if (destination.isBlank()) return null;
        try {
            Path relative = Path.of(destination).normalize();
            if (relative.getRoot() != null || relative.startsWith("..")) return null;
            Path candidate = root.resolve(relative);
            if (!Files.isRegularFile(candidate)) {
                // Older reports used either the chosen destination or its TakeoutFix Restore subfolder as the base.
                Path parent = root.getParent();
                if (parent == null || parent.getFileName() == null
                        || !parent.getFileName().toString().equalsIgnoreCase("TakeoutFix Restore")) return null;
                Path prefix = parent.getFileName().resolve(root.getFileName());
                if (!relative.startsWith(prefix)) prefix = root.getFileName();
                if (!relative.startsWith(prefix) || relative.getNameCount() <= prefix.getNameCount()) return null;
                candidate = root.resolve(prefix.relativize(relative));
                if (!Files.isRegularFile(candidate)) return null;
            }
            Path resolved = candidate.toRealPath();
            return resolved.startsWith(root) ? resolved.toFile() : null;
        } catch (IOException | InvalidPathException unavailable) {
            return null;
        }
    }

    private static String afterTag(String line, String tag) {
        return line.substring(tag.length());
    }

    private static String leafName(String path) {
        String p = path.replace('\\', '/');
        int slash = p.lastIndexOf('/');
        return slash >= 0 ? p.substring(slash + 1) : p;
    }

    public static MediaKind classifyMedia(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        String ext = dot >= 0 ? lower.substring(dot) : "";
        if (IMAGE_EXTS.contains(ext)) return MediaKind.IMAGE;
        if (VIDEO_EXTS.contains(ext)) return MediaKind.VIDEO;
        return MediaKind.OTHER;
    }

    public static synchronized void recordResumableRun(String sourcePath, String outputPath) {
        recordResumableRun(com.takeoutfix.auth.UserController.activityDirectory().resolve("resumable_runs.json"), sourcePath, outputPath);
    }

    public static synchronized void recordResumableRun(Path indexFile, String sourcePath, String outputPath) {
        if (sourcePath == null || sourcePath.isBlank() || outputPath == null || outputPath.isBlank()) return;
        updateIndex(indexFile, sourcePath, outputPath);
    }

    public static synchronized void clearResumableRun(String outputPath) {
        clearResumableRun(com.takeoutfix.auth.UserController.activityDirectory().resolve("resumable_runs.json"), outputPath);
    }

    public static synchronized void clearResumableRun(Path indexFile, String outputPath) {
        if (outputPath == null || outputPath.isBlank()) return;
        updateIndex(indexFile, null, outputPath);
    }

    public static synchronized List<ResumableRun> listActiveResumableRuns() {
        return listActiveResumableRuns(com.takeoutfix.auth.UserController.activityDirectory().resolve("resumable_runs.json"));
    }

    public static synchronized List<ResumableRun> listActiveResumableRuns(Path indexFile) {
        List<ResumableRun> valid = new ArrayList<>();
        // A missing checkpoint can mean a disconnected drive. Only explicit updates change the index.
        try {
            for (Object row : readIndex(indexFile)) {
                if (!(row instanceof JSONObject obj)) continue;
                try {
                    Path source = Path.of(obj.optString("sourcePath", ""));
                    Path output = Path.of(obj.optString("outputPath", ""));
                    if (!source.isAbsolute() || !output.isAbsolute()) continue;
                    if (hasCheckpoint(output) || hasCheckpoint(output.resolve("TakeoutFix Restored"))) {
                        valid.add(new ResumableRun(source.toString(), output.toString(), obj.optLong("updatedAtMs", 0L)));
                    }
                } catch (InvalidPathException malformed) {
                    // Skip this record without discarding the rest of the index.
                    continue;
                }
            }
        } catch (IOException | org.json.JSONException error) {
            System.err.println("Could not read saved restore sessions.");
        }
        return List.copyOf(valid);
    }

    private static boolean hasCheckpoint(Path folder) {
        return Files.isRegularFile(folder.resolve(RestorationCheckpoint.CHECKPOINT_FILENAME),
                java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    private static JSONArray readIndex(Path indexFile) throws IOException {
        if (Files.notExists(indexFile, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return new JSONArray();
        if (!Files.isRegularFile(indexFile, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid restore index.");
        }
        try (var input = Files.newInputStream(indexFile, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return new JSONArray(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static void updateIndex(Path indexFile, String sourcePath, String outputPath) {
        try {
            JSONArray existing = readIndex(indexFile);
            JSONArray updated = new JSONArray();
            if (sourcePath != null) {
                updated.put(new JSONObject().put("sourcePath", sourcePath).put("outputPath", outputPath)
                        .put("updatedAtMs", System.currentTimeMillis()));
            }
            for (Object row : existing) {
                if (row instanceof JSONObject obj && outputPath.equalsIgnoreCase(obj.optString("outputPath"))) continue;
                updated.put(row);
            }
            if (sourcePath == null && updated.length() == existing.length()) return;
            Path target = indexFile.toAbsolutePath();
            Files.createDirectories(target.getParent());
            OperationHistoryService.writeHistoryFile(target, updated);
        } catch (IOException | org.json.JSONException error) {
            System.err.println("Could not update saved restore sessions.");
        }
    }
}
