package com.gabrieli2806.iphoneutilities.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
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

/** One iPhone: see and control it, its apps and its utilities. */
@Composable
fun DeviceScreen(model: AppViewModel, phone: SavedPhone, modifier: Modifier) {
    var renaming by remember { mutableStateOf(false) }
    var mounting by remember { mutableStateOf(false) }
    val tab = model.deviceTab
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) model.install(it) }

    Page(modifier) {
        Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ model.leave() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
            Column(Modifier.weight(1f)) {
                Text(phone.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.device_about, phone.model, phone.ios), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton({ renaming = true }) { Icon(Icons.Default.Edit, stringResource(R.string.rename)) }
        }
        val missing = model.missing
        Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ model.startMirror() }, Modifier.weight(1f), enabled = missing == null || missing == Missing.NONE) {
                Icon(Icons.Default.ScreenShare, null, Modifier.size(18.dp))
                Text(stringResource(R.string.see_and_control), Modifier.padding(start = 8.dp), maxLines = 1)
            }
            FilledTonalButton({ pick.launch(arrayOf("*/*")) }) {
                Icon(Icons.Default.InstallMobile, null, Modifier.size(18.dp))
                Text(stringResource(R.string.install_ipa), Modifier.padding(start = 8.dp), maxLines = 1)
            }
        }
        if (missing != null && missing != Missing.NONE) Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            Notice(
                stringResource(when (missing) { Missing.IOS -> R.string.missing_ios; Missing.DEVELOPER_MODE -> R.string.missing_developer; Missing.IMAGE -> R.string.missing_image; else -> R.string.missing_services }),
                if (missing == Missing.IMAGE) stringResource(if (model.mounting) R.string.mounting else R.string.mount) else null,
            ) { if (!model.mounting) mounting = true }
        }
        PrimaryTabRow(tab) {
            Tab(tab == 0, { model.deviceTab = 0 }, text = { Text(stringResource(R.string.utilities)) })
            Tab(tab == 1, { model.deviceTab = 1 }, text = { Text(stringResource(R.string.apps)) })
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { if (tab == 0) Utilities(model, phone) else Apps(model) }
    }

    if (mounting) Ask(stringResource(R.string.mount_title), stringResource(R.string.mount_text), stringResource(R.string.mount), { mounting = false }) { model.mount() }
    if (renaming) {
        var text by rememberSaveable { mutableStateOf(phone.custom) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.rename)) },
            text = {
                OutlinedTextField(text, { text = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.rename_label)) },
                    placeholder = { Text(phone.name) }, supportingText = { Text(stringResource(R.string.rename_hint, phone.name)) })
            },
            confirmButton = { TextButton({ renaming = false; model.rename(phone.udid, text) }) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton({ renaming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

// ---- Utilities

@Composable
private fun Utilities(model: AppViewModel, phone: SavedPhone) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(phone.udid, owner) { owner.repeatOnLifecycle(Lifecycle.State.STARTED) { model.followFacts() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        FactsCard(model, phone)
        Entry(Icons.Default.Folder, R.string.files, R.string.files_about) { model.openFiles(null); model.toolPage = ToolPage.FILES }
        Entry(Icons.AutoMirrored.Filled.Article, R.string.log, R.string.log_about) { model.toolPage = ToolPage.LOG }
        Entry(Icons.Default.BugReport, R.string.crashes, R.string.crashes_about) { model.toolPage = ToolPage.CRASHES }
        RecordRow(model)
    }
}

@Composable
private fun Entry(icon: ImageVector, title: Int, about: Int, onClick: () -> Unit) = ListItem(
    modifier = Modifier.clickable(onClick = onClick),
    leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
    headlineContent = { Text(stringResource(title)) },
    supportingContent = { Text(stringResource(about)) },
)

@Composable
private fun FactsCard(model: AppViewModel, phone: SavedPhone) = Card(Modifier.fillMaxWidth().padding(16.dp)) {
    val context = LocalContext.current
    fun size(b: Long) = Formatter.formatShortFileSize(context, b)
    Column(Modifier.padding(16.dp), Arrangement.spacedBy(10.dp)) {
        when (val load = model.facts) {
            Load.Loading -> CircularProgressIndicator(Modifier.size(24.dp))
            is Load.Failed -> Text(problemText(load.problem))
            is Load.Ready -> {
                val f = load.value
                Text(phone.model, style = MaterialTheme.typography.titleMedium)
                f.battery?.let { p ->
                    val state = buildList {
                        add(stringResource(R.string.percent, p))
                        f.celsius?.let { add(stringResource(R.string.celsius, it)) }
                        if (f.charging) add(stringResource(R.string.charging))
                    }.joinToString(" · ")
                    Meter(stringResource(R.string.battery), state, p / 100f, low = p <= 20 && !f.charging)
                }
                val free = f.storageFree
                val total = f.storageTotal
                if (free != null && total != null && total > 0) Meter(stringResource(R.string.storage), stringResource(R.string.free_of, size(free), size(total)), 1f - free.toFloat() / total, low = free < total / 20)
                Line(R.string.system, "iOS ${phone.ios}")
                Line(R.string.chip, listOf(f.chip, f.abi).filter(String::isNotEmpty).joinToString(" · "))
                f.cycles?.let { Line(R.string.cycles, it.toString()) }
            }
        }
    }
}

@Composable
private fun Meter(name: String, value: String, part: Float, low: Boolean) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Text(name, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    LinearProgressIndicator({ part.coerceIn(0f, 1f) }, Modifier.fillMaxWidth(), color = if (low) MaterialTheme.colorScheme.error else ProgressIndicatorDefaults.linearColor)
}

@Composable
private fun Line(name: Int, value: String) {
    if (value.isEmpty()) return
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
        Text(stringResource(name), style = MaterialTheme.typography.bodyMedium)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
    }
}

@Composable
private fun RecordRow(model: AppViewModel) {
    val state = model.record
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state) { while (state is Record.On) { now = System.currentTimeMillis(); delay(500) } }
    ListItem(
        modifier = Modifier.clickable(enabled = state !is Record.Busy) { if (state is Record.On) model.stopRecording() else model.startRecording() },
        leadingContent = {
            when (state) {
                Record.Busy -> CircularProgressIndicator(Modifier.size(24.dp))
                is Record.On -> Icon(Icons.Default.Stop, null, tint = MaterialTheme.colorScheme.error)
                else -> Icon(Icons.Default.FiberManualRecord, null, tint = MaterialTheme.colorScheme.error)
            }
        },
        headlineContent = { Text(stringResource(if (state is Record.On) R.string.record_stop else R.string.record)) },
        supportingContent = {
            Text(when (state) {
                Record.Off -> stringResource(R.string.record_about)
                Record.Busy -> stringResource(R.string.record_busy)
                is Record.On -> ((now - state.since).coerceAtLeast(0) / 1000).let { stringResource(R.string.record_on, it / 60, it % 60) }
                is Record.Saved -> stringResource(R.string.record_saved, state.name)
            })
        },
    )
}

// ---- Apps

@Composable
private fun Apps(model: AppViewModel) {
    val context = LocalContext.current
    var search by rememberSaveable { mutableStateOf("") }
    var system by rememberSaveable { mutableStateOf(false) }
    var remove by remember { mutableStateOf<PhoneApp?>(null) }
    Column {
        SearchBox(search) { search = it }
        Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
            FilterChip(!system, { system = false }, { Text(stringResource(R.string.installed_apps)) })
            FilterChip(system, { system = true }, { Text(stringResource(R.string.system_apps)) })
        }
        when (val load = model.apps) {
            Load.Loading -> Busy(stringResource(R.string.loading_apps))
            is Load.Failed -> Empty(problemText(load.problem))
            is Load.Ready -> {
                val rows = remember(load, system, search) {
                    load.value.filter { it.system == system && (it.name.contains(search, true) || it.id.contains(search, true)) }
                        .sortedWith(compareByDescending<PhoneApp> { it.total }.thenBy { it.name.lowercase() })
                }
                if (rows.isEmpty()) Empty(stringResource(R.string.no_apps))
                LazyColumn(Modifier.weight(1f)) {
                    items(rows, key = { it.id }) { app ->
                        var menu by remember { mutableStateOf(false) }
                        val opened = stringResource(R.string.opened, app.name)
                        ListItem(
                            modifier = Modifier.clickable { menu = true },
                            headlineContent = { Text(app.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Text(if (app.size == null) app.id else stringResource(R.string.app_size, Formatter.formatShortFileSize(context, app.size), Formatter.formatShortFileSize(context, app.data ?: 0)),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            trailingContent = {
                                Box {
                                    IconButton({ menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.options, app.name)) }
                                    DropdownMenu(menu, { menu = false }) {
                                        DropdownMenuItem({ Text(stringResource(R.string.open_app)) }, { menu = false; model.act(opened) { it.launch(app.id) } })
                                        if (app.documents) DropdownMenuItem({ Text(stringResource(R.string.files)) }, { menu = false; model.openFiles(app); model.toolPage = ToolPage.FILES })
                                        if (!app.system) DropdownMenuItem({ Text(stringResource(R.string.uninstall)) }, { menu = false; remove = app })
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
    remove?.let { a -> Ask(stringResource(R.string.uninstall_title, a.name), stringResource(R.string.uninstall_text), stringResource(R.string.uninstall), { remove = null }) { model.uninstall(a) } }
}
