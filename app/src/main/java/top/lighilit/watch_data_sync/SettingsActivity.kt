package top.lighilit.watch_data_sync

import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import top.lighilit.watch_data_sync.ui.theme.Watch_data_syncTheme

internal const val PREFERENCES = "data_sync_settings"
internal const val CHUNK_SIZE_KEY = "chunk_size"
internal const val HISTORY_LIMIT_KEY = "history_limit"
internal const val BACKUP_ON_SEND_KEY = "backup_on_send"
internal const val SKIP_ALL_IMAGES_KEY = "skip_all_images"

private data class NumberSetting(
    val key: String,
    val labelRes: Int,
    val rangeRes: Int,
    val default: Int,
    val max: Int,
    val min: Int = 1,
)

private val NUMBER_SETTINGS = listOf(
    NumberSetting(CHUNK_SIZE_KEY, R.string.max_characters, R.string.message_size_range, FileTransfer.DEFAULT_CHUNK_SIZE, 10_000),
    NumberSetting(HISTORY_LIMIT_KEY, R.string.history_entries, R.string.history_count_range, 10, 100),
    NumberSetting(CACHE_SIZE_KEY, R.string.cache_size, R.string.cache_size_range, DEFAULT_CACHE_SIZE_MB, 512),
    NumberSetting(IMAGE_SIZE_KEY, R.string.image_size, R.string.image_size_range, DEFAULT_IMAGE_SIZE_KB, 10_240),
    NumberSetting(IMAGE_REDUCE_KEY, R.string.image_reduce, R.string.image_reduce_range, DEFAULT_IMAGE_REDUCE_PERCENT, 100),
)
private data class BooleanSetting(
    val key: String,
    val labelRes: Int,
    val default: Boolean = false,
)
private val BOOLEAN_SETTINGS = listOf(
    BooleanSetting(BACKUP_ON_SEND_KEY, R.string.backup_when_sending),
    BooleanSetting(SKIP_ALL_IMAGES_KEY, R.string.skip_all_images),
)

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            Watch_data_syncTheme {
                SettingsScreen(onBack = { finish() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val resources = LocalResources.current
    val preferences = remember { context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE) }
    val historyStore = remember { ReadingHistoryStore(context.applicationContext) }
    var status by remember { mutableStateOf("") }
    var savedValues by rememberSaveable {
        mutableStateOf(
             NUMBER_SETTINGS.associate { it.key to preferences.getInt(it.key, it.default) as Any } +
            BOOLEAN_SETTINGS.associate { it.key to preferences.getBoolean(it.key, it.default) as Any }
        )
    }
    // SnapshotStateMap: in-place index-set is observable per entry, so no map rebuild on each edit.
    val values = remember { SnapshotStateMap<String, Any>().apply { putAll(savedValues) } }
    var showLeaveDialog by rememberSaveable { mutableStateOf(false) }
    val controller = remember { DataSyncController(context.applicationContext) }

    val hasUnsavedChanges = values != savedValues

    fun showAndToast(msg: String) {
        status = msg
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    fun saveSettings(): Boolean {
        val prefEdit = preferences.edit()
        for (setting in NUMBER_SETTINGS) {
            fun numberSetStatus() {
                showAndToast(resources.getString(setting.rangeRes, setting.min, setting.max))
            }
            val any = values[setting.key]
            // was Int on initial, String if modified via TextField Input widget
            val value = if (any is Int) {
                any as Int
            } else {
                (any as String).toIntOrNull()?.apply {
                    assert(this is Int)
                    values[setting.key] = this
                } ?: run {
                    // XXX:invalid_int
                    // if cannot parse as Int, keep type in `values` still as String
                    //   see `fun changesUnsaved` for how to handle
                    numberSetStatus()
                    return false
                }
            }
            if (value !in setting.min..setting.max) {
                numberSetStatus()
                return false
            }
            prefEdit.putInt(setting.key, value)
        }
        for (setting in BOOLEAN_SETTINGS) {
            prefEdit.putBoolean(setting.key, values[setting.key] as Boolean)
        }
        prefEdit.apply()
        savedValues = values.toMap()
        historyStore.trim(values[HISTORY_LIMIT_KEY] as Int)
        showAndToast(resources.getString(R.string.settings_saved))
        return true
    }

    fun changesUnsaved(): Boolean {
        for (setting in NUMBER_SETTINGS) {
            val any = values[setting.key]
            if (any is String) {
                // XXX:invalid_int
                // see `fun saveSettings` above, String meant cannot parse, which implies it's modified
                return true
            }
            val eq = (any as Int) == (savedValues[setting.key] as Int)
            if (!eq) return true
        }
        for (setting in BOOLEAN_SETTINGS) {
            val eq = (values[setting.key] as Boolean) == (savedValues[setting.key] as Boolean)
            if (!eq) return true
        }
        return false
    }

    fun requestLeave() {
        val hasUnsavedChanges = changesUnsaved()
        if (hasUnsavedChanges) showLeaveDialog = true else onBack()
    }

    BackHandler { requestLeave() }

    // Re-checked on every resume, so returning from the system dialog updates the status.
    var unrestricted by remember { mutableStateOf(BackgroundAccess.isUnrestricted(context)) }
    LifecycleResumeEffect(Unit) {
        unrestricted = BackgroundAccess.isUnrestricted(context)
        onPauseOrDispose { }
    }

    DisposableEffect(controller) {
        controller.connect({ status = it }, registerMessages = false)
        onDispose { controller.close() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings)) },
                navigationIcon = {
                    IconButton(onClick = { requestLeave() }) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (status.isNotEmpty()) Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(
                onClick = {
                    controller.requestPermission({ status = it }, registerMessages = false)
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.authorize_watch)) }
            // The watch can only page while the phone is locked if the app is not restricted.
            Text(
                stringResource(if (unrestricted) R.string.background_unrestricted else R.string.background_restricted),
                color = if (unrestricted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
            )
            if (BackgroundAccess.isXiaomi()) {
                // On Xiaomi, request() opens the Battery saver page, so it can also change it back.
                BackgroundButton(
                    unrestricted,
                    R.string.allow_background, { BackgroundAccess.request(context) },
                    R.string.change_allow_background, { BackgroundAccess.request(context) }
                )
            } else {
                // Elsewhere the exemption dialog only grants; changing it later needs the
                // app's settings page.
                BackgroundButton(
                    unrestricted,
                    R.string.allow_background, { BackgroundAccess.request(context) },
                    R.string.open_app_settings, { BackgroundAccess.openAppSettings(context) }
                )
            }
            NUMBER_SETTINGS.forEach { setting ->
                SettingsNumberField(stringResource(setting.labelRes), values[setting.key].toString()) {
                    values[setting.key] = it
                }
            }
            BOOLEAN_SETTINGS.forEach { setting ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(setting.labelRes))
                    Checkbox(values[setting.key] as Boolean,
                        { values[setting.key] = it }
                    )
                }
            }
            Button(
                onClick = { saveSettings() },
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.save_settings)) }
        }
    }

    if (showLeaveDialog) {
        AlertDialog(
            onDismissRequest = { showLeaveDialog = false },
            title = { Text(stringResource(R.string.save_changes)) },
            text = { Text(stringResource(R.string.settings_modified)) },
            confirmButton = {
                Button(onClick = {
                    if (saveSettings()) onBack()
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                Button(onClick = onBack) { Text(stringResource(R.string.discard)) }
            }
        )
    }
}

/** Background-access button: filled while restricted ([allow]), outlined once allowed ([change]). */
@Composable
private fun BackgroundButton(
    unrestricted: Boolean,
    @StringRes allowLabel: Int,
    allow: () -> Unit,
    @StringRes changeLabel: Int,
    change: () -> Unit
) {
    if (unrestricted) {
        OutlinedButton(onClick = change, modifier = Modifier.fillMaxWidth()) { Text(stringResource(changeLabel)) }
    } else {
        Button(onClick = allow, modifier = Modifier.fillMaxWidth()) { Text(stringResource(allowLabel)) }
    }
}

@Composable
private fun SettingsNumberField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true
    )
}
