package com.takeoutfix.compose.ui.workspaces

import com.takeoutfix.restore.infrastructure.NativeExifToolEngine
import org.json.JSONArray
import org.json.JSONException
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

internal fun readInspectorTags(file: File): Map<String, String> {
    if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyMap()
    val output = NativeExifToolEngine.getDefault().executeWithOutput(
        listOf("-j", "-G1", "-a", "-s", "-api", "LargeFileSupport=1", file.absolutePath)
    )
    return parseInspectorTags(output.joinToString("\n"))
}

internal fun parseInspectorTags(raw: String): Map<String, String> {
    val data = try {
        JSONArray(raw).optJSONObject(0)
    } catch (_: JSONException) {
        null
    } ?: return emptyMap()
    return data.keySet().filter { it != "SourceFile" && !data.isNull(it) }
        .associateWith { data.optString(it) }.filterValues { it.isNotBlank() }.toSortedMap()
}

internal fun inspectorSummary(tags: Map<String, String>): Map<String, String> = buildMap {
    fun first(vararg keys: String) = keys.firstNotNullOfOrNull { tags[it] }
    val taken = first("ExifIFD:DateTimeOriginal", "XMP-exif:DateTimeOriginal", "Keys:CreationDate", "UserData:DateTimeOriginal")
    val created = tags["QuickTime:CreateDate"]
    val date = taken ?: created
    if (date != null && !date.startsWith("0000:")) {
        put(if (taken != null) "Date taken" else "QuickTime creation date",
            date.replaceFirst(Regex("""^(\d{4}):(\d{2}):(\d{2})"""), "$1-$2-$3"))
    }
    tags["ExifIFD:OffsetTimeOriginal"]?.let { put("UTC offset", it) }
    first("Composite:GPSPosition", "Keys:GPSCoordinates", "QuickTime:GPSCoordinates")?.let { put("Location", it) }
    first("IFD0:Model", "Keys:Model", "XMP-tiff:Model")?.let { put("Camera", it) }
    first("ExifIFD:LensModel", "Composite:LensID", "XMP-aux:Lens")?.let { put("Lens", it) }
    tags["Composite:ImageSize"]?.let { put("Dimensions", it) }
    first("QuickTime:Duration", "Matroska:Duration", "Composite:Duration")?.let { put("Duration", it) }
}
