package com.gabrieli2806.iphoneutilities.engine

import org.json.JSONArray
import org.json.JSONObject

data class Facts(
    val battery: Int?, val charging: Boolean, val celsius: Double?, val cycles: Int?,
    val storageFree: Long?, val storageTotal: Long?, val chip: String, val abi: String,
)

data class PhoneApp(val id: String, val name: String, val version: String, val system: Boolean, val documents: Boolean, val size: Long?, val data: Long?) {
    val total get() = (size ?: 0) + (data ?: 0)
}

data class PhoneFile(val name: String, val isFolder: Boolean, val size: Long, val modified: Long)
data class PhoneFolder(val path: String, val files: List<PhoneFile>, val writable: Boolean)
data class LogLine(val id: Long, val time: String, val process: String, val level: String, val message: String) {
    val bad get() = level == "ERROR" || level == "FAULT"
    override fun toString() = "$time $process $level: $message"
}

/** What is missing to see the screen of an iPhone that answers. */
enum class Missing { NONE, IOS, DEVELOPER_MODE, IMAGE, SERVICES }

/** One iPhone, over the [Engine]. */
class IPhone(private val engine: Engine, val udid: String) {
    private suspend fun send(command: String, vararg args: Pair<String, Any?>, timeout: Long = 40_000, progress: ((Float) -> Unit)? = null) =
        engine.send(command, mapOf("udid" to udid) + args, timeout, progress)

    suspend fun facts(): Facts = send("facts").run {
        Facts(intOrNull("battery"), optBoolean("charging"), if (isNull("celsius")) null else optDouble("celsius"), intOrNull("cycles"),
            longOrNull("storage_free"), longOrNull("storage_total"), optString("chip"), optString("abi"))
    }

    suspend fun missing(): Missing = send("status", timeout = 60_000).run {
        val services = getJSONObject("services")
        when {
            (optString("ios").substringBefore('.').toIntOrNull() ?: 0) < 27 -> Missing.IOS
            !isNull("developer_mode") && !optBoolean("developer_mode") -> Missing.DEVELOPER_MODE
            !isNull("problem") -> Missing.SERVICES
            !services.optBoolean("screenshot") || !services.optBoolean("touch") -> Missing.IMAGE
            else -> Missing.NONE
        }
    }

    suspend fun mount() { send("mount", timeout = 300_000) }
    suspend fun screen() = send("screen").run { getInt("width") to getInt("height") }
    suspend fun saveScreenshot(path: String) { send("screenshot_save", "path" to path) }
    suspend fun swipe(x1: Double, y1: Double, x2: Double, y2: Double, ms: Int, edge: String) {
        send("swipe", "x1" to x1, "y1" to y1, "x2" to x2, "y2" to y2, "duration_ms" to ms, "edge" to edge)
    }

    /** A flick up from the bottom edge; a slower one opens the app switcher. */
    suspend fun home() = swipe(0.5, 0.9995, 0.5, 0.5, 100, "bottom")
    suspend fun switcher() = swipe(0.5, 0.9995, 0.5, 0.67, 3_000, "bottom")
    suspend fun notifications() = swipe(0.2, 0.0005, 0.2, 0.6, 350, "top")
    suspend fun controls() = swipe(0.93, 0.0005, 0.93, 0.6, 350, "top")

    suspend fun apps(system: Boolean, sizes: Boolean): List<PhoneApp> =
        send("apps", "kind" to if (system) "Any" else "User", "sizes" to sizes, timeout = 90_000).getJSONArray("apps").objects().map {
            PhoneApp(it.getString("id"), it.optString("name"), it.optString("version"), it.optBoolean("system"), it.optBoolean("documents"), it.longOrNull("size"), it.longOrNull("data"))
        }

    suspend fun launch(id: String) { send("launch", "bundle_id" to id, "restart" to false) }
    suspend fun install(path: String, progress: (Float) -> Unit) { send("install", "path" to path, timeout = 1_200_000, progress = progress) }
    suspend fun uninstall(id: String) { send("uninstall", "bundle_id" to id, timeout = 120_000) }

    suspend fun files(app: String?, path: String): PhoneFolder = send("files_list", "app" to app, "path" to path, timeout = 120_000).run {
        PhoneFolder(getString("path"), getJSONArray("entries").objects().map { PhoneFile(it.getString("name"), it.optBoolean("folder"), it.optLong("size"), (it.optDouble("modified") * 1000).toLong()) }, optBoolean("writable"))
    }

    suspend fun pull(app: String?, path: String, folder: String, progress: (Float) -> Unit): String =
        send("files_pull", "app" to app, "path" to path, "folder" to folder, timeout = HOURS, progress = progress).getString("path")

    suspend fun push(app: String, local: String, folder: String, progress: (Float) -> Unit) {
        send("files_push", "app" to app, "local" to local, "folder" to folder, timeout = HOURS, progress = progress)
    }

    suspend fun delete(app: String, path: String) { send("files_delete", "app" to app, "path" to path, timeout = 300_000) }
    suspend fun clipboard(): String = send("clipboard_get").optString("text")

    suspend fun crashes(): List<String> = send("crashes").getJSONArray("reports").let { a -> List(a.length()) { a.getString(it) } }
    suspend fun saveCrash(name: String, folder: String): String = send("crash_save", "name" to name, "folder" to folder).getString("path")

    suspend fun followLog(process: String, text: String, errors: Boolean) { send("log_start", "process" to process.ifEmpty { null }, "text" to text.ifEmpty { null }, "errors" to errors) }

    suspend fun startRecording(path: String, seconds: Int) { send("record_start", "path" to path, "max_seconds" to seconds) }
    suspend fun stopRecording() { send("record_stop", timeout = 300_000) }

    suspend fun startLive() { send("live_start", timeout = 45_000) }

    private companion object { const val HOURS = 6 * 3_600_000L }
}

private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
private fun JSONObject.intOrNull(name: String) = if (isNull(name)) null else optInt(name)
private fun JSONObject.longOrNull(name: String) = if (isNull(name)) null else optLong(name)
