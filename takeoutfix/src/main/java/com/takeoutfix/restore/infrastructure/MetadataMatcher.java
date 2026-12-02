package com.takeoutfix.restore.infrastructure;

import org.springframework.stereotype.Component;

import java.io.File;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Handles the complex logic for matching media files to their corresponding
 * Google Photos JSON metadata files based on specific naming rules.
 */
@Component
public class MetadataMatcher {

    private static final int MAX_STEM = 46;
    private static final Pattern NUMBERED_PATTERN = Pattern.compile("(.+)(\\(\\d+\\))(\\..+)$");

    // Matches Google Photos suffixes on edited, cropped, or filtered companion photos
    // e.g. IMG_0316-edited.JPG, CIMG0655-edited.JPG, photo_effects.jpg, etc.
    private static final Pattern EDITED_SUFFIX_PATTERN = Pattern.compile(
        "[-_](edited|edit|effects|smile|mix|animation|collage|motion|panoramic)(\\(\\d+\\))?$",
        Pattern.CASE_INSENSITIVE
    );

    private static final String DYNAMIC_REGEX;
    private static final List<String> DYNAMIC_SUFFIXES = new ArrayList<>();

    static {
        String word = "supplemental-metadata";
        List<String> prefixes = new ArrayList<>();
        for (int i = 1; i <= word.length(); i++) {
            String prefix = word.substring(0, i);
            prefixes.add(Pattern.quote(prefix));
            DYNAMIC_SUFFIXES.add("." + prefix);
            DYNAMIC_SUFFIXES.add("_" + prefix);
        }
        DYNAMIC_SUFFIXES.add(".metadata");
        DYNAMIC_SUFFIXES.add("_metadata");
        DYNAMIC_SUFFIXES.add(".m");
        DYNAMIC_SUFFIXES.add("_m");

        // Sort descending by length so regex matches the longest possible prefix first
        prefixes.sort((a, b) -> Integer.compare(b.length(), a.length()));
        DYNAMIC_REGEX = String.join("|", prefixes) + "|metadata|met|m";
    }

    // Matches suffixes like .supplemental-metadata.json, _metadata.json, .supp(1).json, etc.
    // Group 1: Separator (. or _), Group 2: Keyword, Group 3: Optional (N)
    private static final Pattern META_SUFFIX_PATTERN = Pattern.compile("([._])(" + DYNAMIC_REGEX + ")(\\(\\d+\\))?\\.json$", Pattern.CASE_INSENSITIVE);

    private record DirectoryIndex(File[] listing, Map<String, File> names) {}

