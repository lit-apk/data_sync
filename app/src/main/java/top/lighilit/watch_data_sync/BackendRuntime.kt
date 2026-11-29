package top.lighilit.watch_data_sync

import android.content.Context
import org.json.JSONObject

/** Process-wide backend shared by the UI and the short-lived daemon service. */
internal object BackendRuntime {
    private var instance: Instance? = null
    private var uiAttached = false

    @Synchronized
    fun get(context: Context): Instance {
        return instance ?: Instance(context.applicationContext).also { instance = it }
    }

    @Synchronized
    fun stop() {
        if (uiAttached) return
        instance?.close()
        instance = null
    }

    @Synchronized
    fun attachUi() {
        uiAttached = true
    }

    @Synchronized
    fun detachUi() {
        uiAttached = false
    }

    internal class Instance(context: Context) {
        val controller = DataSyncController(context) { source, error -> onError(CrashReporter.format(source, error)) }
        val transfer = FileTransferModule(
            context = context,
            controller = controller,
            historyStore = ReadingHistoryStore(context),
            preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE),
            onStatus = {},
            onError = {}
        )

        var onStatus: (String) -> Unit = {}
        var onError: (String) -> Unit = {}

        init {
            controller.onAction = { request ->
                WatchDisplay.fromMessage(request)?.let { transfer.watchDisplay = it }
                BackendDaemonService.touch(context)
            }
            controller.registerActionCallback("backend_start") { }
            controller.registerActionCallback("protocol") { request ->
                val compatible = request.optString("version") == PROTOCOL_VERSION
                controller.sendJson(
                    JSONObject().put("type", "protocol").put("version", PROTOCOL_VERSION).put("compatible", compatible)
                ) { result -> if (result != "sent") onStatus(result) }
            }
            controller.registerActionCallback("next") { transfer.sendNextPart() }
            controller.registerActionCallback("skip_images") { transfer.skipImagesAndSendNext() }
            controller.registerActionCallback("previous") { transfer.sendPreviousPart() }
            controller.registerActionCallback("reset") { transfer.reset() }
            controller.registerActionCallback("received") { onStatus("watch_displayed") }
            controller.registerActionCallback("history_list") { transfer.sendHistory() }
            controller.registerActionCallback("history_open") { transfer.openHistoryFromWatch(it) }
            transfer.onStatus = { onStatus(it) }
            transfer.onError = { onError(it) }
            controller.connect(onStatus = { onStatus(it) })
        }

        internal fun close() {
            controller.close()
            transfer.shutdown()
        }
    }
}
