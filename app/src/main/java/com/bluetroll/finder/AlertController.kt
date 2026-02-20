package com.bluetroll.finder

import android.content.Context
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.provider.Settings
import kotlin.math.roundToInt

object AlertController {
    private var player: MediaPlayer? = null

    fun playAlert(context: Context, volumeFraction: Float) {
        val appContext = context.applicationContext
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val desired = (max * volumeFraction.coerceIn(0f, 1f)).roundToInt()
        audioManager.setStreamVolume(AudioManager.STREAM_ALARM, desired, 0)

        if (player?.isPlaying == true) return

        val uri: Uri = Settings.System.DEFAULT_ALARM_ALERT_URI
            ?: Settings.System.DEFAULT_NOTIFICATION_URI
        player = MediaPlayer.create(appContext, uri)?.apply {
            isLooping = true
            setAudioStreamType(AudioManager.STREAM_ALARM)
            start()
        }
    }

    fun stopAlert() {
        player?.let {
            if (it.isPlaying) it.stop()
            it.release()
        }
        player = null
    }
}
