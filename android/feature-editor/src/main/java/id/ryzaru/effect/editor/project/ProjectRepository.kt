package id.ryzaru.effect.editor.project

import android.content.Context
import android.net.Uri
import id.ryzaru.effect.bridge.uniffi.TimelineReadModel
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class ProjectSummary(
    val id: String,
    val name: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val durationUs: Long,
    val layerCount: Int,
    val updatedAtMs: Long,
)

/**
 * Local `.aefx` project repository stored in app-private `filesDir/projects/`.
 * Each project writes `<id>.aefx` (canonical Rust JSON) and `<id>.meta.json` (fast Home Hub index).
 */
class ProjectRepository(context: Context) {

    private val appContext = context.applicationContext
    private val projectsDir = File(appContext.filesDir, "projects").apply { mkdirs() }

    fun listProjects(): List<ProjectSummary> {
        val metas = projectsDir.listFiles { f -> f.isFile && f.name.endsWith(".meta.json") }
            ?: return emptyList()
        return metas.mapNotNull { file ->
            runCatching {
                val json = JSONObject(file.readText(Charsets.UTF_8))
                val id = json.getString("id")
                if (!aefxFile(id).exists()) return@mapNotNull null
                ProjectSummary(
                    id = id,
                    name = json.optString("name", "Untitled Project"),
                    width = json.optInt("width", 1080),
                    height = json.optInt("height", 1920),
                    fps = json.optInt("fps", 30),
                    durationUs = json.optLong("durationUs", 10_000_000L),
                    layerCount = json.optInt("layerCount", 0),
                    updatedAtMs = json.optLong("updatedAtMs", file.lastModified()),
                )
            }.getOrNull()
        }.sortedByDescending { it.updatedAtMs }
    }

    fun createProjectEntry(
        name: String,
        width: Int,
        height: Int,
        fps: Int,
        aefxJson: String,
    ): ProjectSummary {
        val id = UUID.randomUUID().toString()
        val summary = ProjectSummary(
            id = id,
            name = name.ifBlank { "Untitled Project" },
            width = width,
            height = height,
            fps = fps,
            durationUs = 10_000_000L,
            layerCount = 0,
            updatedAtMs = System.currentTimeMillis(),
        )
        writeAtomic(aefxFile(id), aefxJson)
        writeMeta(summary)
        return summary
    }

    fun saveProjectSnapshot(
        id: String,
        name: String,
        timeline: TimelineReadModel,
        aefxJson: String,
    ): ProjectSummary {
        val summary = ProjectSummary(
            id = id,
            name = name.ifBlank { "Untitled Project" },
            width = timeline.width,
            height = timeline.height,
            fps = timeline.fpsNum.coerceAtLeast(1),
            durationUs = timeline.durationUs,
            layerCount = timeline.layers.size,
            updatedAtMs = System.currentTimeMillis(),
        )
        writeAtomic(aefxFile(id), aefxJson)
        writeMeta(summary)
        return summary
    }

    fun readAefxJson(id: String): String? {
        val file = aefxFile(id)
        if (!file.exists()) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    fun renameProject(id: String, newName: String): Boolean {
        val clean = newName.trim()
        if (clean.isEmpty()) return false
        val existing = listProjects().firstOrNull { it.id == id } ?: return false
        val aefx = readAefxJson(id) ?: return false
        val updatedAefx = runCatching {
            val root = JSONObject(aefx)
            root.put("name", clean)
            root.toString(2)
        }.getOrDefault(aefx)
        writeAtomic(aefxFile(id), updatedAefx)
        writeMeta(existing.copy(name = clean, updatedAtMs = System.currentTimeMillis()))
        return true
    }

    fun duplicateProject(id: String): ProjectSummary? {
        val existing = listProjects().firstOrNull { it.id == id } ?: return null
        val aefx = readAefxJson(id) ?: return null
        val newId = UUID.randomUUID().toString()
        val copyName = "${existing.name} Copy"
        val updatedAefx = runCatching {
            val root = JSONObject(aefx)
            root.put("id", newId)
            root.put("name", copyName)
            root.toString(2)
        }.getOrDefault(aefx)
        val summary = existing.copy(
            id = newId,
            name = copyName,
            updatedAtMs = System.currentTimeMillis(),
        )
        writeAtomic(aefxFile(newId), updatedAefx)
        writeMeta(summary)
        return summary
    }

    fun deleteProject(id: String) {
        runCatching { aefxFile(id).delete() }
        runCatching { metaFile(id).delete() }
    }

    fun importAefxFromUri(uri: Uri): Result<Pair<ProjectSummary, String>> = runCatching {
        val raw = appContext.contentResolver.openInputStream(uri)?.use {
            it.bufferedReader(Charsets.UTF_8).readText()
        } ?: error("Unable to read selected file")
        val root = JSONObject(raw)
        val name = root.optString("name", "Imported Project").ifBlank { "Imported Project" }
        val comps = root.optJSONArray("compositions")
        val firstComp = if (comps != null && comps.length() > 0) comps.getJSONObject(0) else null
        val width = firstComp?.optInt("width", 1080) ?: 1080
        val height = firstComp?.optInt("height", 1920) ?: 1920
        val fpsObj = firstComp?.optJSONObject("fps")
        val fps = fpsObj?.optInt("num", 30) ?: 30
        val layers = firstComp?.optJSONArray("layers")?.length() ?: 0
        val durUs = firstComp?.optLong("duration_us", 10_000_000L) ?: 10_000_000L

        val id = UUID.randomUUID().toString()
        val summary = ProjectSummary(
            id = id,
            name = name,
            width = width,
            height = height,
            fps = fps,
            durationUs = durUs,
            layerCount = layers,
            updatedAtMs = System.currentTimeMillis(),
        )
        writeAtomic(aefxFile(id), raw)
        writeMeta(summary)
        summary to raw
    }

    fun clearTempCache(): Long {
        var freed = 0L
        for (dirName in listOf("exports", "proxies", "filmstrips")) {
            val dir = File(appContext.cacheDir, dirName)
            if (!dir.exists()) continue
            dir.walkBottomUp().forEach { f ->
                if (f.isFile) {
                    freed += f.length()
                    f.delete()
                }
            }
        }
        return freed
    }

    private fun aefxFile(id: String) = File(projectsDir, "$id.aefx")
    private fun metaFile(id: String) = File(projectsDir, "$id.meta.json")

    private fun writeMeta(summary: ProjectSummary) {
        val obj = JSONObject().apply {
            put("id", summary.id)
            put("name", summary.name)
            put("width", summary.width)
            put("height", summary.height)
            put("fps", summary.fps)
            put("durationUs", summary.durationUs)
            put("layerCount", summary.layerCount)
            put("updatedAtMs", summary.updatedAtMs)
        }
        writeAtomic(metaFile(summary.id), obj.toString(2))
    }

    private fun writeAtomic(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }
}
