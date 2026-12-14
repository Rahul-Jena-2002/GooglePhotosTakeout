package com.takeoutfix.restore.infrastructure;

import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONParserConfiguration;

import java.io.IOException;
import java.nio.file.LinkOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.function.Predicate;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

record TakeoutSidecar(JSONObject metadata, Optional<Instant> timestamp, DateReview review) {
    enum DateReview { NONE, KEPT_1970, USED_CREATION }
    private static final Instant START_1971 = Instant.parse("1971-01-01T00:00:00Z");

    static final int MAX_BYTES = 1024 * 1024;

    private static final JSONParserConfiguration PARSER =
            new JSONParserConfiguration().withStrictMode().withMaxNestingDepth(64);

    static TakeoutSidecar read(Path path, Optional<Instant> exportDay) throws IOException {
        return read(path, exportDay, false);
    }

    static TakeoutSidecar read(Path path, Optional<Instant> exportDay, boolean useCreationFor1970) throws IOException {
        JSONObject metadata = readObject(path);
        Instant excludedDay = exportDay.map(t -> t.truncatedTo(ChronoUnit.DAYS)).orElse(null);
        Predicate<Instant> outsideExportDay = t -> !t.truncatedTo(ChronoUnit.DAYS).equals(excludedDay);
        var date = epoch(metadata, "photoTakenTime")
                .or(() -> epoch(metadata, "creationTime").filter(outsideExportDay))
                .or(() -> epoch(metadata, "modificationTime").filter(outsideExportDay));
        if (date.filter(t -> t.isBefore(START_1971)).isPresent()) {
            if (useCreationFor1970) {
                var creation = epoch(metadata, "creationTime").filter(outsideExportDay)
                        .filter(t -> !t.isBefore(START_1971) && !t.isAfter(Instant.now()));
                if (creation.isPresent()) return new TakeoutSidecar(metadata, creation, DateReview.USED_CREATION);
            }
            return new TakeoutSidecar(metadata, date, DateReview.KEPT_1970);
        }
        return new TakeoutSidecar(metadata, date, DateReview.NONE);
    }

    private static Optional<Instant> epoch(JSONObject metadata, String field) {
        JSONObject time = metadata.optJSONObject(field);
        if (time == null) return Optional.empty();
        Object raw = time.opt("timestamp");
        if (!(raw instanceof Number || raw instanceof String)) return Optional.empty();
        String digits = raw.toString().trim();
        if (digits.isEmpty() || digits.length() > 12 || !digits.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return Optional.empty();
        }
        long seconds = Long.parseLong(digits);
        return seconds > 0 && seconds <= 253402300799L ? Optional.of(Instant.ofEpochSecond(seconds)) : Optional.empty();
    }

    static JSONObject readObject(Path path) throws IOException {
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IOException("Takeout metadata exceeds 1 MiB.");
            String content = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return new JSONObject(content, PARSER);
        } catch (JSONException malformed) {
            throw new IOException("Invalid Takeout metadata.", malformed);
        }
    }
}
