package com.gabrieli2806.iphoneutilities.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.gabrieli2806.iphoneutilities.AppViewModel
import com.gabrieli2806.iphoneutilities.R
import com.gabrieli2806.iphoneutilities.engine.LocalNetwork
import com.gabrieli2806.iphoneutilities.engine.PhoneException

/** The page column: centred, and no wider than what is comfortable to read on a tablet or an open foldable. */
@Composable
fun Page(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth(), content = content)
    }
}

@Composable
fun SectionTitle(text: String) = Text(
    text,
    Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
)

/** What went wrong, in the person's words; the bridge's own for what has none. */
@Composable
fun problemText(p: PhoneException): String = when (p.code) {
    "NO_PHONE", "LOST" -> stringResource(R.string.problem_unreachable)
    "NOT_PAIRED" -> stringResource(R.string.problem_not_paired)
    "NO_TUNNEL" -> stringResource(R.string.problem_tunnel)
    "OLD_IOS" -> stringResource(R.string.problem_ios)
    "NO_IMAGE", "OLD_IMAGE", "NO_SERVICE" -> stringResource(R.string.problem_image)
    "CAMERA_IN_USE" -> stringResource(R.string.problem_camera)
    "NO_VIDEO", "LIVE_LOST" -> stringResource(R.string.problem_video)
    "NOT_INSTALLED" -> stringResource(R.string.problem_install, p.message.orEmpty())
    "READ_ONLY_FILES" -> stringResource(R.string.problem_read_only)
    "NO_FOLDER", "NO_DOCUMENTS", "NO_FILE" -> stringResource(R.string.problem_folder)
    "BUSY" -> stringResource(R.string.problem_busy)
    "TIMEOUT" -> stringResource(R.string.problem_timeout)
    "BAD_PAIRING_FILE" -> stringResource(R.string.problem_pairing_file)
    else -> stringResource(R.string.problem_other, p.message.orEmpty())
}

@Composable
fun ProblemDialog(model: AppViewModel) {
    val p = model.problem ?: return
    AlertDialog(
        onDismissRequest = { model.problem = null },
        title = { Text(stringResource(R.string.problem_title)) },
        text = { Text(problemText(p)) },
        confirmButton = { TextButton({ model.problem = null }) { Text(stringResource(R.string.ok)) } },
    )
}

@Composable
fun Ask(title: String, text: String, action: String, close: () -> Unit, confirm: () -> Unit) = AlertDialog(
    onDismissRequest = close,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton({ close(); confirm() }) { Text(action) } },
    dismissButton = { TextButton(close) { Text(stringResource(R.string.cancel)) } },
)

@Composable
fun Busy(text: String) = Column(Modifier.fillMaxWidth().padding(32.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
    CircularProgressIndicator()
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun Empty(text: String) = Text(text, Modifier.fillMaxWidth().padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun Notice(text: String, action: String?, onClick: () -> Unit) = Card(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(text)
        if (action != null) FilledTonalButton(onClick) { Text(action) }
    }
}

@Composable
fun ToolTitle(title: Int, back: () -> Unit, actions: @Composable () -> Unit = {}) =
    Row(Modifier.padding(start = 4.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
        Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        actions()
    }

@Composable
fun SearchBox(text: String, hint: Int = R.string.search_apps, change: (String) -> Unit) = OutlinedTextField(
    text, change, Modifier.fillMaxWidth().padding(16.dp, 8.dp), singleLine = true,
    placeholder = { Text(stringResource(hint)) }, leadingIcon = { Icon(Icons.Default.Search, null) },
    trailingIcon = { if (text.isNotEmpty()) IconButton({ change("") }) { Icon(Icons.Default.Close, stringResource(R.string.clear)) } },
)

fun Context.openUrl(url: String) {
    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: ActivityNotFoundException) { }
}

/** Whether Android blocks the local network, and what asks for it: its prompt, or the app's settings once that no longer shows. */
class LocalNetworkState(val blocked: Boolean, val opensSettings: Boolean, val fix: () -> Unit)

@Composable
fun rememberLocalNetwork(): LocalNetworkState {
    val context = LocalContext.current
    val activity: Activity? = LocalActivity.current
    var blocked by remember { mutableStateOf(LocalNetwork.blocked(context)) }
    var refused by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        blocked = LocalNetwork.blocked(context)
        onPauseOrDispose { }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        blocked = !granted
        refused = !granted && activity?.shouldShowRequestPermissionRationale(LocalNetwork.PERMISSION) != true
    }
    return LocalNetworkState(blocked, refused) {
        if (refused) context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        else ask.launch(LocalNetwork.PERMISSION)
    }
}
