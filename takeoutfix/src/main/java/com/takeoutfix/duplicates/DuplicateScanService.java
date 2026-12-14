package com.takeoutfix.duplicates;

import com.takeoutfix.restore.infrastructure.MediaScanner;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * Pure-Java exact SHA-256 duplicate media scanner and safe quarantine service.
 */
public class DuplicateScanService {
    public static final String QUARANTINE = "_TakeoutFix_Quarantine";

    private record ListedFile(Object key, long size, FileTime created, FileTime modified) {}
    private volatile Map<Path, ListedFile> listed = Map.of();

    private static List<File> scanCandidates(File folder) {
        for (Path part : folder.toPath().toAbsolutePath().normalize()) {
            if (QUARANTINE.equalsIgnoreCase(part.toString())) {
                throw new IllegalArgumentException("Choose a folder outside quarantine.");
            }
        }
        return new MediaScanner().listMediaFiles(folder, QUARANTINE);
    }

    public record DuplicateGroup(String hash, long fileSizeBytes, List<Path> files) {
        public long recoverableBytes() {
            return files.size() > 1 ? fileSizeBytes * (files.size() - 1L) : 0L;
        }
    }

    public record ScanResult(int totalFilesScanned, List<DuplicateGroup> groups, long recoverableBytes) {}

    public ScanResult scan(File folder) throws IOException, InterruptedException {
        return scan(folder, null);
    }

