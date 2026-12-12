package com.grinya.voicesampleprep.model

import java.io.File
import java.util.UUID
import com.grinya.voicesampleprep.audio.WavReader

class AudioProject(
    @JvmField var name: String,
    @JvmField var dir: File? = null
) {
    @JvmField var id: String = UUID.randomUUID().toString()
    @JvmField var tracks: MutableList<ProjectTrack> = ArrayList()
    @JvmField var sampleRate: Int = 48000

    /** Длина всего проекта в фреймах (с учетом смещений). */
    fun totalFrames(): Int {
        if (tracks.isEmpty()) return 0
        return tracks.maxOf { track ->
            val clip = track.clip
            val length = if (clip.pcm.isEmpty()) {
                (clip.peaks?.size ?: 0) / 2 * AudioClip.PEAK_BLOCK_SIZE
            } else {
                clip.frameCount()
            }
            track.startOffsetFrames + length
        }
    }

    /** Количество уникальных Lane'ов (строк). */
    fun laneCount(): Int {
        if (tracks.isEmpty()) return 1
        return tracks.maxOf { it.laneIndex } + 1
    }

    /** Найти трек по клипу. */
    fun findTrack(clip: AudioClip?): ProjectTrack? {
        if (clip == null) return null
        return tracks.firstOrNull { it.clip === clip }
    }

    /** Пересчитывает laneIndex так, чтобы они шли подряд (0, 1, 2...), без дырок. */
    fun normalizeLanes() {
        if (tracks.isEmpty()) return

        // Собираем уникальные laneIndex, сортируем их
        val uniqueLanes = tracks.map { it.laneIndex }.distinct().sorted()

        // Создаем маппинг: старый индекс -> новый (0, 1, 2...)
        val laneMap = uniqueLanes.mapIndexed { index, oldLane -> oldLane to index }.toMap()

        // Применяем
        for (track in tracks) {
            track.laneIndex = laneMap[track.laneIndex] ?: 0
        }
    }
    data class TrackSnapshot(
        val clipName: String,
        val startOffsetFrames: Int,
        val laneIndex: Int,
        val isMuted: Boolean,
        val isSolo: Boolean
    )

    fun createSnapshot(): List<TrackSnapshot> {
        return tracks.map {
            TrackSnapshot(
                clipName = it.clip.name,
                startOffsetFrames = it.startOffsetFrames,
                laneIndex = it.laneIndex,
                isMuted = it.isMuted,
                isSolo = it.isSolo
            )
        }
    }

    fun restoreSnapshot(snapshot: List<TrackSnapshot>, projectDir: File) {
        // 1. Удаляем треки, которых НЕТ в снапшоте (для Redo удаления)
        val snapshotNames = snapshot.map { it.clipName }.toSet()
        tracks.removeAll { it.clip.name !in snapshotNames }

        // 2. Восстанавливаем/добавляем треки из снапшота
        for (snap in snapshot) {
            val track = tracks.firstOrNull { it.clip.name == snap.clipName }
            if (track != null) {
                track.startOffsetFrames = snap.startOffsetFrames
                track.laneIndex = snap.laneIndex
                track.isMuted = snap.isMuted
                track.isSolo = snap.isSolo
            } else {
                val file = File(projectDir, snap.clipName)
                if (file.exists()) {
                    try {
                        val r = com.grinya.voicesampleprep.audio.WavReader.read(file)
                        val clip = AudioClip(snap.clipName, r.pcm, r.sampleRate)
                        clip.dir = file
                        clip.loadPeaks()
                        val newTrack = ProjectTrack(clip, snap.startOffsetFrames, snap.laneIndex, 0xFFFFB300.toInt())
                        newTrack.isMuted = snap.isMuted
                        newTrack.isSolo = snap.isSolo
                        tracks.add(newTrack)
                    } catch (e: Exception) {
                        // игнорируем
                    }
                }
            }
        }
    }

}
