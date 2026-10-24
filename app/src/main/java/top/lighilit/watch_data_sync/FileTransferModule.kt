package top.lighilit.watch_data_sync

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Owns the file-transfer and source-opening state and logic, decoupled from the UI.
 *
 * [status] and [errorTrace] are written back to the screen via [onStatus] and [onError] so the
 * composable stays the single source of truth for what the user sees.
 */
internal class FileTransferModule(
    private val context: Context,
    private val controller: DataSyncController,
    private val historyStore: ReadingHistoryStore,
    private val preferences: android.content.SharedPreferences,
    private val onStatus: (String) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val resources get() = context.resources

    // Transfer state.
    var reader by mutableStateOf<Reader?>(null)
    var activeHistoryId by mutableStateOf<String?>(null)
    var activeChapter by mutableStateOf(0)
    var activeSource by mutableStateOf<TextSource?>(null)
    var activeFormat by mutableStateOf<DocumentFormat?>(null)
    var watchDisplay by mutableStateOf(WatchDisplay.DEFAULT)
    var remoteHistoryRequest by mutableStateOf(false)
    var selectedLabel by mutableStateOf<String?>(null)

    // Source-opening dialogs.
    var chapterDialog by mutableStateOf<List<TextChapter>?>(null)
    var chapterDialogAction by mutableStateOf<((TextChapter) -> Unit)?>(null)
    var backendDialog by mutableStateOf<List<DocumentFormat>?>(null)
    var backendDialogAction by mutableStateOf<((DocumentFormat) -> Unit)?>(null)

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun shutdown() {
        ioExecutor.shutdownNow()
    }

    private fun historyLimit() = preferences.getInt(HISTORY_LIMIT_KEY, 10)
    private fun chunkSize() = preferences.getInt(CHUNK_SIZE_KEY, FileTransfer.DEFAULT_CHUNK_SIZE)

    private fun statusRes(resId: Int, vararg args: Any) = resources.getString(resId, *args)

    private fun positionText(reader: Reader, offset: Int, through: Boolean = false): String {
        val (phrase, value) = reader.describe(offset, through)
        return resources.getString(phrase, value)
    }

    fun errorText(error: Throwable): String = when (error) {
        is OpenLocalFileException -> resources.getString(R.string.failed_open_local_file, error.name)
        else -> error.message ?: error.javaClass.simpleName
    }

    // ------------------------------------------------------------------ transfer

    fun sendHistory() {
        val items = JSONArray()
        historyStore.load().forEach { entry ->
            items.put(JSONObject().put("id", entry.id).put("name", entry.name.substringAfterLast('/')))
        }
        controller.sendJson(
            JSONObject().put("type", "history_list").put("items", items)
        ) { result ->
            if (result != "sent") onStatus(statusRes(R.string.history_send_failed, result))
        }
    }

    fun sendHistoryError(message: String) {
        controller.sendJson(
            JSONObject().put("type", "history_error").put("message", message)
        ) { result ->
            onStatus(if (result == "sent") message else statusRes(R.string.history_error_send_failed, result))
        }
    }

    private fun handleSentPart(reader: Reader, part: FileTransfer.Part, result: String) {
        if (result == "sent") {
            reader.markSent()
            activeHistoryId?.let {
                historyStore.updatePosition(it, part.startOffset, activeChapter, historyLimit())
            }
            val position = positionText(reader, reader.currentOffset, through = true)
            onStatus(statusRes(if (reader.isComplete) R.string.sent_complete else R.string.sent_next, position))
        } else {
            onStatus(result)
            if (remoteHistoryRequest) {
                remoteHistoryRequest = false
                sendHistoryError(statusRes(R.string.send_content_failed, result))
            }
        }
    }

    /**
     * Sends [part] with [images]; [onResult] gets "sent" or an error. [offerSkip] is
     * only true for forward paging (the skip button looks at the parts after this one).
     */
    private fun sendPartWithImages(
        reader: Reader,
        part: FileTransfer.Part,
        images: List<ReadingImage>,
        offerSkip: Boolean,
        onResult: (String) -> Unit
    ) {
        if (images.isEmpty()) {
            controller.sendText(part.text, onResult)
            return
        }
        // Content keys name the image files on the watch: a different picture always gets a
        // different path. Index-based names repeated across files/launches, and the watch's
        // <image> showed its cached old picture for a reused path.
        val keys = images.map { WatchImageEncoder.contentKey(it.bytes) }
        fun sendImage(imageIndex: Int) {
            if (imageIndex >= images.size) {
                val page = JSONArray()
                images.forEachIndexed { index, image ->
                    page.put(
                        JSONObject().put("type", "image").put("id", index).put("available", image.bytes.isNotEmpty())
                            .put("alt", image.alt).put("width", image.width).put("height", image.height)
                            .put("key", keys[index])
                    )
                }
                page.put(JSONObject().put("type", "text").put("content", part.text))
                // Page ends with an image and more image-only pages follow: let the watch skip them.
                val skipImages = offerSkip && reader.skipImages && part.text.isEmpty() && reader.nextIsImageOnly()
                controller.sendJson(JSONObject().put("type", "page").put("items", page).put("skipImages", skipImages), onResult)
                return
            }
            val image = images[imageIndex]
            // Multiple of 3 so base64 chunks carry no padding; ~8 KB per bridge message.
            val chunkSize = 6 * 1024
            fun sendChunk(offset: Int) {
                if (offset >= image.bytes.size) {
                    sendImage(imageIndex + 1)
                    return
                }
                val end = minOf(offset + chunkSize, image.bytes.size)
                controller.sendImageChunk(imageIndex, keys[imageIndex], offset, image.bytes.size, image.bytes.copyOfRange(offset, end)) { result ->
                    if (result == "sent") {
                        sendChunk(end)
                    } else {
                        controller.sendText(part.text, onResult)
                    }
                }
            }
            sendChunk(0)
        }
        sendImage(0)
    }

    /** Prepares [part]'s images off the main thread, then sends the page (forward or back). */
    private fun sendPart(reader: Reader, part: FileTransfer.Part, offerSkip: Boolean, onResult: (String) -> Unit) {
        if (preferences.getBoolean(SKIP_ALL_IMAGES_KEY, false)) {
            controller.sendText(part.text, onResult)
            return
        }
        val display = watchDisplay
        val maxImageBytes = imageLimitBytes(context)
        val reducePercent = imageReducePercent(context)
        // Image extraction and re-encoding are slow; keep them off the main thread.
        ioExecutor.execute {
            val prepared = runCatching {
                reader.imagesAt(part.startOffset).map { image ->
                    WatchImageEncoder.encode(image, display, maxImageBytes, reducePercent) ?: image.copy(bytes = ByteArray(0))
                }
            }
            mainHandler.post {
                prepared.onFailure {
                    onError(CrashReporter.format("Preparing page images", it))
                    controller.sendText(part.text, onResult)
                }.onSuccess { images -> sendPartWithImages(reader, part, images, offerSkip, onResult) }
            }
        }
    }

    fun sendNextPart() {
        val reader = reader ?: run {
            onStatus(statusRes(R.string.no_active_transfer))
            return
        }
        val part = reader.nextPart() ?: run {
            val source = activeSource
            if (source == null || !source.chaptered) {
                onStatus(statusRes(R.string.no_unsent_content))
                return
            }
            // Current chapter is finished: continue with the next chapter.
            onStatus(statusRes(R.string.preparing_next_chapter))
            val current = activeChapter
            ioExecutor.execute {
                val next = runCatching { source.chapters().firstOrNull { it.index > current } }
                mainHandler.post {
                    next.onFailure {
                        onError(CrashReporter.format("Opening next chapter", it))
                        onStatus(statusRes(R.string.next_chapter_failed, errorText(it)))
                    }.onSuccess { chapter ->
                        if (chapter == null) {
                            onStatus(statusRes(R.string.end_of_book))
                            return@onSuccess
                        }
                        this.reader = Reader(source, activeFormat ?: DocumentFormats.forName(selectedLabel.orEmpty()), chunkSize(), 0, chapter.index)
                        activeChapter = chapter.index
                        sendNextPart()
                    }
                }
            }
            return
        }
        sendPart(reader, part, offerSkip = true) { result -> handleSentPart(reader, part, result) }
    }

    fun sendPreviousPart() {
        val reader = reader ?: run {
            onStatus(statusRes(R.string.no_active_transfer))
            return
        }
        runCatching { reader.previousPart() }
            .onSuccess { part ->
                if (part == null) {
                    onStatus(statusRes(R.string.first_page))
                    return@onSuccess
                }
                // Same path as forward paging, so a previous page keeps its images.
                sendPart(reader, part, offerSkip = false) { result ->
                    if (result == "sent") {
                        reader.markPreviousSent()
                        activeHistoryId?.let {
                            historyStore.updatePosition(it, part.startOffset, activeChapter, historyLimit())
                        }
                        onStatus(statusRes(R.string.sent_from, positionText(reader, part.startOffset)))
                    } else {
                        onStatus(result)
                    }
                }
            }
            .onFailure { error ->
                onStatus(statusRes(R.string.open_failed, errorText(error)))
            }
    }

    fun startTransfer(
        source: TextSource,
        format: DocumentFormat,
        label: String,
        length: Int? = null,
        offset: Int = 0,
        historyId: String? = null,
        chapter: Int = 0
    ) {
        reader = Reader(source, format, chunkSize(), offset, chapter)
        activeFormat = format
        activeSource = source
        activeHistoryId = historyId
        activeChapter = chapter
        selectedLabel = label
        val reader = reader ?: return
        onStatus(
            statusRes(
                R.string.sending_from,
                positionText(reader, if (length == null) offset else offset.coerceIn(0, length))
            )
        )
        sendNextPart()
    }

    fun reset() {
        reader = null
        activeHistoryId = null
        selectedLabel = null
        remoteHistoryRequest = false
        onStatus(statusRes(R.string.transfer_reset))
    }

    fun skipImagesAndSendNext() {
        reader?.takeIf { it.skipImages }?.skipImageOnlyParts()
        sendNextPart()
    }

    // ------------------------------------------------------------- source opening

    fun openSource(
        source: TextSource,
        format: DocumentFormat,
        label: String,
        offset: Int = 0,
        historyId: String? = null,
        chapter: Int = 0,
        chooseChapter: Boolean = false
    ) {
        if (!source.chaptered) {
            startTransfer(source, format, label, offset = offset, historyId = historyId)
            return
        }
        onStatus(statusRes(R.string.preparing_epub))
        ioExecutor.execute {
            runCatching {
                source.chapters()
            }
                .onSuccess { chapters ->
                    mainHandler.post {
                        if (chapters.isNotEmpty() && (historyId == null || chooseChapter)) {
                            chapterDialog = chapters
                            chapterDialogAction = { selected ->
                                chapterDialog = null
                                chapterDialogAction = null
                                onStatus(statusRes(R.string.preparing_chapter))
                                historyId?.let {
                                    historyStore.updatePosition(it, 0, selected.index, historyLimit())
                                }
                                startTransfer(source, format, label, offset = 0, historyId = historyId, chapter = selected.index)
                            }
                        } else {
                            startTransfer(source, format, label, offset = offset, historyId = historyId, chapter = chapter)
                        }
                    }
                }
                .onFailure { error ->
                    mainHandler.post { onStatus(statusRes(R.string.open_failed, errorText(error))) }
                }
        }
    }

    fun resume(entry: ReadingHistory) {
        runCatching { historyStore.format(entry).let { it to historyStore.source(entry, it) } }
            .onSuccess { (format, source) ->
                openSource(source, format, entry.name, offset = entry.offset, historyId = entry.id, chapter = entry.chapter)
            }
            .onFailure { onStatus(statusRes(R.string.open_failed, errorText(it))) }
    }

    /** Adds a picked file to history with the chosen backend and opens it (call off the main thread). */
    fun addAndOpen(uri: Uri, name: String, format: DocumentFormat, forceBackup: Boolean = false) {
        runCatching {
            val backupOnSend = preferences.getBoolean(BACKUP_ON_SEND_KEY, false) || forceBackup
            val entry = historyStore.addUri(uri, name, backupOnSend, historyLimit(), backend = format.id)
            val source = historyStore.source(entry, format)
            mainHandler.post {
                onHistoryChanged()
                openSource(source, format, entry.name, offset = entry.offset, historyId = entry.id, chooseChapter = true)
            }
        }.onFailure { error ->
            mainHandler.post { onStatus(statusRes(R.string.file_read_failed, errorText(error))) }
        }
    }

    /**
     * Opens a file chosen in the picker or handed over by another app. Other apps grant
     * only temporary access; when it cannot be kept, the file is backed up so the history
     * entry still opens later.
     */
    fun openPicked(uri: Uri) {
        ioExecutor.execute {
            runCatching {
                val persisted = runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }.isSuccess
                val name = historyStore.displayName(uri)
                val backends = DocumentFormats.backendsFor(historyStore.mimeType(uri, name))
                if (backends.size > 1) {
                    // Several backends can open this type: ask first (before the chapter dialog).
                    mainHandler.post {
                        backendDialog = backends
                        backendDialogAction = { format ->
                            backendDialog = null
                            backendDialogAction = null
                            ioExecutor.execute { addAndOpen(uri, name, format, forceBackup = !persisted) }
                        }
                    }
                } else {
                    addAndOpen(uri, name, backends.firstOrNull() ?: DocumentFormats.forName(name), forceBackup = !persisted)
                }
            }.onFailure { error ->
                mainHandler.post { onStatus(statusRes(R.string.file_read_failed, errorText(error))) }
            }
        }
    }

    /** Called by the screen when the history list changes (e.g. after a delete). */
    var onHistoryChanged: () -> Unit = {}

    fun openHistoryFromWatch(request: JSONObject) {
        val id = request.optString("id")
        val entry = historyStore.load().firstOrNull { it.id == id }
        if (entry == null) {
            sendHistoryError(statusRes(R.string.history_missing))
        } else {
            runCatching { historyStore.format(entry).let { it to historyStore.source(entry, it) } }
                .onSuccess { (format, source) ->
                    remoteHistoryRequest = true
                    openSource(source, format, entry.name, offset = entry.offset, historyId = entry.id, chapter = entry.chapter)
                }
                .onFailure { sendHistoryError(statusRes(R.string.history_open_failed, entry.name, errorText(it))) }
        }
    }
}
