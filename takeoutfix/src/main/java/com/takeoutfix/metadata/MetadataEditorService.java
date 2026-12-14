package com.takeoutfix.metadata;

import com.takeoutfix.restore.infrastructure.MediaScanner;
import com.takeoutfix.restore.infrastructure.NativeExifToolEngine;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/**
 * Reads and writes genuine EXIF/XMP/QuickTime metadata for solo files or batch folders
 * using the bundled {@link NativeExifToolEngine}.
 */
public class MetadataEditorService {

    public record MediaMetadata(
            File file,
            String dateTimeOriginal,
            String gpsLatitude,
            String gpsLongitude,
            String cameraMake,
            String cameraModel,
            String description,
            String copyright
    ) {}

    public record MetadataPatch(
            String dateTimeOriginal,
            String gpsLatitude,
            String gpsLongitude,
            String cameraMake,
            String cameraModel,
            String description,
            String copyright,
            int shiftMinutes,
            boolean stripGps
    ) {
        public MetadataPatch(
                String dateTimeOriginal,
                String gpsLatitude,
                String gpsLongitude,
                String cameraMake,
                String cameraModel,
                String description,
                String copyright
        ) {
            this(dateTimeOriginal, gpsLatitude, gpsLongitude, cameraMake, cameraModel, description, copyright, 0, false);
        }

        public boolean isEmpty() {
            return shiftMinutes == 0 && !stripGps
                    && isBlank(dateTimeOriginal) && isBlank(gpsLatitude) && isBlank(gpsLongitude)
                    && isBlank(cameraMake) && isBlank(cameraModel)
                    && isBlank(description) && isBlank(copyright);
        }

        private static boolean isBlank(String s) {
            return s == null || s.isBlank();
        }
    }

    private final NativeExifToolEngine engine;
    private final MediaScanner scanner = new MediaScanner();

    public MetadataEditorService() {
        this(NativeExifToolEngine.getDefault());
    }

    public MetadataEditorService(NativeExifToolEngine engine) {
        this.engine = engine;
    }

    public List<File> listEditableMedia(File folder) {
        if (folder == null || !folder.isDirectory()) return List.of();
        return scanner.listMediaFiles(folder);
    }

    public MediaMetadata readMetadata(File file) {
        if (!scanner.isMediaFile(file)) {
            throw new IllegalArgumentException("Choose a supported photo or video.");
        }
        List<String> args = List.of(
                "-j", "-n",
                "-DateTimeOriginal", "-CreateDate",
                "-GPSLatitude", "-GPSLongitude",
                "-Make", "-Model",
                "-ImageDescription", "-Description", "-Copyright",
                file.getAbsolutePath()
        );
        return parseMetadata(file, engine.executeWithOutput(args));
    }

    static MediaMetadata parseMetadata(File file, List<String> lines) {
        String jsonText = String.join("\n", lines).trim();
        JSONObject obj = jsonText.startsWith("[") ? new JSONArray(jsonText).optJSONObject(0) : null;
        if (obj == null || obj.has("Error")) {
            throw new IllegalStateException("Could not read the file.");
        }
        String dt = firstNonBlank(obj.optString("DateTimeOriginal", ""), obj.optString("CreateDate", ""));
        String desc = firstNonBlank(obj.optString("ImageDescription", ""), obj.optString("Description", ""));
        return new MediaMetadata(
                file,
                dt,
                optScalar(obj, "GPSLatitude"),
                optScalar(obj, "GPSLongitude"),
                obj.optString("Make", ""),
                obj.optString("Model", ""),
                desc,
                obj.optString("Copyright", "")
        );
    }

    public int applyMetadata(List<File> files, MetadataPatch patch, boolean keepBackupOriginals, IntConsumer onProgressPercent) {
        if (files == null || files.isEmpty() || patch == null || patch.isEmpty()) return 0;
        List<String> baseArgs = buildWriteArgs(patch, keepBackupOriginals);
        if (baseArgs.isEmpty()) return 0;

        int updated = 0;
        int total = files.size();
        for (int i = 0; i < total; i++) {
            File f = files.get(i);
            if (scanner.isMediaFile(f)) {
                List<String> args = new ArrayList<>(baseArgs);
                args.add(f.getAbsolutePath());
                if (engine.execute(args)) {
                    updated++;
                }
            }
            if (onProgressPercent != null) {
                onProgressPercent.accept((int) (((i + 1) * 100L) / total));
            }
        }
        return updated;
    }

    static List<String> buildWriteArgs(MetadataPatch patch, boolean keepBackupOriginals) {
        List<String> args = new ArrayList<>();
        if (!keepBackupOriginals) {
            args.add("-overwrite_original");
        }
        if (patch.shiftMinutes() != 0) {
            int abs = Math.abs(patch.shiftMinutes());
            int hours = abs / 60;
            int mins = abs % 60;
            String op = patch.shiftMinutes() > 0 ? "+=" : "-=";
            args.add(String.format("-AllDates%s0:0:0 %02d:%02d:0", op, hours, mins));
        } else {
            addTag(args, "DateTimeOriginal", patch.dateTimeOriginal());
            addTag(args, "CreateDate", patch.dateTimeOriginal());
        }
        if (patch.stripGps()) {
            args.add("-GPS:all=");
        } else {
            addTag(args, "GPSLatitude", patch.gpsLatitude());
            addTag(args, "GPSLongitude", patch.gpsLongitude());
        }
        addTag(args, "Make", patch.cameraMake());
        addTag(args, "Model", patch.cameraModel());
        addTag(args, "ImageDescription", patch.description());
        addTag(args, "Copyright", patch.copyright());
        return args;
    }

    private static void addTag(List<String> args, String tag, String value) {
        if (value != null && !value.isBlank()) {
            args.add("-" + tag + "=" + value.trim());
        }
    }

    private static String firstNonBlank(String a, String b) {
        return (a != null && !a.isBlank()) ? a : (b == null ? "" : b);
    }

    private static String optScalar(JSONObject obj, String key) {
        Object val = obj.opt(key);
        return val == null || val == JSONObject.NULL ? "" : String.valueOf(val);
    }
}
