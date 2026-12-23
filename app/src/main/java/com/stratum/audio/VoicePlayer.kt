package com.stratum.audio

import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Handles playing recorded .m4a audio voice notes via MediaPlayer.
 */
class VoicePlayer {
    companion object {
        const val TAG = "VoicePlayer"
    }

    private var mediaPlayer: MediaPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var fallbackStopRunnable: Runnable? = null

    private val _playingMessageId = MutableStateFlow<String?>(null)
    val playingMessageId: StateFlow<String?> = _playingMessageId.asStateFlow()

    fun play(messageId: String, filePath: String?, durationSec: Int = 3) {
        if (_playingMessageId.value == messageId) {
            stop()
            return
        }

        stop()

        if (filePath.isNullOrBlank() || !File(filePath).exists()) {
            Log.w(TAG, "Audio file unavailable for message: $messageId")
            _playingMessageId.value = messageId
            val runnable = Runnable {
                if (_playingMessageId.value == messageId) {
                    _playingMessageId.value = null
                }
            }
            fallbackStopRunnable = runnable
            mainHandler.postDelayed(runnable, (durationSec * 1000L).coerceAtLeast(2000L))
            return
        }

        try {
            mediaPlayer = MediaPlayer().apply {
                setDataSource(filePath)
                setOnCompletionListener { mp ->
                    _playingMessageId.value = null
                    runCatching { mp.release() }
                    mediaPlayer = null
                }
                setOnErrorListener { mp, _, _ ->
                    _playingMessageId.value = null
                    runCatching { mp.release() }
                    mediaPlayer = null
                    true
                }
                prepare()
                start()
            }
            _playingMessageId.value = messageId
            Log.i(TAG, "Playing audio for message $messageId from $filePath")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to play audio $filePath", e)
            runCatching { mediaPlayer?.release() }
            _playingMessageId.value = null
            mediaPlayer = null
        }
    }

    fun stop() {
        fallbackStopRunnable?.let { mainHandler.removeCallbacks(it) }
        fallbackStopRunnable = null
        try {
            mediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
        } catch (_: Exception) {
            // ignore
        } finally {
            mediaPlayer = null
            _playingMessageId.value = null
        }
    }

    fun isPlaying(messageId: String): Boolean = _playingMessageId.value == messageId
}
