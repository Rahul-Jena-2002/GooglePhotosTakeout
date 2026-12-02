package com.takeoutfix.shared.history;

import com.takeoutfix.restore.infrastructure.RestorationCheckpoint;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Lazily parses per-file outcomes from restoration logs and tracks unfinished checkpoints
 * so Operations can render a fast 3-column Results Explorer and resume interrupted runs.
 */
public final class RunResultsParser {

    public enum Outcome { COMPLETED, NO_METADATA, ERROR }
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
    private static final Path CHECKPOINT_INDEX_FILE = Path.of(System.getProperty("user.home"), ".takeoutfix", "resumable_runs.json");

    private RunResultsParser() {}

    public static ParsedRunResults parseLog(Path logPath) throws IOException {
        if (logPath == null || !Files.isRegularFile(logPath)) {
            return new ParsedRunResults(List.of(), 0, 0, 0, Map.of());
        }
        Path outputRoot = logPath.getParent();
        List<String> lines = Files.readAllLines(logPath, StandardCharsets.UTF_8);
        List<RunFileEntry> entries = new ArrayList<>();
        Map<String, Integer> folderCounts = new LinkedHashMap<>();
        int completed = 0, noMeta = 0, errors = 0;

        for (String raw : lines) {
            String line = raw == null ? "" : raw.trim();
            if (line.isEmpty()) continue;

            if (line.contains("[SUCCESS] Restored ")) {
                String payload = afterTag(line, "[SUCCESS] Restored ");
                String[] parts = payload.split(" -> ", 2);
                String src = parts[0].trim();
                String dst = parts.length > 1 ? parts[1].trim() : "";
                addEntry(entries, folderCounts, outputRoot, src, dst, Outcome.COMPLETED, "EXIF/JSON metadata restored");
                completed++;
            } else if (line.contains("[FILENAME DATE] ")) {
                String payload = afterTag(line, "[FILENAME DATE] ");
                String[] parts = payload.split(" -> ");
                String src = parts[0].trim();
                String dst = parts.length > 2 ? parts[2].trim() : "";
                addEntry(entries, folderCounts, outputRoot, src, dst, Outcome.COMPLETED, parts.length > 1 ? parts[1].trim() : "Filename date restored");
                completed++;
            } else if (line.contains("[FILE DATE] ")) {
                String payload = afterTag(line, "[FILE DATE] ");
                String[] parts = payload.split(" -> ", 2);
                addEntry(entries, folderCounts, outputRoot, parts[0].trim(), "", Outcome.COMPLETED, "Embedded file date restored");
                completed++;
            } else if (line.contains("[ESTIMATED META] ")) {
                String payload = afterTag(line, "[ESTIMATED META] ");
                String[] parts = payload.split(" -> ", 2);
                addEntry(entries, folderCounts, outputRoot, parts[0].trim(), "", Outcome.NO_METADATA, "Estimated from adjacent media");
                noMeta++;
            } else if (line.contains("[NO META] ")) {
                String payload = afterTag(line, "[NO META] ");
                String[] parts = payload.split(" -> ", 2);
                addEntry(entries, folderCounts, outputRoot, parts[0].trim(), "metadata_not_found/" + leafName(parts[0].trim()), Outcome.NO_METADATA, "No JSON sidecar found");
                noMeta++;
            } else if (line.contains("[ERROR] ") && !line.contains("Fatal error:")) {
                String payload = afterTag(line, "[ERROR] ");
                String[] parts = payload.split(" -> ", 2);
                String src = parts[0].trim();
                addEntry(entries, folderCounts, outputRoot, src, "", Outcome.ERROR, parts.length > 1 ? parts[1].trim() : payload);
                errors++;
            }
        }
        return new ParsedRunResults(List.copyOf(entries), completed, noMeta, errors, Map.copyOf(folderCounts));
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
        File resolved = null;
        if (outputRoot != null && !dstRel.isBlank()) {
            Path candidate = outputRoot.resolve(dstRel.replace('/', File.separatorChar));
            if (Files.isRegularFile(candidate)) resolved = candidate.toFile();
        }
        folderCounts.merge(folder, 1, Integer::sum);
        entries.add(new RunFileEntry(name, folder, normalizedSrc, dstRel, outcome, kind, detail, resolved));
    }

    private static String afterTag(String line, String tag) {
        int idx = line.indexOf(tag);
        return idx >= 0 ? line.substring(idx + tag.length()) : line;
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
        if (sourcePath == null || sourcePath.isBlank() || outputPath == null || outputPath.isBlank()) return;
        List<ResumableRun> runs = new ArrayList<>(loadAllIndexedRuns());
        runs.removeIf(r -> r.outputPath().equalsIgnoreCase(outputPath));
        runs.add(0, new ResumableRun(sourcePath, outputPath, System.currentTimeMillis()));
        saveResumableRuns(runs);
    }

    public static synchronized void clearResumableRun(String outputPath) {
        if (outputPath == null || outputPath.isBlank()) return;
        List<ResumableRun> runs = new ArrayList<>(loadAllIndexedRuns());
        runs.removeIf(r -> r.outputPath().equalsIgnoreCase(outputPath));
        saveResumableRuns(runs);
    }

    public static synchronized List<ResumableRun> listActiveResumableRuns() {
        List<ResumableRun> valid = new ArrayList<>();
        boolean dirty = false;
        for (ResumableRun r : loadAllIndexedRuns()) {
            Path cp = Path.of(r.outputPath(), RestorationCheckpoint.CHECKPOINT_FILENAME);
            Path nestedCp = Path.of(r.outputPath(), "TakeoutFix Restored", RestorationCheckpoint.CHECKPOINT_FILENAME);
            if (Files.isRegularFile(cp) || Files.isRegularFile(nestedCp)) {
                valid.add(r);
            } else {
                dirty = true;
            }
        }
        if (dirty) saveResumableRuns(valid);
        return List.copyOf(valid);
    }

    private static List<ResumableRun> loadAllIndexedRuns() {
        if (!Files.isRegularFile(CHECKPOINT_INDEX_FILE)) return List.of();
        try {
            JSONArray arr = new JSONArray(Files.readString(CHECKPOINT_INDEX_FILE, StandardCharsets.UTF_8));
            List<ResumableRun> list = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                list.add(new ResumableRun(
                        o.optString("sourcePath", ""),
                        o.optString("outputPath", ""),
                        o.optLong("updatedAtMs", 0L)
                ));
            }
            return list;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static void saveResumableRuns(List<ResumableRun> runs) {
        try {
            if (CHECKPOINT_INDEX_FILE.getParent() != null) Files.createDirectories(CHECKPOINT_INDEX_FILE.getParent());
            JSONArray arr = new JSONArray();
            for (ResumableRun r : runs) {
                arr.put(new JSONObject()
                        .put("sourcePath", r.sourcePath())
                        .put("outputPath", r.outputPath())
                        .put("updatedAtMs", r.updatedAtMs()));
            }
            Files.writeString(CHECKPOINT_INDEX_FILE, arr.toString(2), StandardCharsets.UTF_8);
        } catch (IOException ignored) {}
    }
}
