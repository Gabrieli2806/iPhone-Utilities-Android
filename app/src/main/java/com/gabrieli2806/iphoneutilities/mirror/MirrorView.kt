package com.gabrieli2806.iphoneutilities.mirror

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.os.Build
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import com.gabrieli2806.iphoneutilities.core.Composer
import com.gabrieli2806.iphoneutilities.core.Keys
import com.gabrieli2806.iphoneutilities.core.edgeAt

/** The iPhone's screen: shows its video, and sends it the finger and what this phone's keyboard writes. */
@SuppressLint("ViewConstructor")
class MirrorView(context: Context, private val session: MirrorSession) : TextureView(context), TextureView.SurfaceTextureListener {
    private var screen = ScreenSize(1, 1)
    private var video: ScreenSize? = null
    private val composer = Composer()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        surfaceTextureListener = this
        post { requestFocus() }
    }

    /** The picture has a margin that is not the screen: it is drawn that much larger, and the rest falls outside. */
    fun setSizes(screen: ScreenSize, video: ScreenSize?) {
        this.screen = screen
        this.video = video
        fit()
    }

    private fun fit() {
        val v = video ?: return
        setTransform(Matrix().apply { setScale(v.width.toFloat() / screen.width, v.height.toFloat() / screen.height) })
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) { fit(); session.setSurface(Surface(texture)) }
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = fit()
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { session.setSurface(null); return true }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // A swipe from the edge is the iPhone's Back, not this phone's.
        if (Build.VERSION.SDK_INT >= 29) systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (width == 0 || height == 0) return true
        val x = e.x / width
        val y = e.y / height
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> session.down(x, y, edgeAt(x, y))
            MotionEvent.ACTION_MOVE -> session.move(x, y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> session.up(x, y)
        }
        return true
    }

    fun showKeyboard() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java).showSoftInput(this, 0)
    }

    /** The text copied on this phone, or null. */
    fun myClipboard(): String? = context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)?.coerceToText(context)?.toString()?.takeIf { it.isNotEmpty() }

    // ---- This phone's keyboard

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        // No suggestions: the words belong to a field this phone does not see.
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        info.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        composer.finish()
        return object : BaseInputConnection(this, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean { put(composer.commit(text.toString())); return true }
            override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean { put(composer.compose(text.toString())); return true }
            override fun finishComposingText(): Boolean { composer.finish(); return true }
            override fun deleteSurroundingText(before: Int, after: Int): Boolean { composer.finish(); delete(before); return true }
            override fun deleteSurroundingTextInCodePoints(before: Int, after: Int) = deleteSurroundingText(before, after)
            override fun performEditorAction(actionCode: Int): Boolean { session.stroke(Keys.ENTER); return true }
            override fun sendKeyEvent(event: KeyEvent): Boolean = key(event)
        }
    }

    private fun put(edit: Composer.Edit) {
        delete(edit.delete)
        session.type(edit.insert)
    }

    private fun delete(count: Int) { if (count > 0) session.stroke(Keys.BACKSPACE, times = count.coerceAtMost(100)) }

    override fun onKeyDown(keyCode: Int, event: KeyEvent) = key(event) || super.onKeyDown(keyCode, event)

    private fun key(event: KeyEvent): Boolean {
        if (event.isSystem) return false
        val usage = when (event.keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Keys.ENTER
            KeyEvent.KEYCODE_ESCAPE -> Keys.ESCAPE
            KeyEvent.KEYCODE_DEL -> Keys.BACKSPACE
            KeyEvent.KEYCODE_FORWARD_DEL -> Keys.DELETE
            KeyEvent.KEYCODE_TAB -> Keys.TAB
            KeyEvent.KEYCODE_DPAD_LEFT -> Keys.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> Keys.RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> Keys.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> Keys.DOWN
            else -> null
        }
        if (event.action != KeyEvent.ACTION_DOWN) return usage != null || event.unicodeChar != 0
        if (event.isCtrlPressed) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_V -> myClipboard()?.let(session::paste)
                KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_Z -> session.stroke(Keys.COMMAND, 0x04 + event.keyCode - KeyEvent.KEYCODE_A)
                else -> return false
            }
            return true
        }
        if (usage != null) { if (event.isShiftPressed) session.stroke(Keys.SHIFT, usage) else session.stroke(usage); return true }
        val c = event.unicodeChar
        if (c == 0) return false
        session.type(String(Character.toChars(c)))
        return true
    }
}
