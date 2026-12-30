package com.mody.translator

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

/** Records the microphone to a small AAC file, which uploads quickly even on a slow network. */
class Recorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private val file = File(context.cacheDir, "speech.aac")

    fun start(onLimit: () -> Unit) {
        cancel()
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            r.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(16_000)
            r.setAudioEncodingBitRate(48_000)
            r.setMaxDuration(MAX_MS)
            r.setOutputFile(file.absolutePath)
            r.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) onLimit()
            }
            r.prepare()
            r.start()
            recorder = r
        } catch (e: Exception) {
            r.release()
            throw e
        }
    }

    /** Loudness since the last call, from 0 to 1. */
    fun level(): Float = try {
        ((recorder?.maxAmplitude ?: 0) / 12_000f).coerceIn(0f, 1f)
    } catch (e: IllegalStateException) {
        0f
    }

    /** Returns the recording, or null when it was too short to hold any sound. */
    fun finish(): ByteArray? {
        val r = recorder ?: return null
        recorder = null
        return try {
            r.stop()
            file.readBytes().takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            null
        } finally {
            r.release()
            file.delete()
        }
    }

    fun cancel() {
        finish()
    }

    companion object {
        const val MIME_TYPE = "audio/aac"
        private const val MAX_MS = 120_000
    }
}
