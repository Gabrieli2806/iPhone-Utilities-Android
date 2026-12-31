package com.gabrieli2806.iphoneutilities

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gabrieli2806.iphoneutilities.core.folderAbove
import com.gabrieli2806.iphoneutilities.core.udidOfPairingFile
import com.gabrieli2806.iphoneutilities.data.AppSettings
import com.gabrieli2806.iphoneutilities.data.SavedPhone
import com.gabrieli2806.iphoneutilities.data.SettingsRepository
import com.gabrieli2806.iphoneutilities.data.Storage
import com.gabrieli2806.iphoneutilities.engine.Facts
import com.gabrieli2806.iphoneutilities.engine.IPhone
import com.gabrieli2806.iphoneutilities.engine.LogLine
import com.gabrieli2806.iphoneutilities.engine.Missing
import com.gabrieli2806.iphoneutilities.engine.Network
import com.gabrieli2806.iphoneutilities.engine.PhoneApp
import com.gabrieli2806.iphoneutilities.engine.PhoneException
import com.gabrieli2806.iphoneutilities.engine.PhoneFile
import com.gabrieli2806.iphoneutilities.engine.PhoneFolder
import com.gabrieli2806.iphoneutilities.mirror.MirrorSession
import com.gabrieli2806.iphoneutilities.mirror.ScreenSize
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Failed(val problem: PhoneException) : Load<Nothing>
    data class Ready<T>(val value: T) : Load<T>
}

enum class Tab { DEVICES, SETTINGS }
enum class ToolPage { FILES, LOG, CRASHES }

/** A copy or an install, shown at the bottom until it is dismissed. */
class Transfer(val id: Int, val name: String, val kind: Kind) {
    enum class Kind { BRING, SEND, INSTALL }
    enum class State { WAITING, RUNNING, DONE, FAILED }

    var state by mutableStateOf(State.WAITING)
    var progress by mutableStateOf<Float?>(null)
    var problem by mutableStateOf<PhoneException?>(null)
    var job: Job? = null
}

sealed interface Record {
    data object Off : Record
    data object Busy : Record
    data class On(val since: Long) : Record
    data class Saved(val name: String) : Record
}

class AppViewModel(private val app: Application) : AndroidViewModel(app) {
    val settingsRepository = SettingsRepository(app)
    private val engine = (app as App).engine
    private val storage = Storage(app)
    // What has to end on the iPhone even when this screen is gone.
    private val ending = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings: StateFlow<AppSettings?> = settingsRepository.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val phones: StateFlow<List<SavedPhone>?> = settingsRepository.phones.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    var tab by mutableStateOf(Tab.DEVICES)
    var online by mutableStateOf<Set<String>>(emptySet())
        private set
    var looking by mutableStateOf(true)
        private set
    var problem by mutableStateOf<PhoneException?>(null)
    /** A line of news: something was saved or copied. */
    var said by mutableStateOf<String?>(null)

    // ------------------------------------------------------------------ finding them

    private var discovery: Job? = null

    fun startDiscovery() {
        if (discovery?.isActive == true) return
        discovery = viewModelScope.launch {
            val refreshing = Mutex()
            suspend fun refresh(hosts: List<String>) = refreshing.withLock {
                try {
                    engine.send("hosts", mapOf("hosts" to hosts))
                    val found = engine.send("devices", timeout = 60_000).getJSONArray("devices")
                    val now = mutableSetOf<String>()
                    for (i in 0 until found.length()) found.getJSONObject(i).run {
                        now += getString("udid")
                        settingsRepository.remember(SavedPhone(getString("udid"), optString("name"), optString("model_name"), optString("ios")))
                    }
                    if (now.isNotEmpty() && hosts.isNotEmpty()) settingsRepository.setHosts(hosts.toSet())
                    online = now
                } catch (e: PhoneException) { problem = e }
                looking = false
            }
            adoptPairingFiles()
            var hosts = settingsRepository.hosts.first().toList()
            launch { Network(app).hosts.collect { new -> if (new.isNotEmpty() && new != hosts) { hosts = new; refresh(hosts) } } }
            while (true) {
                // Not under the live view: its answers would share the way with the video.
                if (session == null) refresh(hosts)
                delay(if (online.isEmpty()) 4_000 else 20_000)
            }
        }
    }

    /** For a network that hides who is on it: the iPhone's address, from its Wi-Fi settings. */
    fun connect(address: String) = viewModelScope.launch {
        stopDiscovery()
        settingsRepository.setHosts(setOf(address.trim()) + settingsRepository.hosts.first())
        looking = true
        startDiscovery()
    }