    // Reuse an index only while the caller uses the same directory listing.
    private final java.util.concurrent.ConcurrentHashMap<String, DirectoryIndex> nameMapCache =
        new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Searches for a matching JSON file for the given media file.
     * All lookups are in-memory against the cached directory listing — zero filesystem I/O.
     *
     * @param media    The media file.
     * @param dirCache A cache of raw directory listings (File[]) keyed by parent path.
     * @return An Optional containing the matching JSON file if found.
     */
    public Optional<File> findMatchingJson(File media, Map<String, File[]> dirCache) {
        File parent = media.getParentFile();
        if (parent == null) return Optional.empty();

        String parentPath = parent.getAbsolutePath();

        // Get or populate the raw file listing (one listFiles() call per directory)
        File[] files = dirCache.computeIfAbsent(parentPath, k -> {
            File[] listing = parent.listFiles();
            if (listing == null) throw new IllegalStateException("Cannot read metadata folder: " + parent);
            return listing;
        });
        if (files.length == 0) return Optional.empty();

        // Build an in-memory name→File map so ALL candidate lookups are O(1) — zero filesystem I/O
        Map<String, File> filesByName = nameMapCache.compute(parentPath, (k, previous) -> {
            if (previous != null && previous.listing() == files) return previous;
            Map<String, File> map = new HashMap<>(files.length * 2);
            for (File f : files) map.put(f.getName(), f);
            return new DirectoryIndex(files, map);
        }).names();

        String name = media.getName();
        int lastDot = name.lastIndexOf('.');
        String nameNoExt = (lastDot > 0 ? name.substring(0, lastDot) : name);

        // 1. Exact match (fast path — in-memory O(1))
        File f;
        f = filesByName.get(name + ".supplemental-metadata.json");
        if (f != null) return Optional.of(f);

        f = filesByName.get(nameNoExt + ".supplemental-metadata.json");
        if (f != null) return Optional.of(f);

        f = filesByName.get(name + ".json");
        if (f != null) return Optional.of(f);

        f = filesByName.get(nameNoExt + ".json");
        if (f != null) return Optional.of(f);

        Matcher numbered = NUMBERED_PATTERN.matcher(name);
        if (numbered.matches()) {
            String base = numbered.group(1);
            String number = numbered.group(2);
            String extension = numbered.group(3);
            f = filesByName.get(base + extension + ".supplemental-metadata" + number + ".json");
            if (f != null) return Optional.of(f);
            f = filesByName.get(base + ".supplemental-metadata" + number + ".json");
            if (f != null) return Optional.of(f);
            f = filesByName.get(base + extension + number + ".json");
            if (f != null) return Optional.of(f);
        }

        // 2. Edited/cropped/effects companion match: Google Takeout only creates JSON for the unedited original
        // e.g. "IMG_0316-edited.JPG" -> shares "IMG_0316.JPG.supplemental-metadata.json" or "IMG_0316.json"
        Matcher editedMatcher = EDITED_SUFFIX_PATTERN.matcher(nameNoExt);
        if (editedMatcher.find()) {
            String uneditedBase = editedMatcher.replaceFirst("");
            String ext = (lastDot > 0 ? name.substring(lastDot) : "");
            String uneditedFullName = uneditedBase + ext;

            f = filesByName.get(uneditedFullName + ".supplemental-metadata.json");
            if (f != null) return Optional.of(f);

            f = filesByName.get(uneditedBase + ".supplemental-metadata.json");
            if (f != null) return Optional.of(f);

            f = filesByName.get(uneditedFullName + ".json");
            if (f != null) return Optional.of(f);

            f = filesByName.get(uneditedBase + ".json");
            if (f != null) return Optional.of(f);

            // Extension case variations (e.g. .JPG vs .jpg)
            String lowerExt = ext.toLowerCase();
            if (!lowerExt.equals(ext)) {
                f = filesByName.get(uneditedBase + lowerExt + ".supplemental-metadata.json");
                if (f != null) return Optional.of(f);
                f = filesByName.get(uneditedBase + lowerExt + ".json");
                if (f != null) return Optional.of(f);
            }
            String upperExt = ext.toUpperCase();
            if (!upperExt.equals(ext)) {
                f = filesByName.get(uneditedBase + upperExt + ".supplemental-metadata.json");
                if (f != null) return Optional.of(f);
                f = filesByName.get(uneditedBase + upperExt + ".json");
                if (f != null) return Optional.of(f);
            }

            for (String candidate : getJsonCandidates(uneditedFullName)) {
                f = filesByName.get(candidate);
                if (f != null) return Optional.of(f);
            }

            Optional<File> uneditedDynamic = findDynamicMatch(media, uneditedFullName, uneditedBase, files);
            if (uneditedDynamic.isPresent()) {
                return uneditedDynamic;
            }
        }

        // 3. All generated candidate names — in-memory map lookup, zero I/O
        for (String candidate : getJsonCandidates(name)) {
            f = filesByName.get(candidate);
            if (f != null) return Optional.of(f);
        }

        // 4. Fallback: scan cached files array for dynamic suffix match (still in-memory, no I/O)
        return findDynamicMatch(media, name, nameNoExt, files);
    }

