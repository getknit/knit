package app.getknit.knit.ptt

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.getknit.knit.MainActivity
import app.getknit.knit.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Holds the microphone's foreground state while the hardware PTT button is armed (GitHub #71). Android lets a
 * background press open the microphone only from a foreground service started while Knit was on screen (P9 probe,
 * 2026-12-13), so [arm] is called from Knit's own UI and nothing else: no boot receiver, deep link, intent extra or
 * notification action arms, re-arms or retargets it, and it is never sticky (a restart would be a background start,
 * whose microphone reads silence).
 *
 * Not exported. Its one notification action, Disarm, is an immutable intent to this component. The notification is
 * private on the lock screen: its public version says only that the button is armed, never whom it talks to.
 *
 * Every way it ends ([onDestroy]: a disarm, a limit, the Task Manager's Stop, a system stop) cancels a capture in
 * progress through [PttSession.serviceStopping].
 */
class PttService :
    LifecycleService(),
    KoinComponent {
    private val session: PttSession by inject()
    private val appScope: CoroutineScope by inject()
    private var watching = false

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        super.onStartCommand(intent, flags, startId)
        // First, always: a started foreground service that stops before claiming the state is a crash.
        if (!claim(PttLinkState.IDLE)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_DISARM) {
            lifecycleScope.launch {
                session.disarm()
                stop()
            }
            return START_NOT_STICKY
        }
        if (!watching) {
            watching = true
            lifecycleScope.launch {
                if (!session.arm()) {
                    Log.w(TAG, "no button paired")
                    stop()
                    return@launch
                }
                combine(session.armed, session.linkState, ::Pair).collect { (armed, link) ->
                    if (armed) claim(link) else stop()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Outlives this service's own scope, which is cancelled with it: the capture must still be cancelled.
        appScope.launch { session.serviceStopping() }
        super.onDestroy()
    }

    private fun stop() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // Posts (or updates) the armed notification under the microphone's foreground state; false when Android refused it
    // (RECORD_AUDIO or BLUETOOTH_CONNECT revoked, or a start that was not from the foreground).
    private fun claim(link: PttLinkState): Boolean {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.ptt_notif_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val title = getString(R.string.ptt_notif_armed)
        val text = getString(notifText(link))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), FLAGS)
        val disarm = PendingIntent.getService(this, 1, Intent(this, PttService::class.java).setAction(ACTION_DISARM), FLAGS)
        val public =
            NotificationCompat
                .Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_mesh)
                .setContentTitle(title)
                .build()
        val notification =
            NotificationCompat
                .Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_mesh)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(public)
                .setContentIntent(open)
                .addAction(0, getString(R.string.ptt_notif_disarm), disarm)
                .build()
        val type =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "armed state refused: ${e.message}")
            false
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException: started from the background.
            Log.w(TAG, "armed state refused: ${e.message}")
            false
        }
    }

    companion object {
        private const val TAG = "PttService"
        private const val CHANNEL = "ptt_armed"
        private const val NOTIFICATION_ID = 7_100
        private const val ACTION_DISARM = "app.getknit.knit.ptt.DISARM"
        private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        /** What the armed notification says while the button's link stands at [link]. */
        @StringRes
        internal fun notifText(link: PttLinkState): Int =
            when (link) {
                PttLinkState.CONNECTED -> R.string.ptt_notif_connected

                PttLinkState.NO_SLOT -> R.string.ptt_notif_no_slot

                PttLinkState.SLOT_FREED -> R.string.ptt_notif_slot_freed

                PttLinkState.IDLE, PttLinkState.DIALING, PttLinkState.WAITING, PttLinkState.NEEDS_PAIRING, PttLinkState.FAILED,
                -> R.string.ptt_notif_waiting
            }

        /** Arms the paired button. Call only from Knit's own UI, while it is on screen. */
        fun arm(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, PttService::class.java))
        }

        /** Disarms it from Knit's own UI. */
        fun disarm(context: Context) {
            context.startService(Intent(context, PttService::class.java).setAction(ACTION_DISARM))
        }
    }
}