    fun stopDiscovery() { discovery?.cancel(); discovery = null }

    private val records get() = File(app.filesDir, ".pymobiledevice3").apply { mkdirs() }

    private suspend fun adoptPairingFiles() {
        val known = settingsRepository.phones.first().map { it.udid }
        records.list().orEmpty().mapNotNull(::udidOfPairingFile).filter { it !in known }.forEach { settingsRepository.remember(SavedPhone(it)) }
    }

    /** Takes the pairing file of an iPhone, made by the computer it already trusts. */
    fun importPairing(uri: Uri) = viewModelScope.launch {
        val name = nameOf(uri)
        val udid = udidOfPairingFile(name)
        val bytes = withContext(Dispatchers.IO) { runCatching { app.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(1 shl 20) } }.getOrNull() }
        if (udid == null || bytes == null || !String(bytes, Charsets.ISO_8859_1).contains("HostPrivateKey")) {
            problem = PhoneException("BAD_PAIRING_FILE", name)
            return@launch
        }
        withContext(Dispatchers.IO) { File(records, "$udid.plist").writeBytes(bytes) }
        settingsRepository.remember(SavedPhone(udid))
        looking = true
        stopDiscovery()
        startDiscovery()
    }

    fun forget(phone: SavedPhone) = viewModelScope.launch {
        withContext(Dispatchers.IO) { File(records, "${phone.udid}.plist").delete() }
        runCatching { engine.send("close") }
        settingsRepository.forget(phone.udid)
        online = online - phone.udid
    }

    private fun nameOf(uri: Uri): String = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: uri.lastPathSegment.orEmpty()

    // ------------------------------------------------------------------ the one that is open

    var udid by mutableStateOf<String?>(null)
        private set
    var iPhone: IPhone? = null
        private set
    var deviceTab by mutableIntStateOf(0)
    var toolPage by mutableStateOf<ToolPage?>(null)
    var facts by mutableStateOf<Load<Facts>>(Load.Loading)
        private set
    var missing by mutableStateOf<Missing?>(null)
        private set
    var mounting by mutableStateOf(false)
        private set
    var apps by mutableStateOf<Load<List<PhoneApp>>>(Load.Loading)
        private set
    private var open: Job? = null

    fun open(phone: SavedPhone) {
        udid = phone.udid
        val p = IPhone(engine, phone.udid).also { iPhone = it }
        facts = Load.Loading
        missing = null
        apps = Load.Loading
        deviceTab = 0
        open = viewModelScope.launch {
            launch { runCatching { missing = p.missing() } }
            launch { loadApps() }
        }
    }

    fun leave() {
        open?.cancel()
        udid = null
        iPhone = null
        toolPage = null
        files = Load.Loading
        app0 = null
    }

    suspend fun followFacts() {
        val p = iPhone ?: return
        while (true) {
            // The live view has the way for itself.
            if (session == null) facts = load { p.facts() } ?: facts
            delay(15_000)
        }
    }

    private suspend fun <T> load(act: suspend () -> T): Load<T>? = try { Load.Ready(act()) } catch (e: PhoneException) { Load.Failed(e) }

    suspend fun loadApps() {
        val p = iPhone ?: return
        val first = load { p.apps(system = true, sizes = false) } ?: return
        // The sizes take the iPhone some seconds; the list is there meanwhile.
        if (apps !is Load.Ready) apps = first
        if (first is Load.Ready) (load { p.apps(system = true, sizes = true) } as? Load.Ready)?.let { apps = it }
    }

    /** Does something on the iPhone and says what went wrong. */
    fun act(done: String? = null, work: suspend (IPhone) -> Unit) = viewModelScope.launch {
        val p = iPhone ?: return@launch
        try { work(p); if (done != null) said = done } catch (e: PhoneException) { problem = e }
    }

    fun mount() = viewModelScope.launch {
        val p = iPhone ?: return@launch
        mounting = true
        try { p.mount(); missing = p.missing() } catch (e: PhoneException) { problem = e } finally { mounting = false }
    }

    fun rename(udid: String, name: String) = viewModelScope.launch { settingsRepository.rename(udid, name) }

    fun uninstall(target: PhoneApp) = viewModelScope.launch {
        val p = iPhone ?: return@launch
        try { p.uninstall(target.id); loadApps() } catch (e: PhoneException) { problem = e }
    }

    // ------------------------------------------------------------------ files

    var files by mutableStateOf<Load<PhoneFolder>>(Load.Loading)
        private set
    /** The app whose documents are shown; null for the photos and downloads. */
    var app0 by mutableStateOf<PhoneApp?>(null)
        private set
    var folder by mutableStateOf("/")
        private set
    var marked by mutableStateOf<Set<String>>(emptySet())
    private var listing: Job? = null
    val filesHome get() = if (app0 == null) "/" else "/Documents"

    fun openFiles(of: PhoneApp?, path: String? = null) {
        app0 = of
        openFolder(path ?: filesHome)
    }

    fun openFolder(path: String) {
        val p = iPhone ?: return
        listing?.cancel()
        folder = path
        marked = emptySet()
        files = Load.Loading
        listing = viewModelScope.launch { files = load { p.files(app0?.id, path) } ?: files }
    }

    /** False at the highest folder. */
    fun up(): Boolean {
        val above = folderAbove(folder, filesHome)
        if (above == folder) return false
        openFolder(above)
        return true
    }

    fun path(name: String) = folder.trimEnd('/') + "/" + name

    fun bring(list: List<PhoneFile>) {
        val p = iPhone ?: return
        val of = app0?.id
        list.forEach { f ->
            val from = path(f.name)
            transfer(f.name, Transfer.Kind.BRING) { progress ->
                val dir = storage.temporary()
                try { storage.toDownloads(File(p.pull(of, from, dir.path, progress))) } finally { dir.deleteRecursively() }
            }
        }
        marked = emptySet()
    }

    fun send(uris: List<Uri>, to: PhoneApp, target: String = "/Documents") {
        val p = iPhone ?: return
        uris.forEach { uri ->
            val name = nameOf(uri)
            transfer(name, Transfer.Kind.SEND) { progress ->
                val dir = storage.temporary()
                try { p.push(to.id, storage.copyIn(uri, dir, name).path, target, progress) } finally { dir.deleteRecursively() }
                if (app0?.id == to.id && folder == target) openFolder(target)
            }
        }
    }

    fun install(uri: Uri) {
        val p = iPhone ?: return
        val name = nameOf(uri)
        transfer(name, Transfer.Kind.INSTALL) { progress ->
            val dir = storage.temporary()
            try { p.install(storage.copyIn(uri, dir, name).path, progress) } finally { dir.deleteRecursively() }
            loadApps()
        }
    }

    fun deleteMarked() {
        val p = iPhone ?: return
        val of = app0 ?: return
        val names = marked
        viewModelScope.launch {
            try { names.forEach { p.delete(of.id, path(it)) } } catch (e: PhoneException) { problem = e }
            openFolder(folder)
        }
    }

    val transfers: SnapshotStateList<Transfer> = mutableStateListOf()
    private var lastTransfer = 0
    private val oneAtATime = Mutex()

    private fun transfer(name: String, kind: Transfer.Kind, work: suspend ((Float) -> Unit) -> Unit) {
        val t = Transfer(++lastTransfer, name, kind)
        transfers += t
        t.job = viewModelScope.launch {
            try {
                oneAtATime.withLock {
                    t.state = Transfer.State.RUNNING
                    work { t.progress = it }
                }
                t.state = Transfer.State.DONE
            } catch (e: CancellationException) {
                transfers -= t
                throw e
            } catch (e: Exception) {
                t.problem = e as? PhoneException ?: PhoneException("FAILED", e.message.orEmpty())
                t.state = Transfer.State.FAILED
            }
        }
    }

    fun dismiss(t: Transfer) { t.job?.cancel(); transfers -= t }

    // ------------------------------------------------------------------ the log and the crash reports

    val log: SnapshotStateList<LogLine> = mutableStateListOf()
    var logPaused by mutableStateOf(false)
    var logText by mutableStateOf("")
    var logProcess by mutableStateOf("")
    var logErrors by mutableStateOf(false)
    var logProblem by mutableStateOf(false)
        private set
    private var lastLine = 0L

    /** Follows the log until it is cancelled. The lines are chosen in the bridge: there are hundreds a second. */
    suspend fun followLog() {
        val p = iPhone ?: return
        log.clear()
        logProblem = false
        try {
            p.followLog(logProcess.trim(), logText.trim(), logErrors)
            engine.events.collect { e ->
                if (e.optString("event") != "log") return@collect
                if (e.optString("state") == "lost") { logProblem = true; return@collect }
                if (logPaused) return@collect
                val lines = e.getJSONArray("lines")
                for (i in 0 until lines.length()) lines.getJSONObject(i).run { log += LogLine(lastLine++, optString("time"), optString("process"), optString("level"), optString("message")) }
                if (log.size > 1_500) log.removeRange(0, log.size - 1_500)
            }
        } catch (_: PhoneException) {
            logProblem = true
        } finally {
            withContext(NonCancellable) { runCatching { engine.send("log_stop", timeout = 10_000) } }
        }
    }

    var crashes by mutableStateOf<Load<List<String>>>(Load.Loading)
        private set

    suspend fun loadCrashes() {
        val p = iPhone ?: return
        crashes = load { p.crashes().sortedByDescending { Regex("""\d{4}-\d{2}-\d{2}-\d{6}""").find(it)?.value.orEmpty() } } ?: crashes
    }

    fun saveCrash(name: String) = transferCrash(name)

    private fun transferCrash(name: String) {
        val p = iPhone ?: return
        transfer(name, Transfer.Kind.BRING) {
            val dir = storage.temporary()
            try { storage.toDownloads(File(p.saveCrash(name, dir.path))) } finally { dir.deleteRecursively() }
        }
    }

    // ------------------------------------------------------------------ recording

    var record by mutableStateOf<Record>(Record.Off)
        private set
    private var video: File? = null

    init {
        viewModelScope.launch {
            engine.events.collect { e ->
                // At its time limit: the bridge has saved it.
                if (e.optString("event") == "recording" && e.optString("state") == "saved") keepVideo()
                if (e.optString("event") == "recording" && e.optString("state") == "failed") record = Record.Off
            }
        }
    }

    fun startRecording() = viewModelScope.launch {
        val p = iPhone ?: return@launch
        if (record is Record.On || record is Record.Busy) return@launch
        record = Record.Busy
        val file = File(storage.temporary(), storage.stamped("iPhone", "mp4"))
        try {
            video = file
            p.startRecording(file.path, RECORDING_SECONDS)
            record = Record.On(System.currentTimeMillis())
        } catch (e: PhoneException) { record = Record.Off; problem = e }
    }

    fun stopRecording() = ending.launch(Dispatchers.Main) {
        if (record !is Record.On) return@launch
        record = Record.Busy
        try { engine.send("record_stop", mapOf("udid" to ""), 300_000); keepVideo() }
        catch (e: PhoneException) { record = Record.Off; problem = e }
    }

    private suspend fun keepVideo() {
        val file = video ?: return
        video = null
        record = try { Record.Saved(storage.toMovies(file)) } catch (e: Exception) { problem = PhoneException("FAILED", e.message.orEmpty()); Record.Off }
        withContext(Dispatchers.IO) { file.parentFile?.deleteRecursively() }
    }

    // ------------------------------------------------------------------ the live view

    var mirroring by mutableStateOf(false)
        private set
    var session by mutableStateOf<MirrorSession?>(null)
        private set
    private val screens = mutableMapOf<String, ScreenSize>()
    private var stopping: Job? = null

    fun startMirror() { mirroring = true }

    fun resumeMirror() = viewModelScope.launch {
        val p = iPhone ?: return@launch
        pauseMirror()
        stopping?.join()
        if (mirroring) session = MirrorSession(engine, p, screens[p.udid]) { problem = it }
    }

    fun pauseMirror() {
        val s = session ?: return
        s.state.value.screen?.let { screens[s.phone.udid] = it }
        session = null
        stopping = s.close(ending)
    }

    fun stopMirror() { mirroring = false; pauseMirror() }

    fun copyTheirs(done: String, nothing: String) = act { p ->
        val text = p.clipboard()
        if (text.isEmpty()) said = nothing
        else { app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text)); said = done }
    }

    fun saveScreen(done: (String) -> String) = act { p ->
        val file = File(storage.temporary(), storage.stamped("iPhone", "png"))
        try { p.saveScreenshot(file.path); said = done(storage.toPictures(file)) } finally { file.parentFile?.deleteRecursively() }
    }

    /** The app is no longer on screen. Android may freeze it, and then nobody would end the recording. */
    fun background() { stopRecording() }

    override fun onCleared() { stopMirror(); stopRecording() }

    private companion object { const val RECORDING_SECONDS = 600 }
}

private fun java.io.InputStream.readNBytesCompat(most: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (out.size() < most) { val n = read(buffer); if (n < 0) break; out.write(buffer, 0, n) }
    return out.toByteArray()
}