    public ScanResult scan(File folder, IntConsumer onProgressPercent) throws IOException, InterruptedException {
        if (folder == null || !folder.isDirectory()) {
            throw new IllegalArgumentException("Folder must be an existing directory.");
        }
        List<File> mediaFiles = scanCandidates(folder);
        int totalFiles = mediaFiles.size();
        Map<Long, List<Path>> bySize = new LinkedHashMap<>();
        for (File media : mediaFiles) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            Path path = media.toPath();
            bySize.computeIfAbsent(Files.size(path), size -> new ArrayList<>()).add(path);
        }

        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Java runtime has no SHA-256 provider.", e);
        }

        byte[] buffer = new byte[64 * 1024];
        List<DuplicateGroup> groups = new ArrayList<>();
        long recoverableBytes = 0L;
        int candidateTotal = bySize.values().stream().filter(c -> c.size() >= 2).mapToInt(List::size).sum();
        int hashedCount = 0;

        for (var entry : bySize.entrySet()) {
            long size = entry.getKey();
            List<Path> candidates = entry.getValue();
            if (candidates.size() < 2) continue;

            Map<String, List<Path>> byDigest = new LinkedHashMap<>();
            for (Path path : candidates) {
                digest.reset();
                try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                        digest.update(buffer, 0, read);
                    }
                }
                String hash = HexFormat.of().formatHex(digest.digest());
                byDigest.computeIfAbsent(hash, k -> new ArrayList<>()).add(path);
                hashedCount++;
                if (onProgressPercent != null && candidateTotal > 0) {
                    onProgressPercent.accept((int) Math.min(100, (hashedCount * 100L) / candidateTotal));
                }
            }
            for (var digestEntry : byDigest.entrySet()) {
                if (digestEntry.getValue().size() > 1) {
                    DuplicateGroup group = new DuplicateGroup(digestEntry.getKey(), size, List.copyOf(digestEntry.getValue()));
                    groups.add(group);
                    recoverableBytes += group.recoverableBytes();
                }
            }
        }
        if (onProgressPercent != null) onProgressPercent.accept(100);
        return new ScanResult(totalFiles, List.copyOf(groups), recoverableBytes);
    }

    /**
     * Scans image files for visually similar photos using a 64-bit grayscale dHash
     * (catches burst shots, resized exports, and re-compressed copies).
     */
    public ScanResult scanVisuallySimilar(File folder, int maxHammingDistance, IntConsumer onProgressPercent)
            throws IOException, InterruptedException {
        if (folder == null || !folder.isDirectory()) {
            throw new IllegalArgumentException("Folder must be an existing directory.");
        }
        List<File> mediaFiles = scanCandidates(folder);
        List<Path> images = new ArrayList<>();
        for (File f : mediaFiles) {
            String n = f.getName().toLowerCase();
            if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".bmp")) {
                images.add(f.toPath());
            }
        }
        record HashedImage(Path path, long dHash, long size) {}
        List<HashedImage> hashed = new ArrayList<>(images.size());
        for (int i = 0; i < images.size(); i++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            Path p = images.get(i);
            Long dHash = computeDHash(p);
            if (dHash != null) {
                hashed.add(new HashedImage(p, dHash, Files.size(p)));
            }
            if (onProgressPercent != null && !images.isEmpty()) {
                onProgressPercent.accept((int) Math.min(95, ((i + 1L) * 95L) / images.size()));
            }
        }

        boolean[] visited = new boolean[hashed.size()];
        List<DuplicateGroup> groups = new ArrayList<>();
        long recoverableBytes = 0L;
        for (int i = 0; i < hashed.size(); i++) {
            if (visited[i]) continue;
            HashedImage anchor = hashed.get(i);
            List<Path> cluster = new ArrayList<>();
            cluster.add(anchor.path());
            long clusterRecoverable = 0L;
            for (int j = i + 1; j < hashed.size(); j++) {
                if (visited[j]) continue;
                HashedImage other = hashed.get(j);
                if (Long.bitCount(anchor.dHash() ^ other.dHash()) <= maxHammingDistance) {
                    visited[j] = true;
                    cluster.add(other.path());
                    clusterRecoverable += other.size();
                }
            }
            if (cluster.size() > 1) {
                visited[i] = true;
                groups.add(new DuplicateGroup("dhash-" + Long.toHexString(anchor.dHash()), anchor.size(), List.copyOf(cluster)));
                recoverableBytes += clusterRecoverable;
            }
        }
        if (onProgressPercent != null) onProgressPercent.accept(100);
        return new ScanResult(images.size(), List.copyOf(groups), recoverableBytes);
    }

    private static Long computeDHash(Path path) {
        try {
            java.awt.image.BufferedImage src = javax.imageio.ImageIO.read(path.toFile());
            if (src == null) return null;
            java.awt.image.BufferedImage scaled = new java.awt.image.BufferedImage(9, 8, java.awt.image.BufferedImage.TYPE_BYTE_GRAY);
            java.awt.Graphics2D g = scaled.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, 9, 8, null);
            g.dispose();
            long hash = 0L;
            int bit = 0;
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    int left = scaled.getRaster().getSample(x, y, 0);
                    int right = scaled.getRaster().getSample(x + 1, y, 0);
                    if (left > right) {
                        hash |= (1L << bit);
                    }
                    bit++;
                }
            }
            return hash;
        } catch (Exception e) {
            return null;
        }
    }

    public static List<List<Path>> findDuplicates(File folder) throws IOException, InterruptedException {
        return new DuplicateScanService().scan(folder).groups().stream().map(DuplicateGroup::files).toList();
    }

    /**
     * Moves selected duplicate files to a quarantine directory instead of permanently deleting them.
     */
    public List<Path> quarantineFiles(List<Path> selectedFiles, Path quarantineDir) throws IOException {
        if (selectedFiles == null || selectedFiles.isEmpty()) return List.of();
        Path root = quarantineDir.toAbsolutePath().normalize().getParent();
        requireDirectory(root);
        if (Files.notExists(quarantineDir, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectory(quarantineDir);
        }
        return moveFiles(selectedFiles, root, quarantineDir, false);
    }

    private static void requireDirectory(Path dir) throws IOException {
        if (dir == null || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                || !dir.toRealPath().equals(dir.toRealPath(LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("Choose a folder without links.");
        }
    }

    private List<Path> moveFiles(List<Path> files, Path root, Path destination, boolean restoring) throws IOException {
        requireDirectory(destination);
        Path realRoot = root.toRealPath();
        Path realDestination = destination.toRealPath();
        List<Path> moved = new ArrayList<>();
        for (Path source : files) {
            if (Files.notExists(source, LinkOption.NOFOLLOW_LINKS)) continue;
            Path realSource = source.toRealPath();
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                    || !realSource.startsWith(realRoot) || !realSource.equals(source.toRealPath(LinkOption.NOFOLLOW_LINKS))
                    || (!restoring && realSource.startsWith(realDestination))
                    || (restoring && !realSource.getParent().equals(realRoot))) {
                throw new IOException("The selection changed. Scan the folder again.");
            }
            if (restoring && QUARANTINE.equalsIgnoreCase(realRoot.getFileName().toString())) requireListed(source);
            Path target = resolveUniqueTarget(destination, source.getFileName().toString());
            Files.move(source, target);
            moved.add(target);
        }
        return List.copyOf(moved);
    }

    /**
     * Lists files currently inside the quarantine directory.
     */
    public List<Path> listQuarantinedFiles(Path quarantineDir) throws IOException {
        listed = Map.of();
        if (quarantineDir == null || Files.notExists(quarantineDir, LinkOption.NOFOLLOW_LINKS)) return List.of();
        requireDirectory(quarantineDir);
        Map<Path, ListedFile> entries = new LinkedHashMap<>();
        try (var stream = Files.list(quarantineDir)) {
            for (Path path : stream.sorted().toList()) {
                BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isRegularFile()) entries.put(path, identity(attrs));
            }
        }
        listed = Map.copyOf(entries);
        return List.copyOf(entries.keySet());
    }

    private static ListedFile identity(BasicFileAttributes attrs) {
        return new ListedFile(attrs.fileKey(), attrs.size(), attrs.creationTime(), attrs.lastModifiedTime());
    }

    private void requireListed(Path path) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile() || !identity(attrs).equals(listed.get(path))) {
            throw new IOException("The file changed. Refresh quarantine and try again.");
        }
    }

    /**
     * Restores quarantined files back to a target directory.
     */
    public List<Path> restoreFromQuarantine(List<Path> quarantinedFiles, Path targetDir) throws IOException {
        if (quarantinedFiles == null || quarantinedFiles.isEmpty()) return List.of();
        Path quarantineDir = quarantinedFiles.getFirst().toAbsolutePath().normalize().getParent();
        requireDirectory(quarantineDir);
        return moveFiles(quarantinedFiles, quarantineDir, targetDir, true);
    }

    /**
     * Permanently deletes selected quarantined files.
     */
    public int deletePermanently(List<Path> files) throws IOException {
        if (files == null || files.isEmpty()) return 0;
        int deleted = 0;
        for (Path p : files) {
            if (p == null || Files.notExists(p, LinkOption.NOFOLLOW_LINKS)) continue;
            Path parent = p.toAbsolutePath().normalize().getParent();
            requireDirectory(parent);
            if (parent.getFileName() == null || !QUARANTINE.equals(parent.getFileName().toString())) {
                throw new IOException("Only files in quarantine can be deleted.");
            }
            requireListed(p);
            if (Files.deleteIfExists(p)) deleted++;
        }
        return deleted;
    }

    private static Path resolveUniqueTarget(Path dir, String fileName) {
        Path candidate = dir.resolve(fileName);
        if (!Files.exists(candidate)) return candidate;
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        int index = 1;
        while (Files.exists(candidate)) {
            candidate = dir.resolve(base + "_" + index++ + ext);
        }
        return candidate;
    }
}
