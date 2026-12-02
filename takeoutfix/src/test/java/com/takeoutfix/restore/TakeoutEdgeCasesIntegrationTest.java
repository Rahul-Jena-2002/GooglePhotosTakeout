package com.takeoutfix.restore;

import com.takeoutfix.restore.infrastructure.ExtractionService;
import com.takeoutfix.restore.infrastructure.FileOperationService;
import com.takeoutfix.restore.infrastructure.MediaScanner;
import com.takeoutfix.restore.infrastructure.MetadataMatcher;
import com.takeoutfix.restore.infrastructure.NativeExifToolEngine;
import com.takeoutfix.restore.infrastructure.TimestampRestorer;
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
        assumeTrue(!corpusPath.isBlank(), "Set takeoutfix.test.corpus to a local Takeout test folder");
        Path source = Path.of(corpusPath).toRealPath();
        assertTrue(Files.isDirectory(source), "The selected corpus must be a directory");

        var scanner = new MediaScanner();
        List<File> originals = scanner.listMediaFiles(source.toFile());
        assertTrue(!originals.isEmpty(), "The corpus must contain supported media");
        Map<Path, String> originalHashes = sourceHashes(source);
        var engine = new NativeExifToolEngine();
        var service = new ExtractionService(engine) {
            @Override public boolean isGuestUser() { return false; }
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
