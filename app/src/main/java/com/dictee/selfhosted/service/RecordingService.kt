package com.dictee.selfhosted.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.dictee.selfhosted.DicteeApp
import com.dictee.selfhosted.R

/**
 * Service d'enregistrement dédié.
 *
 * C'est un service de premier plan de **type microphone**, actif uniquement
 * pendant la dictée (entre le clic 1 et le clic 2 de la bulle). Le micro est
 * démarré dans [onStartCommand], c'est-à-dire **après** que le service s'est
 * déclaré en premier plan : on évite ainsi toute incohérence sur Android 14+
 * (le type microphone n'est plus déclaré en permanence par la bulle).
 *
 * L'enregistrement réel est délégué à `AudioRecorderManager` (singleton de
 * l'application) ; ce service garantit simplement que le système autorise
 * l'utilisation du micro en arrière-plan.
 */
class RecordingService : Service() {

    companion object {
        const val ACTION_RECORD = "com.dictee.selfhosted.action.RECORD"
        const val CHANNEL_ID = "dictee_recording"
        const val NOTIFICATION_ID = 2

        /**
         * `true` quand `AudioRecord` a réellement démarré. Permet de détecter
         * la course d'un appui très bref (arrêt avant le démarrage effectif du micro).
         */
        @Volatile
        var isRecordingStarted = false
            private set

        /**
         * Démarre le service de premier plan (type microphone) puis l'enregistrement.
         * Le micro est lancé dans `onStartCommand`, après `startForeground`.
         */
        fun startRecording(context: Context) {
            val intent = Intent(context, RecordingService::class.java).apply {
                action = ACTION_RECORD
            }
            ContextCompat.startForegroundService(context, intent)
        }

        /** Arrête l'enregistrement, retourne les échantillons PCM puis stoppe le service. */
        fun stopRecording(context: Context): ShortArray? {
            val app = context.applicationContext as DicteeApp
            isRecordingStarted = false
            val samples = app.audioRecorder.stop()
            context.stopService(Intent(context, RecordingService::class.java))
            return samples
        }

        /** Annule l'enregistrement en cours (sans fichier) et stoppe le service. */
        fun cancelRecording(context: Context) {
            val app = context.applicationContext as DicteeApp
            isRecordingStarted = false
            app.audioRecorder.cancel()
            context.stopService(Intent(context, RecordingService::class.java))
        }
    }

    override fun onCreate() {
        super.onCreate()
        startForegroundCompat()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_RECORD) {
            val app = application as DicteeApp
            // Le service est déjà en premier plan (type microphone) : on lance le micro.
            isRecordingStarted = app.audioRecorder.start(this)
        }
        // Pas de redémarrage automatique : le service ne vit que le temps de la dictée.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat() {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Enregistrement",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Enregistrement de la dictée en cours"
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(channel)

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Yoice")
            .setContentText("Enregistrement en cours…")
            .setSmallIcon(R.drawable.ic_launcher_glyph)
            .setOngoing(true)
            .build()
    }
}