    private Optional<File> findDynamicMatch(File media, String mediaName, String nameNoExt, File[] files) {
        String nameTruncated = nameNoExt.length() > MAX_STEM ? nameNoExt.substring(0, MAX_STEM) : nameNoExt;
        String nameTruncated47 = nameNoExt.length() > 47 ? nameNoExt.substring(0, 47) : nameNoExt;

        File bestMatch = null;

        for (File f : files) {
            String fileName = f.getName();
            if (!fileName.toLowerCase().endsWith(".json")) continue;

            Matcher m = META_SUFFIX_PATTERN.matcher(fileName);
            if (m.find()) {
                String stem = fileName.substring(0, m.start());
                if (!stem.equals(mediaName) && !stem.equals(nameNoExt)
                        && !stem.equals(nameTruncated) && !stem.equals(nameTruncated47)) continue;
                if (bestMatch != null) return Optional.empty();
                bestMatch = f;
            }
        }
        return Optional.ofNullable(bestMatch);
    }

    /**
     * Keeps the old candidate generator for backwards compatibility or edge cases
     * if needed by other parts of the system.
     */
    public Set<String> getJsonCandidates(String mediaFilename) {
        // Implementation remains as backup or for specific logic
        Set<String> stems = new LinkedHashSet<>();
        int lastDot = mediaFilename.lastIndexOf('.');
        String nameNoExt = (lastDot > 0 ? mediaFilename.substring(0, lastDot) : mediaFilename);
        String ext = (lastDot > 0 ? mediaFilename.substring(lastDot) : "");
        String normalizedBase = normalizeBase(nameNoExt);

        List<String> baseSources = new ArrayList<>();
        baseSources.add(mediaFilename);
        baseSources.add(nameNoExt);
        if (!normalizedBase.equals(nameNoExt) && !ext.isEmpty()) baseSources.add(normalizedBase + ext);
        if (!normalizedBase.equals(nameNoExt)) baseSources.add(normalizedBase);

        // Motion / Live Photo companion extensions: e.g. foo.mp4 sharing foo.jpg.json or vice-versa
        String lowerExt = ext.toLowerCase();
        if (lowerExt.equals(".mp4") || lowerExt.equals(".mov") || lowerExt.equals(".m4v") || lowerExt.equals(".3gp")) {
            baseSources.add(nameNoExt + ".jpg");
            baseSources.add(nameNoExt + ".jpeg");
            baseSources.add(nameNoExt + ".heic");
        } else if (lowerExt.equals(".jpg") || lowerExt.equals(".jpeg") || lowerExt.equals(".heic")) {
            baseSources.add(nameNoExt + ".mp4");
            baseSources.add(nameNoExt + ".mov");
        }

        for (String base : baseSources) {
            if (base.length() > MAX_STEM) {
                stems.add(truncate(base, MAX_STEM));
                stems.add(truncate(base, 47));
            } else {
                for (String suffix : DYNAMIC_SUFFIXES) {
                    stems.add(base + suffix);
                    // Also support asymmetric sidecar numbering e.g. photo.jpg.supplemental-metadata(1).json
                    stems.add(base + suffix + "(1)");
                    stems.add(base + suffix + "(2)");
                }
            }
        }
        stems.addAll(generateNumberedCandidates(mediaFilename));
        if (nameNoExt.length() > MAX_STEM) {
            stems.add(truncate(nameNoExt, MAX_STEM));
            stems.add(truncate(nameNoExt, MAX_STEM) + "(1)");
            stems.add(truncate(nameNoExt, MAX_STEM) + "(2)");
            stems.add(truncate(nameNoExt, 47));
            stems.add(truncate(nameNoExt, 47) + "(1)");
            stems.add(truncate(nameNoExt, 47) + "(2)");
        } else {
            stems.add(nameNoExt);
        }
        stems.addAll(withFuzzyTail(stems, 42, 46));

        LinkedHashSet<String> files = new LinkedHashSet<>();
        for (String stem : stems) files.add(stem + ".json");
        return files;
    }

