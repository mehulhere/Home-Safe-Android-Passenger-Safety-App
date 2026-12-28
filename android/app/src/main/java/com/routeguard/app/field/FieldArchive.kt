package com.routeguard.app.field

import com.routeguard.app.core.GeoPoint
import com.routeguard.app.core.RouteGeometry
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal enum class TripLabel { Unknown, FollowedRoute, PlannedDetour, UnplannedDeparture, BadGps, Invalid }

@Serializable
internal data class RecordingInfo(
    val id: String,
    val referenceId: String?,
    val startedAtEpochMs: Long,
    val phoneModel: String,
    val androidApi: Int,
    val durationMs: Long? = null,
    val interrupted: Boolean = false,
    val label: TripLabel = TripLabel.Unknown,
    val report: FieldReport? = null,
    val protectedTrip: Boolean = false,
    val formatVersion: Int = 2,
    val shadow: ShadowSummary? = null,
    // Preserve the original version when reading archives written before explicit versioning.
    val detectorVersion: String = "route-progress-1",
    val emulatorHint: Boolean? = null,
    val placement: Placement = Placement.Unknown,
    val markerCount: Int = 0,
    val gpsGaps: Int? = null,
    val contactRuleVersion: String = "trial-1",
)

/** All operations run on the field process's serial IO dispatcher. A sealed run is immutable except for its label. */
internal class FieldArchive(private val root: File) {
    private val json = Json { encodeDefaults = true }
    private fun directory(id: String): File {
        require(id.matches(Regex("[a-z0-9-]+")))
        return File(root, id)
    }

