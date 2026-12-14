package com.grinya.voicesampleprep.model

import com.grinya.voicesampleprep.audio.WavReader
import java.io.File
import java.io.IOException

object ProjectManager {

    fun loadProject(dir: File, name: String = dir.name): AudioProject {
        val project = AudioProject(name, dir)
        val files = dir.listFiles { f -> f.isFile && f.name.lowercase().endsWith(".wav") } ?: return project
        files.sortBy { it.name }

        // Читаем сохранённые состояния
        val savedStates = readProjectState(File(dir, "project.json"))

        val laneMap = mutableMapOf<String, Int>()
        var maxLane = -1

        for (f in files) {
            // Не грузим PCM, создаем клип с пустым массивом
            val clip = AudioClip(f.name, FloatArray(0), 48000)
            clip.dir = f
            clip.generatePeaksFromFile() // Загружаем/генерируем пики

            val baseName = f.nameWithoutExtension
            val prefix = baseName.substringBeforeLast('_', baseName)

            val savedState = savedStates[f.name]
            val lane = savedState?.lane ?: run {
                laneMap.getOrPut(prefix) {
                    maxLane++
                    maxLane
                }
            }
            if (lane > maxLane) maxLane = lane

            val offset = savedState?.offset ?: 0
            val track = ProjectTrack(clip, offset, lane, colorForLane(lane))

            if (savedState != null) {
                track.isMuted = savedState.isMuted
                track.isSolo = savedState.isSolo
            }

            project.tracks.add(track)
        }

        project.sampleRate = project.tracks.firstOrNull()?.clip?.sampleRate ?: 48000
        project.normalizeLanes() // <-- Пересчитываем дорожки
        return project
    }

    private fun colorForLane(lane: Int): Int {
        val colors = intArrayOf(
            0xFFFFB300.toInt(), // Янтарный
            0xFF4FC3F7.toInt(), // Голубой
            0xFF4CAF50.toInt(), // Зеленый
            0xFFF44336.toInt(), // Красный
            0xFF9C27B0.toInt()  // Фиолетовый
        )
        return colors[lane % colors.size]
    }
    /** Превращает одиночный клип в проект (создает папку и перемещает туда WAV). */
    @Throws(IOException::class)
    fun createProjectFromClip(clip: AudioClip, projectName: String): AudioProject {
        val srcWav = clip.dir ?: throw IOException("Нет файла у клипа")
        val parentDir = srcWav.parentFile ?: throw IOException("Нет родительской папки")

        val projectDir = File(parentDir, "${projectName}_Project")
        android.util.Log.d("PROJECT", "Создаем папку: ${projectDir.absolutePath}")

        if (!projectDir.exists()) {
            val created = projectDir.mkdirs()
            android.util.Log.d("PROJECT", "mkdirs result: $created")
            if (!created) throw IOException("Не удалось создать папку")
        }

        // Перемещаем WAV в папку проекта
        val dstWav = File(projectDir, srcWav.name)
        android.util.Log.d("PROJECT", "Перемещаем: ${srcWav.absolutePath} -> ${dstWav.absolutePath}")

        var success = srcWav.renameTo(dstWav)
        if (!success) {
            android.util.Log.d("PROJECT", "renameTo не сработал, копируем...")
            try {
                srcWav.copyTo(dstWav, overwrite = true)
                srcWav.delete()
                success = true
            } catch (e: Exception) {
                android.util.Log.e("PROJECT", "Ошибка копирования", e)
            }
        }

        if (!success) throw IOException("Не удалось переместить WAV")

        // Перемещаем .meta
        val srcMeta = File(srcWav.absolutePath + ".meta")
        if (srcMeta.exists()) {
            val dstMeta = File(projectDir, srcMeta.name)
            srcMeta.renameTo(dstMeta)
        }

        // Создаем project.json
        val jsonFile = File(projectDir, "project.json")
        jsonFile.writeText("{\n  \"name\": \"$projectName\",\n  \"version\": 1\n}")
        android.util.Log.d("PROJECT", "project.json создан: ${jsonFile.exists()}")

        // Создаем AudioProject
        val project = AudioProject(projectName, projectDir)
        val newClip = AudioClip(dstWav.name, FloatArray(0), 48000)
        newClip.dir = dstWav
        newClip.generatePeaksFromFile()

        val track = ProjectTrack(newClip, 0, 0, 0xFFFFB300.toInt())
        project.tracks.add(track)
        project.sampleRate = 48000

        return project
    }

    fun saveProject(project: AudioProject) {
        val dir = project.dir ?: return

        // Синхронизируем файлы в папке проекта с треками проекта:
        // удаляем WAV-файлы, для которых нет треков (т.к. удаление трека не трогало файл,
        // чтобы undo мог его восстановить)
        val liveFileNames = project.tracks.map { it.clip.name }.toSet()
        dir.listFiles { f -> f.isFile && f.name.lowercase().endsWith(".wav") }?.forEach { f ->
            if (f.name !in liveFileNames) {
                f.delete()
            }
        }

        val jsonFile = File(dir, "project.json")
        try {
            jsonFile.writeText(buildString {
                    append("{\n")
                    append("  \"name\": \"${project.name}\",\n")
                    append("  \"sampleRate\": ${project.sampleRate},\n")
                    append("  \"tracks\": [\n")
                    project.tracks.forEachIndexed { index, track ->
                        append("    {")
                        append("\"fileName\": \"${track.clip.name}\", ")
                        append("\"startOffsetFrames\": ${track.startOffsetFrames}, ")
                        append("\"laneIndex\": ${track.laneIndex}, ")
                        append("\"isMuted\": ${track.isMuted}, ")
                        append("\"isSolo\": ${track.isSolo}")
                        append("}")
                        if (index < project.tracks.size - 1) append(",")
                        append("\n")
                    }
                    append("  ]\n")
                    append("}\n")
            })
        } catch (e: Exception) {
            android.util.Log.e("PROJECT", "Ошибка сохранения", e)
        }
    }
    private fun readProjectState(jsonFile: File): Map<String, TrackState> {
        val map = mutableMapOf<String, TrackState>()
        if (!jsonFile.exists()) return map
        try {
            val text = jsonFile.readText()
            val trackRegex = "\\{([^}]+)\\}".toRegex()
            trackRegex.findAll(text).forEach { match ->
                val block = match.groupValues[1]
                val fileName = Regex("\"fileName\":\\s*\"([^\"]+)\"").find(block)?.groupValues?.get(1)
                // ИСПРАВЛЕНО: (-?\d+) для отрицательных чисел
                val offset = Regex("\"startOffsetFrames\":\\s*(-?\\d+)").find(block)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val lane = Regex("\"laneIndex\":\\s*(\\d+)").find(block)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val isMuted = Regex("\"isMuted\":\\s*(true|false)").find(block)?.groupValues?.get(1)?.toBoolean() ?: false
                val isSolo = Regex("\"isSolo\":\\s*(true|false)").find(block)?.groupValues?.get(1)?.toBoolean() ?: false

                if (fileName != null) {
                    map[fileName] = TrackState(offset, lane, isMuted, isSolo)
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("PROJECT", "Ошибка чтения JSON", e)
        }
        return map
    }

    data class TrackState(val offset: Int, val lane: Int, val isMuted: Boolean, val isSolo: Boolean)

}