    private String normalizeBase(String base) {
        String s = base.trim();
        s = s.replaceAll("\\s*\\(\\d+\\)$", "");
        s = s.replaceAll("(?i)[\\s_-]+(copy|edited|edit|effects|smile|mix|animation|collage|motion|panoramic)(\\(\\d+\\)|[\\s_-]*\\d+)?$", "");
        s = s.replaceAll("\\s+\\d+$", "");
        s = s.replaceAll("[\\s_]+$", "");
        s = s.replaceAll("-+$", "");
        return s;
    }

    private Set<String> generateNumberedCandidates(String mediaFilename) {
        Set<String> numberedCandidates = new LinkedHashSet<>();
        Matcher m = NUMBERED_PATTERN.matcher(mediaFilename);

        if (m.matches()) {
            String base = m.group(1);
            String numberSuffix = m.group(2);
            String ext = m.group(3);

            // Truncated base combined with numberSuffix (e.g. Screenshot_...(46 chars)(1).json)
            if (base.length() > MAX_STEM) {
                numberedCandidates.add(truncate(base, MAX_STEM) + numberSuffix);
                numberedCandidates.add(truncate(base, 47) + numberSuffix);
            }
            numberedCandidates.add(truncate(base, MAX_STEM));
            numberedCandidates.add(base + ext + numberSuffix);
            numberedCandidates.add(base + numberSuffix + ext);
            numberedCandidates.add(base + ext);
            numberedCandidates.add(base);

            for (String s : DYNAMIC_SUFFIXES) {
                // Suffix with number: base.ext.supplemental-metadata(1)
                numberedCandidates.add(base + ext + s + numberSuffix);
                // Fallback to unnumbered sidecar if multiple duplicates share one JSON
                numberedCandidates.add(base + ext + s);
                numberedCandidates.add(base + s + numberSuffix);
                numberedCandidates.add(base + s);
            }
        }
        return numberedCandidates;
    }

    private String truncate(String s, int max) {
        return (s.length() <= max) ? s : s.substring(0, max);
    }

    private Set<String> withFuzzyTail(Set<String> stems, int minLen, int maxLen) {
        Set<String> out = new LinkedHashSet<>();
        for (String stem : stems) {
            int len = stem.length();
            for (int L = minLen; L <= maxLen; L++) {
                if (len >= L) out.add(stem.substring(0, L));
            }
        }
        return out;
    }

    /** Returns true if the filename carries an edited/effects suffix (e.g. -edited). */
    public static boolean isEditedVariant(File media) {
        if (media == null) return false;
        String name = media.getName();
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        return EDITED_SUFFIX_PATTERN.matcher(stem).find();
    }

    /** Returns the unedited stem if an edited suffix is present, otherwise the original stem. */
    public static String uneditedStem(File media) {
        String name = media.getName();
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        return EDITED_SUFFIX_PATTERN.matcher(stem).replaceFirst("");
    }

    /**
     * Resolves a JSON sidecar for a Live Photo / Motion Photo companion clip (.mov/.mp4)
     * from its sibling still image (.heic/.jpg/.jpeg) only when the clip has no direct JSON.
     */
    public Optional<File> findLivePhotoCompanionJson(File media, Map<String, File[]> dirCache) {
        Optional<File> direct = findMatchingJson(media, dirCache);
        if (direct.isPresent() || media == null) return direct;
        String lower = media.getName().toLowerCase();
        if (!lower.endsWith(".mov") && !lower.endsWith(".mp4")) return Optional.empty();
        int dot = media.getName().lastIndexOf('.');
        if (dot <= 0) return Optional.empty();
        String stem = media.getName().substring(0, dot);
        File parent = media.getParentFile();
        if (parent == null) return Optional.empty();
        for (String stillExt : List.of(".heic", ".HEIC", ".jpg", ".JPG", ".jpeg", ".JPEG")) {
            File siblingStill = new File(parent, stem + stillExt);
            if (siblingStill.isFile()) {
                Optional<File> stillJson = findMatchingJson(siblingStill, dirCache);
                if (stillJson.isPresent()) return stillJson;
            }
        }
        return Optional.empty();
    }
}
