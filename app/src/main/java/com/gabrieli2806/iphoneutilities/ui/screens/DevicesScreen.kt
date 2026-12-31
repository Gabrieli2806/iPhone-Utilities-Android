package com.gabrieli2806.iphoneutilities.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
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

@Composable
fun DevicesScreen(model: AppViewModel, phones: List<SavedPhone>?, network: LocalNetworkState, modifier: Modifier) {
    var forget by remember { mutableStateOf<SavedPhone?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var byAddress by rememberSaveable { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) model.importPairing(it) }

    Page(modifier) {
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text(stringResource(R.string.nav_devices), Modifier.padding(top = 20.dp, bottom = 6.dp), style = MaterialTheme.typography.headlineMedium) }
            if (network.blocked) item {
                Notice(stringResource(R.string.network_blocked), stringResource(if (network.opensSettings) R.string.open_settings else R.string.allow), network.fix)
            }
            items(phones.orEmpty(), key = { it.udid }) { p ->
                val online = p.udid in model.online
                Card({ if (online) model.open(p) }, Modifier.fillMaxWidth()) {
                    ListItem(
                        modifier = Modifier.alpha(if (online) 1f else 0.65f),
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = { Icon(Icons.Default.PhoneIphone, null, Modifier.size(32.dp), tint = if (online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) },
                        headlineContent = { Text(p.title) },
                        supportingContent = {
                            Text(when {
                                online -> stringResource(R.string.device_about, p.model, p.ios)
                                model.looking -> stringResource(R.string.looking)
                                else -> stringResource(R.string.device_offline)
                            })
                        },
                        trailingContent = {
                            if (!online && model.looking) CircularProgressIndicator(Modifier.size(24.dp))
                            else IconButton({ forget = p }) { Icon(Icons.Default.Close, stringResource(R.string.forget)) }
                        },
                    )
                }
            }
            if (phones?.isEmpty() == true) item {
                Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                    Icon(Icons.Default.PhoneIphone, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.none_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.none_text), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Column(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                    Button({ adding = true }, Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Text(stringResource(R.string.pair_new), Modifier.padding(start = 8.dp))
                    }
                    if (phones?.any { it.udid !in model.online } == true) TextButton({ byAddress = true }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.connect_by_address)) }
                }
            }
        }
    }

    if (adding) AlertDialog(
        onDismissRequest = { adding = false },
        title = { Text(stringResource(R.string.pair_new)) },
        text = { Text(stringResource(R.string.pair_steps), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton({ adding = false; pick.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.pair_choose)) } },
        dismissButton = { TextButton({ adding = false }) { Text(stringResource(R.string.cancel)) } },
    )
    if (byAddress) {
        var address by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { byAddress = false },
            title = { Text(stringResource(R.string.connect_by_address)) },
            text = {
                OutlinedTextField(address, { address = it.filter { c -> c.isLetterOrDigit() || c in ".:" } }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.address)) }, supportingText = { Text(stringResource(R.string.address_hint)) })
            },
            confirmButton = { TextButton({ byAddress = false; model.connect(address) }, enabled = address.isNotEmpty()) { Text(stringResource(R.string.connect)) } },
            dismissButton = { TextButton({ byAddress = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    forget?.let { p -> Ask(stringResource(R.string.forget_title, p.title), stringResource(R.string.forget_text), stringResource(R.string.forget), { forget = null }) { model.forget(p) } }
}