    private fun meta(id: String) = json.decodeFromString<RecordingInfo>(File(directory(id), "meta.json").readText())
    private fun write(info: RecordingInfo) {
        val dir = directory(info.id)
        val temp = File(dir, "meta.tmp")
        temp.writeText(json.encodeToString(RecordingInfo.serializer(), info))
        Files.move(temp.toPath(), File(dir, "meta.json").toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun list(onUnreadable: (String) -> Unit = {}): List<RecordingInfo> = root.listFiles().orEmpty()
        .filter { it.isDirectory && File(it, "meta.json").isFile }
        .mapNotNull { dir ->
            try {
                meta(dir.name).also { require(it.id == dir.name) }
            } catch (_: Exception) {
                onUnreadable(dir.name)
                null
            }
        }.sortedByDescending { it.startedAtEpochMs }

    fun begin(referenceId: String?, now: Long, model: String, api: Int, id: String = UUID.randomUUID().toString(), emulatorHint: Boolean? = null): String {
        if (referenceId != null) {
            val ref = meta(referenceId)
            require(ref.referenceId == null && !ref.interrupted && (ref.report?.accepted ?: 0) >= 2)
        }
        check(directory(id).mkdirs())
        write(RecordingInfo(id, referenceId, now, model, api, emulatorHint = emulatorHint, detectorVersion = "route-progress-2"))
        return id
    }

    fun beginProtected(now: Long, model: String, api: Int, plan: String, emulatorHint: Boolean? = null): String {
        val id = begin(null, now, model, api, emulatorHint = emulatorHint)
        File(directory(id), "route.txt").writeText(plan)
        write(meta(id).copy(protectedTrip = true, detectorVersion = "route-progress-2+fusion-1+independent-gps-1"))
        return id
    }

    fun shadowDirectory(id: String, startNs: Long): File {
        val info = meta(id)
        check(info.report == null && info.shadow == null)
        write(info.copy(formatVersion = 3, shadow = ShadowSummary(startNs)))
        return directory(id)
    }

    fun shadowRoute(id: String) = referencePoints(meta(id))

    fun saveShadow(id: String, summary: ShadowSummary) {
        val info = meta(id)
        check(info.report == null && info.shadow?.startElapsedNs == summary.startElapsedNs)
        write(info.copy(shadow = summary))
    }

    fun mark(id: String, marker: DriveMarker) {
        val info = meta(id)
        check(!info.protectedTrip && info.report == null && marker.elapsedMs >= 0)
        File(directory(id), "markers.ndjson").appendText(json.encodeToString(DriveMarker.serializer(), marker) + "\n")
    }

    fun annotate(id: String, placement: Placement? = null, label: TripLabel? = null) {
        val info = meta(id)
        check(!info.protectedTrip && info.report != null)
        write(info.copy(placement = placement ?: info.placement, label = label ?: info.label))
    }

    fun live(id: String, event: FieldDecision) {
        File(directory(id), "live.ndjson").appendText(json.encodeToString(FieldDecision.serializer(), event) + "\n")
    }

    // Recovery preserves complete lines that reached disk before the process stopped.
    fun append(id: String, readings: List<FieldReading>) {
        File(directory(id), "fixes.ndjson").appendText(buildString {
            readings.forEach { appendLine(json.encodeToString(FieldReading.serializer(), it)) }
        })
    }

    private fun read(id: String): List<FieldReading> {
        val file = File(directory(id), "fixes.ndjson")
        if (!file.exists()) return emptyList()
        return file.useLines { lines -> lines.map { json.decodeFromString<FieldReading>(it) }.toList() }
    }

    fun finish(id: String, duration: Long?, interrupted: Boolean = false) {
        val info = meta(id)
        check(info.report == null)
        val dir = directory(id)
        val logs = listOf("fixes.ndjson", "live.ndjson", "markers.ndjson", "review.ndjson", "sensors.ndjson", "shadow.ndjson", "passive.ndjson", "velocity.ndjson")
        if (interrupted) for (log in logs) {
            val input = File(dir, log)
            if (!input.exists()) continue
            java.io.RandomAccessFile(input, "rw").use { file ->
                var size = file.length()
                while (size > 0) {
                    file.seek(size - 1)
                    if (file.read() == 10) break
                    size--
                }
                file.setLength(size)
            }
        }
        val samples = read(id)
        if (samples.isEmpty() && logs.none { File(dir, it).let { file -> file.isFile && file.length() > 0 } }) {
            check(dir.deleteRecursively())
            return
        }
        val elapsed = maxOf(duration ?: 0, samples.lastOrNull()?.receivedMs ?: 0)
        val trace = FieldTrace(elapsed, samples)
        val points = if (samples.isEmpty()) null else referencePoints(info)
        val report = File(dir, "decisions.ndjson").bufferedWriter().use { writer ->
            trace.replay(points, decision = { d ->
                writer.appendLine(json.encodeToString(FieldDecision.serializer(), d))
            })
        }
        val markers = File(dir, "markers.ndjson")
        val markerCount = if (markers.isFile) markers.useLines { it.count() } else 0
        val gaps = samples.zipWithNext().count { (a,b) -> b.measuredMs - a.measuredMs > 2500 }
        write(info.copy(durationMs = elapsed, interrupted = interrupted || samples.isEmpty(), report = report,
            markerCount = markerCount, gpsGaps = if (info.protectedTrip) null else gaps))
    }

    private fun referencePoints(info: RecordingInfo): List<GeoPoint>? {
        return if (info.protectedTrip) {
            RouteGeometry.decodePolyline(File(directory(info.id), "route.txt").readText())
        } else info.referenceId?.let { ref ->
            val reference = read(ref)
            val accepted = mutableListOf<GeoPoint>()
            FieldTrace(reference.last().receivedMs, reference).replay { accepted.add(it) }
            accepted
        }
    }

    /** Compare the current code without changing the original measurements or saved decisions. */
    fun replay(id: String): FieldReport {
        val info = meta(id)
        val samples = read(id)
        check(samples.isNotEmpty() || info.report?.samples == 0)
        return FieldTrace(requireNotNull(info.durationMs), samples).replay(
            if (samples.isEmpty()) null else referencePoints(info),
        )
    }

    fun report(id: String) = requireNotNull(meta(id).report)

    fun label(id: String, label: TripLabel) {
        val info = meta(id)
        check(info.report != null && (info.protectedTrip || info.referenceId != null))
        write(info.copy(label = label))
    }

    fun recover() {
        // Older debug builds kept a single pair. Retain originals until both imports are sealed.
        val legacy = listOf("reference", "repeat")
        for (name in legacy) {
            val file = File(root, "$name.json")
            if (!file.exists()) continue
            val id = "legacy-$name"
            val dir = directory(id)
            if (File(dir, "meta.json").exists() && meta(id).report != null) continue
            val trace = json.decodeFromString<FieldTrace>(file.readText())
            if (dir.exists()) check(dir.deleteRecursively())
            begin(if (name == "reference") null else "legacy-reference", file.lastModified() - trace.durationMs,
                "Unknown", 0, id)
            append(id, trace.readings)
            finish(id, trace.durationMs)
        }
        for (name in legacy.reversed()) Files.deleteIfExists(File(root, "$name.json").toPath())
        list().filter { it.report == null }.forEach {
            try {
                finish(it.id, null, interrupted = true)
            } catch (_: Exception) {
                // Leave the unsealed entry in place for the library and a later retry.
            }
        }
    }

    fun delete(id: String) {
        check(list { error("Cannot verify recording references") }.none { it.referenceId == id })
        check(directory(id).deleteRecursively())
    }

    fun deleteAll() {
        check(!root.exists() || root.deleteRecursively())
    }

    fun export(output: OutputStream) {
        ZipOutputStream(output.buffered()).use { zip ->
            for (info in list().filter { it.report != null }) {
                val original = listOf("meta.json", "fixes.ndjson", "decisions.ndjson", "live.ndjson", "markers.ndjson", "route.txt")
                val extra = if (info.shadow != null) listOf("review.ndjson", "sensors.ndjson", "shadow.ndjson", "passive.ndjson", "velocity.ndjson") else emptyList()
                for (name in original + extra) {
                    if (!File(directory(info.id), name).isFile) continue
                    zip.putNextEntry(ZipEntry("${info.id}/$name"))
                    File(directory(info.id), name).inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
    }
}
