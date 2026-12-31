package com.gabrieli2806.iphoneutilities.ui

import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import com.gabrieli2806.iphoneutilities.ui.screens.*

@Composable
fun AppRoot(model: AppViewModel, settings: AppSettings) {
    val network = rememberLocalNetwork()
    LifecycleStartEffect(network.blocked) {
        if (!network.blocked) model.startDiscovery()
        onStopOrDispose { model.stopDiscovery() }
    }

    val phones by model.phones.collectAsStateWithLifecycle()
    val phone = phones?.firstOrNull { it.udid == model.udid }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(model.said) { model.said?.let { snackbar.showSnackbar(it); model.said = null } }

    if (model.mirroring && phone != null) {
        Box(Modifier.fillMaxSize()) {
            MirrorScreen(model, phone)
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
        }
        ProblemDialog(model)
        return
    }

    val page = model.toolPage
    val back = {
        when {
            page != null -> model.toolPage = null
            phone != null -> model.leave()
            else -> model.tab = Tab.DEVICES
        }
    }
    BackHandler(enabled = page != null || phone != null || model.tab != Tab.DEVICES, back)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Column {
                TransferList(model, last = phone != null)
                if (phone == null) NavigationBar {
                    @Composable fun RowScope.item(tab: Tab, icon: ImageVector, text: Int) =
                        NavigationBarItem(model.tab == tab, { model.tab = tab }, { Icon(icon, null) }, label = { Text(stringResource(text), maxLines = 1) })
                    item(Tab.DEVICES, Icons.Default.Devices, R.string.nav_devices)
                    item(Tab.SETTINGS, Icons.Default.Settings, R.string.nav_settings)
                }
            }
        },
    ) { inset ->
        val modifier = Modifier.padding(inset)
        when {
            phone != null && page == ToolPage.FILES -> FilesScreen(model, modifier) { model.toolPage = null }
            phone != null && page == ToolPage.LOG -> LogScreen(model, modifier, back)
            phone != null && page == ToolPage.CRASHES -> CrashesScreen(model, modifier, back)
            phone != null -> DeviceScreen(model, phone, modifier)
            model.tab == Tab.SETTINGS -> SettingsScreen(model, settings, modifier)
            else -> DevicesScreen(model, phones, network, modifier)
        }
    }
    ProblemDialog(model)
}

/** What is being copied or installed, over the bottom of every page. */
@Composable
private fun TransferList(model: AppViewModel, last: Boolean) {
    if (model.transfers.isEmpty()) return
    Surface(tonalElevation = 3.dp) {
        // Without the bar of pages under it, this phone's gestures are.
        LazyColumn((if (last) Modifier.navigationBarsPadding() else Modifier).fillMaxWidth().heightIn(max = 220.dp)) {
            items(model.transfers, key = { it.id }) { t ->
                val text = when (t.state) {
                    Transfer.State.WAITING -> stringResource(R.string.transfer_waiting)
                    Transfer.State.RUNNING -> stringResource(when (t.kind) { Transfer.Kind.BRING -> R.string.bringing; Transfer.Kind.SEND -> R.string.sending; Transfer.Kind.INSTALL -> R.string.installing })
                    Transfer.State.DONE -> stringResource(when (t.kind) { Transfer.Kind.BRING -> R.string.brought; Transfer.Kind.SEND -> R.string.sent; Transfer.Kind.INSTALL -> R.string.installed })
                    Transfer.State.FAILED -> t.problem?.let { problemText(it) }.orEmpty()
                }
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(text, style = MaterialTheme.typography.bodySmall, color = if (t.state == Transfer.State.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        if (t.state == Transfer.State.RUNNING) {
                            val p = t.progress
                            if (p == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                            else LinearProgressIndicator({ p }, Modifier.fillMaxWidth().padding(top = 6.dp))
                        }
                    }
                    IconButton({ model.dismiss(t) }) { Icon(Icons.Default.Close, stringResource(if (t.state == Transfer.State.RUNNING || t.state == Transfer.State.WAITING) R.string.cancel else R.string.close)) }
                }
            }
        }
    }
}
