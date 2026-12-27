package it.pisolino

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.app.AlarmManager
import android.app.PendingIntent

/** Daily best-effort cleanup; Android may defer inexact alarms to save battery. */
object NapHistoryCleanup {
    private const val REQUEST_CODE = 48048
    private const val INTERVAL_MS = 24L * 60L * 60L * 1000L

    fun schedule(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val intent = PendingIntent.getBroadcast(
            context, REQUEST_CODE, Intent(context, NapHistoryCleanupReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        manager.setInexactRepeating(
            AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + INTERVAL_MS,
            INTERVAL_MS, intent
        )
    }

    fun run(context: Context) {
        SleepState.cleanupExpiredHistory(context)
        androidx.wear.tiles.TileService.getUpdater(context)
            .requestUpdate(PisolinoTileService::class.java)
        schedule(context)
    }
}

class NapHistoryCleanupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        NapHistoryCleanup.run(context)
    }
}
