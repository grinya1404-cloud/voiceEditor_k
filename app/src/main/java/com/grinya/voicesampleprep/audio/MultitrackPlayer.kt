package com.grinya.voicesampleprep.audio

import android.util.Log
import com.grinya.voicesampleprep.model.AudioProject
import kotlin.math.max

class MultitrackPlayer {
    private val player = AudioPlayer()
    private var isPrepared = false

    fun setListener(l: AudioPlayer.Listener) {
        player.setListener(l)
    }

fun prepare(project: AudioProject) {
        val minOffset = project.tracks.minOfOrNull { it.startOffsetFrames } ?: 0
        val shift = if (minOffset < 0) -minOffset else 0

        val maxEnd = project.tracks.maxOfOrNull { it.startOffsetFrames + it.clip.frameCount() } ?: 0
        val totalFrames = maxEnd + shift
        if (totalFrames <= 0) return

        val mixed = FloatArray(totalFrames * 2) // первые shift*2 сэмплов — нули

        val hasSolo = project.tracks.any { it.isSolo }

        for (track in project.tracks) {
            if (hasSolo && !track.isSolo) continue
            if (track.isMuted && !track.isSolo) continue

            val pcm = track.clip.pcm
            // НЕ добавляем shift к startOffsetFrames
            val start = track.startOffsetFrames + shift // <-- сдвигаем на shift
            for (i in 0 until pcm.size step 2) {
                val destIdx = (start * 2) + i
                if (destIdx + 1 < mixed.size) {
                    mixed[destIdx] += pcm[i]
                    mixed[destIdx + 1] += pcm[i + 1]
                }
            }
        }

        // Нормализация
        var maxAmp = 0f
        for (v in mixed) {
            val a = kotlin.math.abs(v)
            if (a > maxAmp) maxAmp = a
        }
        if (maxAmp > 1.0f) {
            val mul = 1.0f / maxAmp
            for (i in mixed.indices) mixed[i] *= mul
        }

        player.setPcm(mixed)
        player.setPlayRange(0, totalFrames)
        isPrepared = true
    }

    fun play() {
        if (isPrepared) player.play()
    }

    fun pause() {
        player.pause()
    }

    fun stop() {
        player.stop()
    }

    fun seekToFrame(frame: Int) {
        player.seekToFrame(frame)
    }

    fun getCurrentFrame(): Int = player.getCurrentFrame()
    fun isPlaying(): Boolean = player.isPlaying()
    fun release() = player.release()
}
