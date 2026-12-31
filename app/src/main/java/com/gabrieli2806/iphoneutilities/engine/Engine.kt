package com.gabrieli2806.iphoneutilities.engine

import android.content.Context
import android.util.Log
import androidx.annotation.Keep
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/** What went wrong, with the bridge's code (NO_PHONE, NOT_PAIRED, CAMERA_IN_USE…). */
class PhoneException(val code: String, message: String) : Exception(message)

/** What Python calls, on its own thread: take it and return. */
@Keep
class PythonOut(private val onLine: (String) -> Unit, private val onFrame: (ByteArray, Boolean, Long) -> Unit) {
    fun line(text: String) = onLine(text)
    fun frame(data: ByteArray, key: Boolean, micros: Long) = onFrame(data, key, micros)
}

/** The Python bridge inside this app: sends it requests as JSON and gives back their answers. Any thread. */
class Engine(private val context: Context) {
    private class Waiting(val answer: CompletableDeferred<JSONObject>, val progress: ((Float) -> Unit)?)

    private val waiting = ConcurrentHashMap<Int, Waiting>()
    private val last = AtomicInteger()
    private val starting = Mutex()
    @Volatile private var python: PyObject? = null

    /** What happens by itself: a recording that ended, lines of the log, the live view that was lost. */
    val events = MutableSharedFlow<JSONObject>(extraBufferCapacity = 256)

    /** Gets every frame of the live view, on Python's thread. */
    @Volatile var onFrame: ((ByteArray, Boolean, Long) -> Unit)? = null

    private suspend fun python(): PyObject = python ?: starting.withLock {
        python ?: withContext(Dispatchers.IO) {
            if (!Python.isStarted()) Python.start(AndroidPlatform(context))
            Python.getInstance().getModule("android_engine")
                .callAttr("start", context.filesDir.path, PythonOut(::receive) { d, k, t -> onFrame?.invoke(d, k, t) })
        }.also { python = it }
    }

    suspend fun send(command: String, args: Map<String, Any?> = emptyMap(), timeout: Long = 40_000, progress: ((Float) -> Unit)? = null): JSONObject {
        val engine = python()
        val id = last.incrementAndGet()
        val w = Waiting(CompletableDeferred(), progress)
        waiting[id] = w
        try {
            engine.callAttr("receive", JSONObject(mapOf("id" to id, "cmd" to command, "args" to json(args))).toString())
            return withTimeout(timeout) { w.answer.await() }
        } catch (e: CancellationException) {
            engine.callAttr("receive", """{"cancel":$id}""")
            if (e is TimeoutCancellationException) throw PhoneException("TIMEOUT", "The iPhone did not answer '$command' in time.")
            throw e
        } finally {
            waiting.remove(id)
        }
    }

    private fun json(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is Map<*, *> -> JSONObject().also { o -> value.forEach { (k, v) -> o.put(k as String, json(v)) } }
        is List<*> -> JSONArray().also { a -> value.forEach { a.put(json(it)) } }
        else -> value
    }

    private fun receive(line: String) {
        val m = JSONObject(line)
        if (m.optString("event") == "progress") {
            waiting[m.optInt("id")]?.progress?.invoke(m.optDouble("done").toFloat())
            return
        }
        if (m.has("event")) {
            if (!events.tryEmit(m)) Log.w("Engine", "An event was dropped")
            return
        }
        val w = waiting[m.optInt("id")] ?: return
        if (m.optBoolean("ok")) w.answer.complete(m.optJSONObject("result") ?: JSONObject())
        else w.answer.completeExceptionally(PhoneException(m.optString("code"), m.optString("error")))
    }
}
