package com.gabrieli2806.iphoneutilities.mirror

import android.view.Surface
import com.gabrieli2806.iphoneutilities.core.Typed
import com.gabrieli2806.iphoneutilities.engine.Engine
import com.gabrieli2806.iphoneutilities.engine.IPhone
import com.gabrieli2806.iphoneutilities.engine.PhoneException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class ScreenSize(val width: Int, val height: Int)

data class MirrorState(
    /** The iPhone's screen; null until it says. */
    val screen: ScreenSize? = null,
    /** The picture as it comes: a little larger, with a margin at the right and below. */
    val video: ScreenSize? = null,
    val live: Boolean = false,
    val ended: PhoneException? = null,
)

/** One look at the iPhone's screen: its video, and what is done on it, one thing after another. */
class MirrorSession(private val engine: Engine, val phone: IPhone, known: ScreenSize?, private val onProblem: (PhoneException) -> Unit) {
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val mutable = MutableStateFlow(MirrorState(known))
    val state: StateFlow<MirrorState> = mutable
    private val doing = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private var decoder: Decoder? = null
    private var playing: Job? = null
    private val lock = Any()
    private var move: Pair<Float, Float>? = null

    init {
        scope.launch { for (act in doing) attempt(act) }
        scope.launch {
            val lost = engine.events.filter { it.optString("event") == "live" }.first()
            end(PhoneException("LIVE_LOST", lost.optString("reason")))
        }
        if (known == null) scope.launch {
            try { mutable.value = mutable.value.copy(screen = phone.screen().let { ScreenSize(it.first, it.second) }) }
            catch (e: PhoneException) { end(e) }
        }
    }

    private suspend fun attempt(act: suspend () -> Unit) {
        try { act() } catch (e: PhoneException) { if (mutable.value.ended == null) onProblem(e) }
    }

    /** The surface to draw on; null when it goes. The video starts over with a new one, as only a key frame can be the first. */
    fun setSurface(surface: Surface?) {
        playing?.cancel()
        engine.onFrame = null
        decoder?.release()
        decoder = null
        mutable.value = mutable.value.copy(live = false)
        if (surface == null) return
        val d = Decoder(
            surface,
            { w, h -> mutable.value = mutable.value.copy(video = ScreenSize(w, h)) },
            { mutable.value = mutable.value.copy(live = true) },
            { end(PhoneException("DECODER", it.message.orEmpty())) },
        )
        decoder = d
        engine.onFrame = d::push
        playing = scope.launch { try { phone.startLive() } catch (e: PhoneException) { end(e) } }
    }

    private fun end(why: PhoneException) { mutable.value = mutable.value.copy(live = false, ended = why) }

    fun run(act: suspend (IPhone) -> Unit) { doing.trySend { act(phone) } }

    fun down(x: Float, y: Float, edge: String) = touch("down", x, y, edge)
    fun up(x: Float, y: Float) = touch("up", x, y)

    /** Only the newest place counts: a slow moment must not leave a queue of old ones. */
    fun move(x: Float, y: Float) {
        synchronized(lock) {
            val pending = move != null
            move = x to y
            if (pending) return
        }
        doing.trySend {
            val at = synchronized(lock) { move.also { move = null } }
            if (at != null) finger("move", at.first, at.second, "none")
        }
    }

    private fun touch(kind: String, x: Float, y: Float, edge: String = "none") { doing.trySend { finger(kind, x, y, edge) } }

    private suspend fun finger(kind: String, x: Float, y: Float, edge: String) {
        engine.send("live_touch", mapOf("kind" to kind, "x" to x.coerceIn(0f, 1f).toDouble(), "y" to y.coerceIn(0f, 1f).toDouble(), "edge" to edge))
    }

    fun stroke(vararg keys: Int, times: Int = 1) { doing.trySend { repeat(times) { engine.send("live_stroke", mapOf("usages" to keys.toList())) } } }

    fun type(text: String) {
        when (val t = Typed.of(text)) {
            is Typed.Strokes -> doing.trySend { t.keys.forEach { engine.send("live_stroke", mapOf("usages" to it)) } }
            is Typed.Paste -> doing.trySend { engine.send("live_paste", mapOf("text" to t.text)) }
            null -> Unit
        }
    }

    fun paste(text: String) { doing.trySend { engine.send("live_paste", mapOf("text" to text)) } }

    /** Ends it on the iPhone too, which otherwise keeps its camera blocked. Goes on after this returns. */
    fun close(after: CoroutineScope): Job {
        setSurface(null)
        scope.cancel()
        return after.launch(Dispatchers.Default) { runCatching { engine.send("live_stop", timeout = 15_000) } }
    }
}
