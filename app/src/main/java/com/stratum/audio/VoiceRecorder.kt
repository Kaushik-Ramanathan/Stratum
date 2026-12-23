package com.stratum.audio

import android.content.Context
import android.content.Intent
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.io.File

/**
 * Handles physical microphone recording to .m4a audio files,
 * with concurrent on-device Speech-to-Text transcription.
 */
class VoiceRecorder(private val context: Context) {
    companion object {
        const val TAG = "VoiceRecorder"
    }

    private var mediaRecorder: MediaRecorder? = null
    private var currentOutputFile: File? = null
    private var startTime: Long = 0L
    private var isRecording = false

    private var speechRecognizer: SpeechRecognizer? = null
    private var currentTranscript = ""
    private val mainHandler = Handler(Looper.getMainLooper())

    var onTranscriptUpdated: ((String) -> Unit)? = null

    /**
     * Starts recording audio from the phone's microphone
     * and simultaneously initiates speech recognition.
     */
    fun startRecording(): File? {
        if (isRecording) return currentOutputFile

        val audioDir = File(context.cacheDir, "voice_notes").apply { mkdirs() }
        val outputFile = File(audioDir, "voice_${System.currentTimeMillis()}.m4a")
        currentOutputFile = outputFile
        currentTranscript = ""

        try {
            mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(64000)
                setAudioSamplingRate(44100)
                setOutputFile(outputFile.absolutePath)
                prepare()
                start()
            }
            startTime = System.currentTimeMillis()
            isRecording = true
            Log.i(TAG, "Audio recording started -> ${outputFile.absolutePath}")

            // Start on-device speech-to-text listener
            startSpeechRecognition()

            return outputFile
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize MediaRecorder", e)
            mediaRecorder?.release()
            mediaRecorder = null
            isRecording = false
            return null
        }
    }

    private fun startSpeechRecognition() {
        mainHandler.post {
            try {
                if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                    Log.w(TAG, "SpeechRecognizer not available on this device")
                    return@post
                }

                speechRecognizer?.destroy()
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {}
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() {}
                        override fun onError(error: Int) {
                            Log.d(TAG, "SpeechRecognizer code: $error")
                        }
                        override fun onResults(results: Bundle?) {
                            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val text = matches?.firstOrNull() ?: ""
                            if (text.isNotBlank()) {
                                currentTranscript = text
                                onTranscriptUpdated?.invoke(currentTranscript)
                            }
                        }
                        override fun onPartialResults(partialResults: Bundle?) {
                            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val text = matches?.firstOrNull() ?: ""
                            if (text.isNotBlank()) {
                                currentTranscript = text
                                onTranscriptUpdated?.invoke(currentTranscript)
                            }
                        }
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                speechRecognizer?.startListening(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Speech recognition startup error: ${e.message}")
            }
        }
    }

    /**
     * Stops recording and returns: (recordedAudioFile, durationSec, transcript)
     */
    fun stopRecording(): Triple<File?, Int, String> {
        if (!isRecording) return Triple(null, 0, "")

        val durationSec = ((System.currentTimeMillis() - startTime) / 1000).toInt().coerceAtLeast(1)
        val file = currentOutputFile
        val transcript = currentTranscript

        try {
            mediaRecorder?.apply {
                stop()
                release()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping MediaRecorder", e)
        } finally {
            mediaRecorder = null
            isRecording = false
        }

        mainHandler.post {
            try {
                speechRecognizer?.stopListening()
                speechRecognizer?.destroy()
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping SpeechRecognizer", e)
            } finally {
                speechRecognizer = null
            }
        }

        Log.i(TAG, "Recording finished: ${file?.length()} bytes, duration=${durationSec}s, transcript='$transcript'")
        return Triple(file, durationSec, transcript)
    }

    fun cancelRecording() {
        if (!isRecording) return
        try {
            mediaRecorder?.apply {
                stop()
                release()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error canceling MediaRecorder", e)
        } finally {
            mediaRecorder = null
            isRecording = false
            currentOutputFile?.delete()
            currentOutputFile = null
        }

        mainHandler.post {
            try {
                speechRecognizer?.cancel()
                speechRecognizer?.destroy()
            } catch (e: Exception) {
                // ignore
            } finally {
                speechRecognizer = null
            }
        }
    }

    fun isRecording() = isRecording
    fun getElapsedSeconds(): Int = if (isRecording) ((System.currentTimeMillis() - startTime) / 1000).toInt() else 0
}
