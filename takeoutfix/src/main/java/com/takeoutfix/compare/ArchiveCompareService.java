package com.takeoutfix.compare;

import com.takeoutfix.restore.infrastructure.MediaScanner;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Compares supported media by relative path without changing either folder. */
public final class ArchiveCompareService {
    public enum Outcome {
        ORIGINAL_ONLY, BACKUP_ONLY, DIFFERENT
    }

    public record Difference(Path path, Outcome outcome) {}

    public record Result(int identical, List<Difference> differences) {}

    private final MediaScanner scanner = new MediaScanner();

    public Result compare(File original, File backup) throws IOException, InterruptedException {
        Map<Path, Path> originalFiles = index(original);
        Map<Path, Path> backupFiles = index(backup);
        var allPaths = new TreeSet<>(originalFiles.keySet());
        allPaths.addAll(backupFiles.keySet());

        var differences = new ArrayList<Difference>();
        var originalBuffer = new byte[64 * 1024];
        var backupBuffer = new byte[originalBuffer.length];
        int identical = 0;
        for (Path relative : allPaths) {
            checkInterrupted();
            Path left = originalFiles.get(relative);
            Path right = backupFiles.get(relative);
            if (left == null) {
                differences.add(new Difference(relative, Outcome.BACKUP_ONLY));
            } else if (right == null) {
                differences.add(new Difference(relative, Outcome.ORIGINAL_ONLY));
            } else if (sameContents(left, right, originalBuffer, backupBuffer)) {
                identical++;
            } else {
                differences.add(new Difference(relative, Outcome.DIFFERENT));
            }
        }
        return new Result(identical, List.copyOf(differences));
    }

    private Map<Path, Path> index(File folder) throws InterruptedException {
        Path root = folder.toPath();
        var files = new HashMap<Path, Path>();
        for (File file : scanner.listMediaFiles(folder)) {
            checkInterrupted();
            files.put(root.relativize(file.toPath()), file.toPath());
        }
        return files;
    }

    private boolean sameContents(Path left, Path right, byte[] leftBuffer, byte[] rightBuffer)
            throws IOException, InterruptedException {
        try (var original = Files.newInputStream(left, LinkOption.NOFOLLOW_LINKS);
             var backup = Files.newInputStream(right, LinkOption.NOFOLLOW_LINKS)) {
            while (true) {
                checkInterrupted();
                int leftCount = original.readNBytes(leftBuffer, 0, leftBuffer.length);
                int rightCount = backup.readNBytes(rightBuffer, 0, rightBuffer.length);
                if (!Arrays.equals(leftBuffer, 0, leftCount, rightBuffer, 0, rightCount)) return false;
                if (leftCount < leftBuffer.length) return true;
            }
        }
    }

    private void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }
}
