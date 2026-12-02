package com.example.alarmpintar

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

class AlarmService : Service() {

    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var enhancer: LoudnessEnhancer? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getIntExtra(EXTRA_ID, -1) ?: -1
        val alarm = AlarmStore.get(this, id)

        // Wajib dipanggil cepat setelah startForegroundService
        ServiceCompat.startForeground(
            this, NOTIF_ID, buildNotification(id, alarm?.label),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        )
        if (alarm == null) { stopSelf(); return START_NOT_STICKY }

        release()
        AiClient.refillIfLow(applicationContext) // isi ulang simpanan soal AI di latar belakang

        if (id != TEST_ID) {
            if (alarm.days.isEmpty()) AlarmStore.upsert(this, alarm.copy(enabled = false))
            else AlarmScheduler.schedule(this, alarm) // jadwalkan kemunculan berikutnya
        }

        startSound(alarm)
        if (alarm.vibrate) startVibrate()
        handler.postDelayed({ stopSelf() }, alarm.autoStopMinutes * 60_000L)
        return START_NOT_STICKY
    }

    private fun startSound(a: Alarm) {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        try {
            val am = getSystemService(AudioManager::class.java)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (e: Exception) { }
        val vol = a.volume / 100f

        fun make(uri: Uri): MediaPlayer? {
            val mp = MediaPlayer()
            return try {
                mp.setAudioAttributes(attrs)
                mp.setDataSource(this, uri)
                mp.isLooping = true
                mp.setVolume(vol, vol)
                mp.prepare()
                mp.start()
                mp
            } catch (e: Exception) {
                mp.release()
                null
            }
        }

        player = a.soundUri?.let { make(Uri.parse(it)) }
            ?: make(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))

        // Penguat suara: menambah gain di atas volume maksimum (satuan millibel)
        if (a.boostDb > 0) {
            player?.let {
                try {
                    enhancer = LoudnessEnhancer(it.audioSessionId).apply {
                        setTargetGain(a.boostDb * 100)
                        enabled = true
                    }
                } catch (e: Exception) { }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun startVibrate() {
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
        vibrator = getSystemService(Vibrator::class.java)
        vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 500), 0), attrs)
    }

    private fun release() {
        handler.removeCallbacksAndMessages(null)
        try { enhancer?.release() } catch (e: Exception) { }
        enhancer = null
        player?.let {
            try { it.stop() } catch (e: Exception) { }
            it.release()
        }
        player = null
        vibrator?.cancel()
        vibrator = null
    }

    private fun buildNotification(id: Int, label: String?): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Alarm", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
            }
        )
        val pi = PendingIntent.getActivity(
            this, id, AlarmActivity.intent(this, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (label.isNullOrBlank()) "Alarm" else label)
            .setContentText("Ketuk untuk mematikan alarm")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .build()
    }

    override fun onDestroy() {
        release()
        sendBroadcast(Intent(ACTION_STOPPED).setPackage(packageName))
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "alarm_channel"
        private const val NOTIF_ID = 1001
        const val ACTION_STOPPED = "com.example.alarmpintar.ALARM_STOPPED"

        fun intent(ctx: Context, id: Int) =
            Intent(ctx, AlarmService::class.java).putExtra(EXTRA_ID, id)

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, AlarmService::class.java))
        }
    }
}
