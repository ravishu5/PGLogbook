package org.mdpeds.logbook.ui.update

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import org.mdpeds.logbook.data.update.AppUpdate
import org.mdpeds.logbook.data.update.AppUpdater
import org.mdpeds.logbook.data.update.UpdateState
import java.io.File
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class UpdateViewModel @Inject constructor(private val updater: AppUpdater) : ViewModel() {
    val state = updater.state
    val currentVersion: String get() = updater.currentVersion

    fun checkOnStart() {
        viewModelScope.launch { updater.checkOnStart() }
    }

    fun download(update: AppUpdate) {
        viewModelScope.launch { updater.download(update) }
    }

    fun dismiss() = updater.dismiss()
    fun canInstall() = updater.canInstall()
    fun installIntent(apk: File) = updater.installIntent(apk)
    fun permissionIntent() = updater.installPermissionIntent()
}

/** App-wide update dialog: offers a newer GitHub release, downloads it and hands it to the system installer. */
@Composable
fun UpdatePrompt() {
    val vm: UpdateViewModel = hiltViewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.checkOnStart() }

    fun install(apk: File) = context.startActivity(vm.installIntent(apk))
    // Returning from "Install unknown apps" settings: continue straight to the installer once allowed.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val s = vm.state.value
        if (s is UpdateState.ReadyToInstall && vm.canInstall()) install(s.apk)
    }

    when (val s = state) {
        UpdateState.Idle -> Unit
        is UpdateState.Available -> AlertDialog(
            onDismissRequest = vm::dismiss,
            title = { Text("Update available") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Version ${s.update.versionName} is ready (you have ${vm.currentVersion})${sizeLabel(s.update.sizeBytes)}. Your data stays on this device.")
                    releaseNotes(s.update.notes)?.let { notes ->
                        Text("What's new", style = MaterialTheme.typography.titleSmall)
                        Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                            Text(notes, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = { Button(onClick = { vm.download(s.update) }, modifier = Modifier.testTag("updateNow")) { Text("Update now") } },
            dismissButton = { TextButton(onClick = vm::dismiss) { Text("Later") } },
        )
        is UpdateState.Downloading -> AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text("Downloading update") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Version ${s.update.versionName}")
                    val p = s.progress
                    if (p == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {},
        )
        is UpdateState.ReadyToInstall -> AlertDialog(
            onDismissRequest = vm::dismiss,
            title = { Text("Ready to install") },
            text = {
                Text(
                    if (vm.canInstall()) "Android will ask you to confirm the update. Your logbook data is kept."
                    else "Android needs your permission once: allow PG Logbook to install updates on the next screen, then return here.",
                )
            },
            confirmButton = {
                Button(onClick = { if (vm.canInstall()) install(s.apk) else permission.launch(vm.permissionIntent()) }) {
                    Text(if (vm.canInstall()) "Install" else "Allow and install")
                }
            },
            dismissButton = { TextButton(onClick = vm::dismiss) { Text("Later") } },
        )
        is UpdateState.Failed -> AlertDialog(
            onDismissRequest = vm::dismiss,
            title = { Text("Update failed") },
            text = { Text(s.message) },
            confirmButton = { Button(onClick = { vm.download(s.update) }) { Text("Try again") } },
            dismissButton = { TextButton(onClick = vm::dismiss) { Text("Close") } },
        )
    }
}

private fun sizeLabel(bytes: Long): String =
    if (bytes <= 0) "" else String.format(Locale.ROOT, " · %.1f MB", bytes / 1_048_576.0)

/** GitHub's generated notes end with a changelog link that means nothing to app users. */
internal fun releaseNotes(raw: String?): String? =
    raw?.lines()
        ?.filterNot { it.trim().startsWith("**Full Changelog**") }
        ?.joinToString("\n") { it.removePrefix("## ").removePrefix("### ").replace("**", "") }
        ?.trim()
        ?.ifBlank { null }
