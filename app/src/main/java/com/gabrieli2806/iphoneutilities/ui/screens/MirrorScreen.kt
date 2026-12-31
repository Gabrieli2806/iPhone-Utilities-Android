package com.gabrieli2806.iphoneutilities.ui.screens

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.gabrieli2806.iphoneutilities.core.Keys
import com.gabrieli2806.iphoneutilities.mirror.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gabrieli2806.iphoneutilities.*
import com.gabrieli2806.iphoneutilities.R
import com.gabrieli2806.iphoneutilities.data.*
import com.gabrieli2806.iphoneutilities.engine.*
import com.gabrieli2806.iphoneutilities.ui.*

/** The iPhone, full screen. */
@Composable
fun MirrorScreen(model: AppViewModel, phone: SavedPhone) {
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        val window = activity?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            bars?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    LifecycleStartEffect(Unit) {
        if (model.session == null) model.resumeMirror()
        onStopOrDispose { model.pauseMirror() }
    }
    BackHandler { model.stopMirror() }
    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().imePadding()) {
        model.session?.let { key(it) { Mirror(model, phone, it) } }
    }
}

@Composable
private fun Mirror(model: AppViewModel, phone: SavedPhone, session: MirrorSession) {
    val state by session.state.collectAsStateWithLifecycle()
    var view by remember { mutableStateOf<MirrorView?>(null) }
    // The iPhone goes back with a swipe from its left edge: this phone's Back does that. The cross leaves.
    BackHandler(enabled = state.live) { session.run { it.swipe(0.0, 0.5, 0.6, 0.5, 200, "left") } }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        val picture = remember(session) { movableContentOf { modifier: Modifier -> Picture(model, phone, session, state, modifier) { view = it } } }
        if (wide) Row(Modifier.fillMaxSize()) {
            picture(Modifier.weight(1f).fillMaxHeight())
            Column(Modifier.fillMaxHeight(), Arrangement.SpaceBetween) {
                Control(Icons.Default.Close, R.string.close) { model.stopMirror() }
                if (state.live) Controls(model, session) { view }
            }
        } else Column(Modifier.fillMaxSize()) {
            // On top: below, they would be between the iPhone's own gestures and this phone's.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Control(Icons.Default.Close, R.string.close) { model.stopMirror() }
                Text(phone.title, Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state.live) Controls(model, session) { view }
            }
            picture(Modifier.weight(1f).fillMaxWidth())
        }
    }
}

@Composable
private fun Picture(model: AppViewModel, phone: SavedPhone, session: MirrorSession, last: MirrorState, modifier: Modifier, made: (MirrorView) -> Unit) = BoxWithConstraints(modifier, Alignment.Center) {
    val state by session.state.collectAsStateWithLifecycle(last)
    val screen = state.screen
    if (screen != null && state.ended == null) {
        val scale = minOf(maxWidth / screen.width, maxHeight / screen.height)
        AndroidView(
            factory = { MirrorView(it, session).also(made) },
            modifier = Modifier.size(scale * screen.width, scale * screen.height).clipToBounds(),
            update = { it.setSizes(screen, state.video) },
        )
    }
    val ended = state.ended
    if (ended != null) Column(Modifier.padding(24.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
        Text(problemText(ended), color = Color.White, textAlign = TextAlign.Center)
        Button({ model.resumeMirror() }) { Text(stringResource(R.string.try_again)) }
        TextButton({ model.stopMirror() }) { Text(stringResource(R.string.close)) }
    } else if (!state.live) Column(Modifier.background(Color.Black).fillMaxSize(), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Text(stringResource(R.string.mirror_connecting, phone.title), color = Color.White)
        Text(stringResource(R.string.mirror_camera), Modifier.padding(horizontal = 32.dp), color = Color.LightGray, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Controls(model: AppViewModel, session: MirrorSession, view: () -> MirrorView?) {
    var menu by remember { mutableStateOf(false) }
    val copied = stringResource(R.string.copied)
    val nothing = stringResource(R.string.nothing_copied)
    val context = LocalContext.current
    Control(Icons.Default.Home, R.string.key_home) { session.run { it.home() } }
    Control(Icons.Default.ViewCarousel, R.string.key_recents) { session.run { it.switcher() } }
    Control(Icons.Default.Keyboard, R.string.keyboard) { view()?.showKeyboard() }
    Box {
        Control(Icons.Default.MoreVert, R.string.more) { menu = true }
        DropdownMenu(menu, { menu = false }) {
            @Composable fun entry(icon: ImageVector, text: Int, action: () -> Unit) =
                DropdownMenuItem({ Text(stringResource(text)) }, { menu = false; action() }, leadingIcon = { Icon(icon, null) })
            entry(Icons.Default.ContentCopy, R.string.copy_theirs) { model.copyTheirs(copied, nothing) }
            entry(Icons.Default.ContentPaste, R.string.paste_mine) { view()?.myClipboard()?.let(session::paste) }
            HorizontalDivider()
            entry(Icons.Default.Notifications, R.string.notifications) { session.run { it.notifications() } }
            entry(Icons.Default.Tune, R.string.control_centre) { session.run { it.controls() } }
            HorizontalDivider()
            entry(Icons.Default.PhotoCamera, R.string.save_picture) { model.saveScreen { context.getString(R.string.saved_in, it) } }
            if (model.record is Record.On) entry(Icons.Default.Stop, R.string.record_stop) { model.stopRecording() }
            else entry(Icons.Default.FiberManualRecord, R.string.record) { model.startRecording() }
        }
    }
    if (model.record is Record.On) Icon(Icons.Default.FiberManualRecord, stringResource(R.string.recording), Modifier.size(14.dp), tint = Color.Red)
}

@Composable
private fun Control(icon: ImageVector, name: Int, onClick: () -> Unit) = IconButton(onClick) { Icon(icon, stringResource(name), tint = Color.White) }
