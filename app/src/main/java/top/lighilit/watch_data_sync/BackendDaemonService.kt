package top.lighilit.watch_data_sync

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Receives watch actions without requiring the Compose activity to be visible.
 * It is deliberately non-sticky and stops after inactivity; the watch's one-shot
 * backend_start action refreshes this window when the app is opened.
 */
internal class BackendDaemonService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val stopRunnable = Runnable { stopSelf() }

    override fun onCreate() {
        super.onCreate()
        BackendRuntime.get(this)
        scheduleStop()
        active = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        scheduleStop()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(stopRunnable)
        if (active === this) active = null
        BackendRuntime.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun scheduleStop() {
        handler.removeCallbacks(stopRunnable)
        handler.postDelayed(stopRunnable, IDLE_TIMEOUT_MS)
    }

    companion object {
        private const val IDLE_TIMEOUT_MS = 15 * 60 * 1000L
        private var active: BackendDaemonService? = null

        fun start(context: Context) {
            context.startService(Intent(context, BackendDaemonService::class.java))
        }

        fun touch(context: Context) {
            active?.scheduleStop() ?: start(context)
        }
    }
}
