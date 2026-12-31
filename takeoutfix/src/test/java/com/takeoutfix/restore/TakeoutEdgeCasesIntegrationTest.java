package com.takeoutfix.restore;

import com.takeoutfix.restore.infrastructure.ExtractionService;
import com.takeoutfix.restore.infrastructure.FileOperationService;
import com.takeoutfix.restore.infrastructure.MediaScanner;
import com.takeoutfix.restore.infrastructure.MetadataMatcher;
import com.takeoutfix.restore.infrastructure.NativeExifToolEngine;
import com.takeoutfix.restore.infrastructure.TakeoutZipExtractor;
import com.takeoutfix.restore.infrastructure.TimestampRestorer;
import com.takeoutfix.shared.history.RunResultsParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TakeoutEdgeCasesIntegrationTest {
    private static final DateTimeFormatter EXIF_DATE =
            DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC);

    @Test
    void restoresCorpusAndVerifiesEmbeddedDates(@TempDir Path output) throws Exception {
        String corpusPath = System.getProperty("takeoutfix.test.corpus", "");
        if (!corpusPath.isBlank()) {
            verifyCorpus(Path.of(corpusPath).toRealPath(), output);
            return;
        }
        assumeTrue(System.getProperty("os.name").startsWith("Windows"), "Set takeoutfix.test.corpus to a local Takeout test folder");
        Path samples = Path.of("../webapp/public/samples");
        Path secondPart = output.resolve("sample-part-two.zip");
        try (var input = new java.util.zip.ZipInputStream(Files.newInputStream(samples.resolve("split-takeout-002.zip")));
             var filtered = new java.util.zip.ZipOutputStream(Files.newOutputStream(secondPart))) {
            java.util.zip.ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                if (entry.getName().equals("SAMPLE-CREDITS.txt")) continue;
                filtered.putNextEntry(new java.util.zip.ZipEntry(entry.getName()));
                input.transferTo(filtered);
                filtered.closeEntry();
            }
        }
        Path extracted = new TakeoutZipExtractor().extractAll(List.of(
                samples.resolve("split-takeout-001.zip").toFile(),
                secondPart.toFile()), ignored -> {});
        try {
            assertEquals(2, verifyCorpus(extracted.toRealPath(), output), "Both practice photos must have restored dates");
        } finally {
            TakeoutZipExtractor.deleteRecursively(extracted);
        }
    }

    @Test
    void reviews1970VideoWithAndWithoutCreationFallback(@TempDir Path temp) throws Exception {
        Path source = Files.createDirectory(temp.resolve("input"));
        Path video = source.resolve("sample.3gp.mp4");
        Path json = source.resolve("sample.3gp.mp4.supplemental-metadata.json");
        String sample = System.getenv("TAKEOUT_TEST_1970_MP4");
        if (sample != null) {
            Files.copy(Path.of(sample), video);
            System.out.println("Testing copied MP4, bytes: " + Files.size(video));
            Files.copy(Path.of(sample + ".supplemental-metadata.json"), json);
        } else {
            Process encoder;
            try {
                encoder = new ProcessBuilder("ffmpeg", "-nostdin", "-v", "error", "-f", "lavfi", "-i",
                        "color=blue:size=320x180", "-frames:v", "1", "-c:v", "mpeg4", video.toString()).start();
            } catch (java.io.IOException missing) {
                org.junit.jupiter.api.Assumptions.assumeTrue(false, "Requires FFmpeg or a test MP4");
                return;
            }
            try {
                assertTrue(encoder.waitFor(10, TimeUnit.SECONDS));
                assertEquals(0, encoder.exitValue());
            } finally {
                if (encoder.isAlive()) encoder.destroyForcibly();
            }
            Files.writeString(json, """
                    {"photoTakenTime":{"timestamp":"260216"},"creationTime":{"timestamp":"1701533422"}}
                    """);
        }
        var before = sourceHashes(source);
        var engine = new NativeExifToolEngine();
        try {
            for (boolean fallback : List.of(false, true)) {
                Path output = Files.createDirectory(temp.resolve(fallback ? "fallback" : "kept"));
                var service = new ExtractionService(engine) {};
                service.setRestorePolicies(ExtractionService.EditedPolicy.KEEP_BOTH, true, fallback);
                service.startExtraction(source.toString(), output.toString(), PowerManager.PostAction.KEEP_AWAKE_ONLY,
                        Optional.empty(), false, false, -1, 0, false, false).get(60, TimeUnit.SECONDS);
                assertEquals(1, service.getDateReviewCount());
                Path root = FileOperationService.resolveRestoreDirectory(source.toFile(), output.toFile()).toPath();
                try (var files = Files.list(root)) {
                    var report = RunResultsParser.parseLog(files.filter(f -> f.toString().endsWith(".log")).findFirst().orElseThrow());
                    assertEquals(1, report.entries().size());
                    assertEquals(1, report.reviewCount());
                    assertEquals(RunResultsParser.Outcome.NEEDS_REVIEW, report.entries().getFirst().outcome());
                    assertEquals(fallback, report.entries().getFirst().detail().contains("creation date"));
                }
                var tags = new org.json.JSONArray(String.join("\n", engine.executeWithOutput(List.of(
                        "-j", "-G1", "-a", "-s", "-time:all", root.resolve(video.getFileName()).toString())))).getJSONObject(0);
                String expected = fallback ? "2023:12:02 16:10:22" : "1970:01:04 00:16:56";
                for (String key : List.of("QuickTime:CreateDate", "QuickTime:ModifyDate", "Track1:TrackCreateDate",
                        "Track1:MediaCreateDate", "Track1:MediaModifyDate", "Track1:TrackModifyDate")) {
                    assertEquals(expected, tags.getString(key), key);
                }
                for (String key : List.of("Keys:CreationDate", "UserData:DateTimeOriginal", "XMP-exif:DateTimeOriginal",
                        "XMP-xmp:CreateDate", "XMP-xmp:ModifyDate")) {
                    assertEquals(expected + "Z", tags.getString(key).replace("+00:00", "Z"), key);
                }
                if (tags.has("Track2:MediaCreateDate")) {
                    for (String key : List.of("Track2:MediaCreateDate", "Track2:MediaModifyDate", "Track2:TrackCreateDate", "Track2:TrackModifyDate")) {
                        assertEquals(expected, tags.getString(key), key);
                    }
                }
                assertEquals(before, sourceHashes(source));
            }
        } finally {
            engine.cleanup();
        }
    }

    private int verifyCorpus(Path source, Path output) throws Exception {
        assertTrue(Files.isDirectory(source), "The selected corpus must be a directory");

        var scanner = new MediaScanner();
        List<File> originals = scanner.listMediaFiles(source.toFile());
        assertTrue(!originals.isEmpty(), "The corpus must contain supported media");
        Map<Path, String> originalHashes = sourceHashes(source);
        var engine = new NativeExifToolEngine();
        var service = new ExtractionService(engine) {
        };
        var errors = new AtomicInteger();
        service.addRestorationListener(new ExtractionService.RestorationListener() {
            @Override public void onLog(String level, String message) {}
            @Override public void onProgress(int processed, int total, long bytes, String action) {}
            @Override public void onStats(int scanned, int total, int restored, int unmatched, int failed) {
                errors.set(failed);
            }
        });

        try {
            service.startExtraction(source.toString(), output.toString(), PowerManager.PostAction.KEEP_AWAKE_ONLY,
                    Optional.empty(), false, false, -1, 0, false, false).get(120, TimeUnit.SECONDS);
            assertEquals(0, errors.get(), "Corpus restore errors");
            File results = FileOperationService.resolveRestoreDirectory(source.toFile(), output.toFile());
            assertEquals(originals.size(), scanner.listMediaFiles(results).size(), "Number of media copies");

            var matcher = new MetadataMatcher();
            var timestamps = new TimestampRestorer();
            var sidecarCache = new HashMap<String, File[]>();
            Path exifArguments = output.resolve("read-dates.args");
            int datesVerified = 0;
            for (File original : originals) {
                var expected = matcher.findMatchingJson(original, sidecarCache)
                        .flatMap(json -> timestamps.parseJsonTimestamp(json, Optional.empty()));
                if (expected.isEmpty()) continue;

                Path relative = source.relativize(original.toPath());
                Path copy = results.toPath().resolve(relative);
                String filename = original.getName().toLowerCase(Locale.ROOT);
                boolean video = filename.endsWith(".mp4") || filename.endsWith(".mov") || filename.endsWith(".m4v");
                List<String> tags = video ? List.of("-QuickTime:CreateDate", "-TrackCreateDate", "-MediaCreateDate")
                        : List.of("-DateTimeOriginal", "-CreateDate");
                var arguments = new ArrayList<>(List.of("-charset", "filename=UTF8", "-s3"));
                arguments.addAll(tags);
                arguments.add(copy.toString());
                Files.write(exifArguments, arguments);
                List<String> dates = engine.executeWithOutput(List.of("-@", exifArguments.toString()));
                String utc = EXIF_DATE.format(expected.orElseThrow());
                if (video) {
                    assertEquals(List.of(utc, utc, utc), dates, () -> "QuickTime creation dates differ for " + relative);
                } else {
                    assertTrue(dates.contains(utc), () -> "Embedded capture date differs for " + relative);
                }
                datesVerified++;
            }
            assertTrue(datesVerified > 0, "The corpus must contain at least one dated sidecar");
            assertEquals(originalHashes, sourceHashes(source), "Source files changed during restoration");
            System.out.printf("Corpus copies: %d. Embedded dates verified: %d. Source files unchanged: %d.%n",
                    originals.size(), datesVerified, originalHashes.size());
            return datesVerified;
        } finally {
            engine.cleanup();
        }
    }

    private static Map<Path, String> sourceHashes(Path root) throws Exception {
        var hashes = new HashMap<Path, String>();
        var digest = MessageDigest.getInstance("SHA-256");
        try (var paths = Files.walk(root)) {
            for (Path file : (Iterable<Path>) paths::iterator) {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                try (var input = new DigestInputStream(Files.newInputStream(file), digest)) {
                    input.transferTo(OutputStream.nullOutputStream());
                }
                hashes.put(root.relativize(file), HexFormat.of().formatHex(digest.digest()));
            }
        }
        return hashes;
    }
}
