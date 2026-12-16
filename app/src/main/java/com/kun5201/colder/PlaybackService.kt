package com.kun5201.colder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import kotlin.concurrent.thread

/** 通知栏媒体控制：前台服务 + MediaSession，按钮广播回 MainActivity 执行。 */
class PlaybackService : Service() {

    companion object {
        const val ACTION_UPDATE = "com.kun5201.colder.UPDATE"
        const val ACTION_STOP = "com.kun5201.colder.STOP"
        const val ACTION_CMD = "com.kun5201.colder.CMD"
        const val EXTRA_CMD = "cmd"
        private const val CHANNEL = "colder_playback"
        private const val NOTIF_ID = 1001
    }

    private var session: MediaSession? = null
    private var coverBmp: Bitmap? = null
    private var coverUrl = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "播放控制", NotificationManager.IMPORTANCE_LOW))
        session = MediaSession(this, "colder").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = sendCmd("play")
                override fun onPause() = sendCmd("pause")
                override fun onSkipToNext() = sendCmd("next")
                override fun onSkipToPrevious() = sendCmd("prev")
                override fun onStop() = sendCmd("stop")
                override fun onSeekTo(pos: Long) {
                    sendBroadcast(Intent(ACTION_CMD).setPackage(packageName)
                        .putExtra(EXTRA_CMD, "seek").putExtra("pos", pos))
                }
            })
            isActive = true
        }
    }

    private fun sendCmd(cmd: String) {
        sendBroadcast(Intent(ACTION_CMD).setPackage(packageName).putExtra(EXTRA_CMD, cmd))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val title = intent?.getStringExtra("title") ?: "colder"
                val singer = intent?.getStringExtra("singer") ?: ""
                val cover = intent?.getStringExtra("cover") ?: ""
                val playing = intent?.getBooleanExtra("playing", false) ?: false
                val pos = intent?.getLongExtra("pos", 0) ?: 0
                val dur = intent?.getLongExtra("dur", 0) ?: 0
                updateSession(title, singer, playing, pos, dur)
                startForeground(NOTIF_ID, buildNotification(title, singer, playing))
                if (cover.isNotEmpty() && cover != coverUrl) {
                    coverUrl = cover
                    thread {
                        try {
                            val bmp = BitmapFactory.decodeStream(java.net.URL(cover).openStream())
                            if (bmp != null) {
                                coverBmp = bmp
                                updateSession(title, singer, playing, pos, dur)
                                val nm = getSystemService(NotificationManager::class.java)
                                nm.notify(NOTIF_ID, buildNotification(title, singer, playing))
                            }
                        } catch (_: Exception) {}
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun updateSession(title: String, singer: String, playing: Boolean, pos: Long, dur: Long) {
        val s = session ?: return
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, singer)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, dur)
        coverBmp?.let { meta.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        s.setMetadata(meta.build())
        s.setPlaybackState(PlaybackState.Builder()
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                pos, if (playing) 1f else 0f)
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP)
            .build())
    }

    private fun actionIntent(cmd: String, code: Int): PendingIntent {
        val intent = Intent(ACTION_CMD).setPackage(packageName).putExtra(EXTRA_CMD, cmd)
        return PendingIntent.getBroadcast(this, code, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun buildNotification(title: String, singer: String, playing: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, CHANNEL)
            .setContentTitle(title)
            .setContentText(singer)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openIntent)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(playing)
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_media_previous, "上一首", actionIntent("prev", 1)).build())
            .addAction(Notification.Action.Builder(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "暂停" else "播放",
                actionIntent(if (playing) "pause" else "play", 2)).build())
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_media_next, "下一首", actionIntent("next", 3)).build())
            .setStyle(Notification.MediaStyle()
                .setMediaSession(session?.sessionToken)
                .setShowActionsInCompactView(0, 1, 2))
        coverBmp?.let { builder.setLargeIcon(it) }
        return builder.build()
    }

    override fun onDestroy() {
        session?.isActive = false
        session?.release()
        super.onDestroy()
    }
}
