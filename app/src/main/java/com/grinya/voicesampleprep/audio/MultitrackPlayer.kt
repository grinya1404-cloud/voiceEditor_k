package com.grinya.voicesampleprep.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import com.grinya.voicesampleprep.model.AudioProject
import kotlin.math.max
import kotlin.math.min

class MultitrackPlayer {

    interface Listener {
        fun onPosition(positionMs: Int)
        fun onEnded()
        fun onStateChanged(playing: Boolean)
    }

    private var listener: Listener? = null
    private var project: AudioProject? = null

    private var audioTrack: AudioTrack? = null
    private var streamThread: Thread? = null

    @Volatile private var playing = false
    @Volatile private var currentFrame = 0
    private var totalFrames = 0
    private var sampleRate = 48000
    private var startBufferFrame = 0
    private var shift = 0

    private val ui = Handler(Looper.getMainLooper())
    private val positionTick = object : Runnable {
        override fun run() {
            if (playing && listener != null) {
                val frame = currentFrame
                // Long, иначе currentFrame * 1000 переполняет Int на длинных файлах (>35 сек)
                val positionMs = (frame.toLong() * 1000) / sampleRate
                listener?.onPosition(positionMs.toInt())
                ui.postDelayed(this, 16)
            }
        }
    }

    fun setListener(l: Listener?) {
        listener = l
    }

    fun prepare(project: AudioProject) {
        this.project = project
        this.sampleRate = project.sampleRate
        val minOffset = project.tracks.minOfOrNull { it.startOffsetFrames } ?: 0
        this.shift = if (minOffset < 0) -minOffset else 0
        val maxEnd = project.tracks.maxOfOrNull { it.startOffsetFrames + it.clip.effectiveFrameCount() } ?: 0
        this.totalFrames = maxEnd + shift
    }

    fun playFrom(startFrame: Int) {
        val p = project ?: return
        if (totalFrames <= 0) return

        stop()

        startBufferFrame = startFrame + shift
        playing = true
        currentFrame = startFrame

        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT
        )
        val bufSize = max(minBuf, 65536)

        audioTrack = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        )
        .setAudioFormat(
            AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        )
        .setBufferSizeInBytes(bufSize)
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()

        audioTrack?.play()

        streamThread = Thread {
            val chunkFrames = 4800 // 0.1 секунды (4800 кадров)
            var bufferFrame = startBufferFrame
            val hasSolo = p.tracks.any { it.isSolo }

            while (playing && bufferFrame < totalFrames) {
                val chunkEnd = min(bufferFrame + chunkFrames, totalFrames)
                val chunkLen = chunkEnd - bufferFrame
                if (chunkLen <= 0) break

                val chunk = FloatArray(chunkLen * 2)

                for (track in p.tracks) {
                    if (hasSolo && !track.isSolo) continue
                    if (track.isMuted && !track.isSolo) continue

                    val trackStart = track.startOffsetFrames + shift
                    val trackEnd = trackStart + track.clip.effectiveFrameCount()

                    val overlapStart = max(bufferFrame, trackStart)
                    val overlapEnd = min(chunkEnd, trackEnd)

                    if (overlapStart < overlapEnd) {
                        val trackOffset = overlapStart - trackStart
                        val framesToRead = overlapEnd - overlapStart
                        val pcm = track.clip.readPcm(trackOffset, trackOffset + framesToRead)

                        val destOffset = (overlapStart - bufferFrame) * 2
                        for (i in 0 until pcm.size step 2) {
                            if (destOffset + i + 1 < chunk.size) {
                                chunk[destOffset + i] += pcm[i]
                                chunk[destOffset + i + 1] += pcm[i + 1]
                            }
                        }
                    }
                }

                // Нормализация
                var maxAmp = 0f
                for (v in chunk) {
                    val a = kotlin.math.abs(v)
                    if (a > maxAmp) maxAmp = a
                }
                if (maxAmp > 1.0f) {
                    val mul = 1.0f / maxAmp
                    for (i in chunk.indices) chunk[i] *= mul
                }

                // Пишем в AudioTrack
                val t = audioTrack ?: break
                var written = 0
                while (written < chunk.size && playing) {
                    val w = t.write(chunk, written, chunk.size - written, AudioTrack.WRITE_BLOCKING)
                    if (w < 0) break
                    written += w
                }

                // Позиция для отображения: bufferFrame уже в глобальных координатах с shift
                currentFrame = bufferFrame - shift
                bufferFrame = chunkEnd
            }

            // Ждем, пока AudioTrack проиграет остаток
            if (playing) {
                val remainingFrames = audioTrack?.playbackHeadPosition ?: 0
                // (Упрощенно: ждем немного)
                Thread.sleep(100)
            }

            if (playing) {
                playing = false
                ui.post {
                    listener?.onStateChanged(false)
                    listener?.onEnded()
                }
            }
        }
        streamThread?.start()

        listener?.onStateChanged(true)
        ui.post(positionTick)
    }

    fun pause() {
        if (!playing) return
        playing = false
        audioTrack?.pause()
        ui.removeCallbacks(positionTick)
        listener?.onStateChanged(false)
    }

    fun stop() {
        playing = false
        ui.removeCallbacks(positionTick)
        streamThread?.let {
            try {
                it.join(500)
            } catch (e: InterruptedException) {
            }
        }
        streamThread = null
        audioTrack?.stop()
        audioTrack?.release()
        audioTrack = null
        currentFrame = 0
        listener?.onStateChanged(false)
    }

    fun seekToFrame(frame: Int) {
        val wasPlaying = playing
        stop()
        currentFrame = frame
        if (wasPlaying) {
            playFrom(frame) // playFrom сам прибавит shift
        }
        // Когда не играет — не уведомляем listener через onPosition (теряется точность мс↔кадры на длинных файлах).
        // Playhead выставляется вызывающим кодом напрямую в wave?.setPlayheadFrame.
    }

    fun getCurrentFrame(): Int = currentFrame
    fun isPlaying(): Boolean = playing
    fun release() {
        stop()
        listener = null
    }
}
