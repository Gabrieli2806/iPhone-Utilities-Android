package com.gabrieli2806.iphoneutilities.ui.screens

import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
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

/** The photos and downloads, to see and bring; and the documents of the apps that share them, where files also go. */
@Composable
fun FilesScreen(model: AppViewModel, modifier: Modifier, close: () -> Unit) {
    val context = LocalContext.current
    var newestFirst by rememberSaveable { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    // The picker can outlive this folder: what is picked goes to the one it was opened from.
    var target by remember { mutableStateOf<Pair<PhoneApp, String>?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> target?.let { (app, folder) -> model.send(uris, app, folder) } }
    val back = { if (!model.up()) close() }
    BackHandler(onBack = back)
    val folder = (model.files as? Load.Ready)?.value
    val shown = remember(folder, newestFirst) {
        folder?.files.orEmpty().filterNot { it.name.startsWith('.') }.let { l -> if (newestFirst) l.sortedWith(compareByDescending<PhoneFile> { it.isFolder }.thenByDescending { it.modified }) else l }
    }
    val sharing = remember(model.apps) { (model.apps as? Load.Ready)?.value.orEmpty().filter { it.documents && !it.system } }

    Page(modifier) {
        ToolTitle(R.string.files, back) {
            IconButton({ newestFirst = !newestFirst }) {
                if (newestFirst) Icon(Icons.Default.SortByAlpha, stringResource(R.string.sort_by_name)) else Icon(Icons.Default.Schedule, stringResource(R.string.sort_by_date))
            }
            if (folder?.writable == true) IconButton({ delete = true }, enabled = model.marked.isNotEmpty()) { Icon(Icons.Default.DeleteOutline, stringResource(R.string.delete)) }
            IconButton({ model.openFolder(model.folder) }) { Icon(Icons.Default.Refresh, stringResource(R.string.refresh)) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
            FilterChip(model.app0 == null, { model.openFiles(null) }, { Text(stringResource(R.string.media)) })
            sharing.forEach { a -> FilterChip(model.app0?.id == a.id, { model.openFiles(a) }, { Text(a.name) }) }
        }
        Text(model.folder, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.StartEllipsis)
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
            Button({ model.bring(shown.filter { it.name in model.marked }) }, Modifier.weight(1f), enabled = model.marked.isNotEmpty()) {
                Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                Text(if (model.marked.isEmpty()) stringResource(R.string.bring_short) else stringResource(R.string.bring_count, model.marked.size), Modifier.padding(start = 8.dp), maxLines = 1)
            }
            model.app0?.let { app ->
                FilledTonalButton({ target = app to model.folder; pick.launch(arrayOf("*/*")) }, Modifier.weight(1f), enabled = folder?.writable == true) {
                    Icon(Icons.Default.Upload, null, Modifier.size(18.dp))
                    Text(stringResource(R.string.send_here), Modifier.padding(start = 8.dp), maxLines = 1)
                }
            }
        }
        when (val content = model.files) {
            Load.Loading -> Busy(stringResource(R.string.loading_files))
            is Load.Failed -> Empty(problemText(content.problem))
            is Load.Ready -> if (shown.isEmpty()) Empty(stringResource(R.string.folder_empty)) else LazyColumn(Modifier.weight(1f)) {
                items(shown, key = { it.name }) { f ->
                    val row = if (f.isFolder) Modifier.clickable { model.openFolder(model.path(f.name)) }
                    else Modifier.toggleable(f.name in model.marked, role = Role.Checkbox) { on -> model.marked = if (on) model.marked + f.name else model.marked - f.name }
                    ListItem(
                        modifier = row,
                        leadingContent = { if (f.isFolder) Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary) else Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null) },
                        headlineContent = { Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            val date = DateUtils.formatDateTime(context, f.modified, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_ALL)
                            Text(if (f.isFolder) date else "${Formatter.formatShortFileSize(context, f.size)} · $date")
                        },
                        trailingContent = if (f.isFolder) null else ({ Checkbox(f.name in model.marked, null) }),
                    )
                }
            }
        }
    }
    if (delete) Ask(stringResource(R.string.delete_title, model.marked.size), stringResource(R.string.delete_text), stringResource(R.string.delete), { delete = false }) { model.deleteMarked() }
}

@Composable
fun LogScreen(model: AppViewModel, modifier: Modifier, back: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(model.logText, model.logProcess, model.logErrors, owner) {
        // While the filter is being written it is not asked for at every letter.
        delay(400)
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) { model.followLog() }
    }
    val lines = model.log
    val list = rememberLazyListState()
    val atEnd by remember { derivedStateOf { !list.canScrollForward } }
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(list.isScrollInProgress) { if (!list.isScrollInProgress) follow = atEnd }
    LaunchedEffect(lines.lastOrNull()?.id, lines.size) { if (follow && lines.isNotEmpty()) list.scrollToItem(lines.lastIndex) }

    Page(modifier) {
        ToolTitle(R.string.log, back) {
            IconButton({ model.logPaused = !model.logPaused }) { Icon(if (model.logPaused) Icons.Default.PlayArrow else Icons.Default.Pause, stringResource(if (model.logPaused) R.string.log_resume else R.string.log_pause)) }
            IconButton({
                val text = lines.joinToString("\n", transform = LogLine::toString).takeLast(200_000)
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
            }, enabled = lines.isNotEmpty()) { Icon(Icons.Default.Share, stringResource(R.string.log_share)) }
            IconButton({ lines.clear() }) { Icon(Icons.Default.DeleteSweep, stringResource(R.string.log_clear)) }
        }
        SearchBox(model.logText, R.string.log_search) { model.logText = it }
        SearchBox(model.logProcess, R.string.log_process) { model.logProcess = it }
        Row(Modifier.padding(horizontal = 16.dp)) { FilterChip(model.logErrors, { model.logErrors = !model.logErrors }, { Text(stringResource(R.string.log_errors)) }) }
        if (model.logProblem) Text(stringResource(R.string.log_cut), Modifier.padding(16.dp, 4.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        if (lines.isEmpty()) Empty(stringResource(R.string.log_empty))
        LazyColumn(Modifier.weight(1f).padding(top = 4.dp), list) {
            items(lines, key = { it.id }) { l ->
                Text(l.toString(), Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 1.dp), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp,
                    color = if (l.bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
fun CrashesScreen(model: AppViewModel, modifier: Modifier, back: () -> Unit) {
    LaunchedEffect(Unit) { model.loadCrashes() }
    Page(modifier) {
        ToolTitle(R.string.crashes, back)
        when (val load = model.crashes) {
            Load.Loading -> Busy(stringResource(R.string.loading_crashes))
            is Load.Failed -> Empty(problemText(load.problem))
            is Load.Ready -> if (load.value.isEmpty()) Empty(stringResource(R.string.no_crashes)) else LazyColumn(Modifier.weight(1f)) {
                items(load.value) { name ->
                    ListItem(
                        headlineContent = { Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        trailingContent = { IconButton({ model.saveCrash(name) }) { Icon(Icons.Default.Download, stringResource(R.string.bring_named, name)) } },
                    )
                }
            }
        }
    }
}
