package org.cygnusx1.eeremote.remote

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import org.cygnusx1.eeremote.protocol.PhoneMessage

/** Records for the TV's voice search: [PhoneMessage.VOICE_SAMPLE_RATE], one channel, 16 bits. */
fun interface Microphone {
    /** Records for as long as it's collected. Ends with an [IOException] when the microphone can't be had. */
    fun record(): Flow<ByteArray>
}

/** Needs the permission to record audio, asked for by the screen before the voice search starts. */
class DeviceMicrophone : Microphone {
    @SuppressLint("MissingPermission")
    override fun record(): Flow<ByteArray> = flow {
        val smallest = AudioRecord.getMinBufferSize(PhoneMessage.VOICE_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, PhoneMessage.VOICE_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(smallest, BUFFER_SIZE),
            )
        } catch (e: IllegalArgumentException) {
            throw IOException("No microphone", e)
        }
        try {
            if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IOException("The microphone is not available")
            recorder.startRecording()
            val chunk = ByteArray(CHUNK_SIZE)
            while (currentCoroutineContext().isActive) {
                val count = recorder.read(chunk, 0, chunk.size)
                if (count <= 0) throw IOException("Recording ended: $count")
                emit(chunk.copyOf(count))
            }
        } finally {
            recorder.release()
        }
    }.buffer().flowOn(Dispatchers.IO)

    private companion object {
        /** What Google's remote sends at once: 6 ms */
        const val CHUNK_SIZE = 200
        const val BUFFER_SIZE = 64_000
    }
}
