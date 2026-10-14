package top.lighilit.watch_data_sync

import android.app.ActivityOptions
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import org.json.JSONObject
import androidx.activity.ComponentActivity
import androidx.core.content.IntentCompat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import top.lighilit.watch_data_sync.ui.theme.Watch_data_syncTheme

class MainActivity : ComponentActivity() {
    /** File handed over by another app ("Open with" / "Share"), not yet opened. */
    private val incoming = mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashReporter.install(applicationContext)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // On recreation (e.g. rotation) the launch intent is the same; it was already opened.
        if (savedInstanceState == null) incoming.value = intent.documentUri()
        setContent {
            Watch_data_syncTheme {
                DataSyncScreen(incoming.value) { incoming.value = null }
            }
        }
    }

    /** singleTop: a second "Open with" while running arrives here instead of a new activity. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.documentUri()?.let { incoming.value = it }
    }
}

/** The document of an ACTION_VIEW ("Open with") or ACTION_SEND ("Share") intent. */
private fun Intent.documentUri(): Uri? = when (action) {
    Intent.ACTION_VIEW -> data
    Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(this, Intent.EXTRA_STREAM, Uri::class.java)
    else -> null
}

private val DOCUMENT_MIME_TYPES: Array<String>
    get() = DocumentFormats.pickerTypes()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DataSyncScreen(incomingUri: Uri? = null, onIncomingHandled: () -> Unit = {}) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val preferences = remember { context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE) }
    val historyStore = remember { ReadingHistoryStore(context.applicationContext) }
    var status by remember { mutableStateOf(resources.getString(R.string.connecting)) }
    var history by remember { mutableStateOf(historyStore.load()) }
    var historyEditMode by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var editOffset by remember { mutableStateOf("") }
    var editChapter by remember { mutableStateOf(0) }
    var editName by remember { mutableStateOf("") }
    var editSource by remember { mutableStateOf("") }
    var editBackup by remember { mutableStateOf(false) }
    var deleteEntry by remember { mutableStateOf<ReadingHistory?>(null) }
    var errorTrace by rememberSaveable { mutableStateOf(CrashReporter.consumeLastCrash(context)) }
    var editBackend by remember { mutableStateOf("") }
    var editBackends by remember { mutableStateOf<List<DocumentFormat>>(emptyList()) }
    var editChapters by remember { mutableStateOf<List<TextChapter>>(emptyList()) }
    var editChapterExpanded by remember { mutableStateOf(false) }
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    var input by rememberSaveable { mutableStateOf("") }
    val controller = remember {
        DataSyncController(context.applicationContext) { source, throwable ->
            errorTrace = CrashReporter.format(source, throwable)
        }
    }
    val transfer = remember {
        FileTransferModule(
            context = context.applicationContext,
            controller = controller,
            historyStore = historyStore,
            preferences = preferences,
            onStatus = { status = it },
            onError = { errorTrace = it },
        )
    }
    transfer.onHistoryChanged = { history = historyStore.load() }

    fun historyLimit() = preferences.getInt(HISTORY_LIMIT_KEY, 10)
    fun chunkSize() = preferences.getInt(CHUNK_SIZE_KEY, FileTransfer.DEFAULT_CHUNK_SIZE)

    /**
     * Chapter list for the history editor's picker. Page-numbered formats (PDF read as
     * text) get none, so the editor shows a page-number field like the image PDF backend.
     */
    fun editorChapters(format: DocumentFormat, read: () -> List<TextChapter>): List<TextChapter> =
        if (format.positionUnit == PositionUnit.PAGE_CHAPTER) emptyList() else read()

    /** Backend currently selected in the history editor for [entry]. */
    fun editFormat(entry: ReadingHistory): DocumentFormat =
        editBackends.firstOrNull { it.id == editBackend } ?: historyStore.format(entry)

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) transfer.openPicked(uri)
    }

    // A file from another app: show the File tab and open it like a picked file.
    LaunchedEffect(incomingUri) {
        val uri = incomingUri ?: return@LaunchedEffect
        selectedTab = 1
        transfer.openPicked(uri)
        onIncomingHandled()
    }

    val editFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            editSource = uri.toString()
            editName = historyStore.displayName(uri)
            // The new file may be another type: offer its backends, keeping the choice if valid.
            editBackends = DocumentFormats.backendsFor(historyStore.mimeType(uri, editName))
            val format = editBackends.firstOrNull { it.id == editBackend } ?: DocumentFormats.forMime(historyStore.mimeType(uri, editName))
            editBackend = format.id
            editChapters = runCatching { editorChapters(format) { historyStore.source(uri, editName, format).chapters() } }
                .getOrElse { emptyList() }
        }
    }

    SideEffect {
        // Every watch action carries contentWidth/pixelRatio; reading them from any action
        // (not only the handshake) keeps a restarted phone app from using stale sizes.
        controller.onAction = { request ->
            WatchDisplay.fromMessage(request)?.let { transfer.watchDisplay = it }
        }
        controller.registerActionCallback("protocol") { request ->
            val compatible = request.optString("version") == PROTOCOL_VERSION
            controller.sendJson(
                JSONObject().put("type", "protocol").put("version", PROTOCOL_VERSION).put("compatible", compatible)
            ) { result -> if (result != "sent") status = resources.getString(R.string.protocol_failed, result) }
        }
        controller.registerActionCallback("next") { transfer.sendNextPart() }
        controller.registerActionCallback("skip_images") { transfer.skipImagesAndSendNext() }
        controller.registerActionCallback("previous") { transfer.sendPreviousPart() }
        controller.registerActionCallback("reset") { transfer.reset() }
        controller.registerActionCallback("received") {
            status = resources.getString(R.string.watch_displayed)
        }
        controller.registerActionCallback("history_list") { transfer.sendHistory() }
        controller.registerActionCallback("history_open") { request ->
            transfer.openHistoryFromWatch(request)
        }
    }

    // Re-checked on every resume, so returning from the system dialog clears the warning.
    var backgroundUnrestricted by remember { mutableStateOf(BackgroundAccess.isUnrestricted(context)) }
    LifecycleResumeEffect(Unit) {
        backgroundUnrestricted = BackgroundAccess.isUnrestricted(context)
        onPauseOrDispose { }
    }

    DisposableEffect(controller) {
        controller.connect(onStatus = { status = it })
        onDispose {
            controller.close()
            transfer.shutdown()
        }
    }

    transfer.chapterDialog?.let { chapters ->
        AlertDialog(
            onDismissRequest = {
                transfer.chapterDialog = null
                transfer.chapterDialogAction = null
            },
            title = { Text(stringResource(R.string.select_chapter)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    chapters.forEach { item ->
                        Button(
                            onClick = { transfer.chapterDialogAction?.invoke(item) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("${item.index + 1}. ${item.title}") }
                    }
                }
            },
            confirmButton = {}
        )
    }

    transfer.backendDialog?.let { backends ->
        AlertDialog(
            onDismissRequest = {
                transfer.backendDialog = null
                transfer.backendDialogAction = null
            },
            title = { Text(stringResource(R.string.select_backend)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    backends.forEach { format ->
                        Button(
                            onClick = { transfer.backendDialogAction?.invoke(format) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(stringResource(format.description)) }
                    }
                }
            },
            confirmButton = {}
        )
    }

    errorTrace?.let { trace ->
        AlertDialog(
            onDismissRequest = { errorTrace = null },
            title = { Text(stringResource(R.string.data_sync_error)) },
            text = { Text(trace, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                Button(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Data Sync traceback", trace))
                    Toast.makeText(context, resources.getString(R.string.traceback_copied), Toast.LENGTH_SHORT).show()
                }) { Text(stringResource(R.string.copy)) }
            },
            dismissButton = { Button(onClick = { errorTrace = null }) { Text(stringResource(R.string.dismiss)) } }
        )
    }

    deleteEntry?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleteEntry = null },
            title = { Text(stringResource(R.string.delete_history)) },
            text = { Text(entry.name) },
            confirmButton = {
                Button(onClick = {
                    historyStore.delete(entry.id)
                    history = historyStore.load()
                    if (transfer.activeHistoryId == entry.id) transfer.activeHistoryId = null
                    editingId = null
                    historyEditMode = false
                    deleteEntry = null
                    status = resources.getString(R.string.history_deleted)
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { Button(onClick = { deleteEntry = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(R.string.app_name),
                        Modifier.clickable {
                            val intent = Intent(context, BuildInfoActivity::class.java)
                            context.startActivity(
                                intent,
                                ActivityOptions.makeCustomAnimation(
                                    context, R.anim.slide_in_left, R.anim.slide_out_right
                                ).toBundle()
                            )
                        }
                    )
                },
                actions = {
                    IconButton(onClick = {
                        context.startActivity(Intent(context, SettingsActivity::class.java))
                    }) {
                        Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings))
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            PrimaryTabRow(selectedTabIndex = selectedTab) {
                    listOf(stringResource(R.string.tab_text), stringResource(R.string.tab_file)).forEachIndexed { index, label ->
                        Tab(selectedTab == index, { selectedTab = index }, text = { Text(label) })
                    }
                }
                Column(
                    Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (selectedTab == 0) {
                        OutlinedTextField(
                            input,
                            { input = it },
                            Modifier.fillMaxWidth().height(260.dp),
                            label = { Text(stringResource(R.string.text_to_send)) },
                            minLines = 7
                        )
                        Button(
                            onClick = {
                                transfer.startTransfer(
                                    StringTextSource(input),
                                    DocumentFormats.forMime(MimeType.TEXT),
                                    resources.getString(R.string.text_input),
                                    input.length
                                )
                            },
                            enabled = input.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(stringResource(R.string.submit)) }
                    } else {
                        // Without background access the watch stops paging once the phone locks.
                        if (!backgroundUnrestricted) {
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        stringResource(R.string.background_restricted),
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        stringResource(R.string.background_how_to),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Button(
                                        onClick = { BackgroundAccess.request(context) },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text(stringResource(R.string.allow_background)) }
                                }
                            }
                        }
                        Button(
                            onClick = { filePicker.launch(DOCUMENT_MIME_TYPES) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(stringResource(R.string.send_file)) }
                        transfer.selectedLabel?.let { Text(stringResource(R.string.active_document, it)) }
                        transfer.reader?.let {
                            Text(stringResource(it.positionUnit.value, it.positionUnit.display(it.currentOffset, chunkSize(), it.chapter)))
                        }
                        HistoryView(
                            history = history,
                            editMode = historyEditMode,
                            editingId = editingId,
                            editOffset = editOffset,
                            chunkSize = chunkSize(),
                            editName = editName,
                            editSource = editSource,
                            editBackup = editBackup,
                            onEntryClick = transfer::resume,
                            onCollapse = { editingId = null; editChapterExpanded = false },
                            onEdit = { entry ->
                                editingId = entry.id
                                val format = historyStore.format(entry)
                                editBackend = format.id
                                editBackends = DocumentFormats.backendsFor(historyStore.mimeType(entry))
                                editOffset = format.positionUnit.display(entry.offset, chunkSize(), entry.chapter).toString()
                                editChapter = entry.chapter
                                editName = entry.name
                                editSource = entry.source
                                editBackup = entry.backedUp
                                editChapters = runCatching { editorChapters(format) { historyStore.source(entry, format).chapters() } }
                                    .getOrElse { emptyList() }
                                editChapterExpanded = false
                            },
                            onHeaderAction = {
                                if (!historyEditMode) {
                                    historyEditMode = true
                                } else {
                                    val entry = history.firstOrNull { it.id == editingId }
                                    if (entry == null) {
                                        historyEditMode = false
                                    } else {
                                        val offset = editOffset.toIntOrNull()
                                            ?.let { editFormat(entry).positionUnit.toOffset(it, chunkSize()) }
                                        if (offset == null) {
                                            status = resources.getString(R.string.offset_invalid)
                                        } else runCatching {
                                            val unit = editFormat(entry).positionUnit
                                            // Page-numbered chapters (PDF as text): the typed page is the chapter.
                                            val chapter = if (unit == PositionUnit.PAGE_CHAPTER) editOffset.toInt() - 1 else editChapter
                                            val selectedOffset = editChapters.getOrNull(chapter)?.startOffset ?: offset
                                            historyStore.update(
                                                entry.copy(offset = selectedOffset, chapter = chapter),
                                                editName,
                                                editSource,
                                                editBackup,
                                                historyLimit(),
                                                backend = editBackend
                                            )
                                        }.onSuccess {
                                            history = historyStore.load()
                                            editingId = null
                                            historyEditMode = false
                                            status = resources.getString(R.string.history_saved)
                                        }.onFailure { status = resources.getString(R.string.history_save_failed, transfer.errorText(it)) }
                                    }
                                }
                            },
                            onOffsetChange = { if (it.all(Char::isDigit)) editOffset = it },
                            editChapter = editChapter,
                            editChapters = editChapters,
                            editBackends = editBackends,
                            editBackend = editBackend,
                            onBackendChange = { id ->
                                val entry = history.firstOrNull { it.id == editingId }
                                val format = editBackends.firstOrNull { it.id == id }
                                if (entry != null && format != null) {
                                    editBackend = id
                                    // Chapters depend on the backend; re-read them for the edited file.
                                    editChapters = runCatching {
                                        editorChapters(format) {
                                            if (editSource == entry.source) historyStore.source(entry, format).chapters()
                                            else historyStore.source(Uri.parse(editSource), editName, format).chapters()
                                        }
                                    }.getOrElse { emptyList() }
                                    editOffset = format.positionUnit.display(entry.offset, chunkSize(), entry.chapter).toString()
                                }
                            },
                            positionUnitOf = { historyStore.format(it).positionUnit },
                            editPositionUnit = history.firstOrNull { it.id == editingId }?.let { editFormat(it).positionUnit }
                                ?: PositionUnit.CHARACTER,
                            editChapterExpanded = editChapterExpanded,
                            onChapterChange = { editChapter = it; editChapterExpanded = false },
                            onChapterToggle = { editChapterExpanded = !editChapterExpanded },
                            onNameChange = { editName = it },
                            onBackupChange = { editBackup = it },
                            onChoosePath = { editFilePicker.launch(DOCUMENT_MIME_TYPES) },
                            onDelete = { deleteEntry = it }
                        )
                    }
                }
        }
    }
}
