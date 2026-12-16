package com.grinya.voicesampleprep

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.grinya.voicesampleprep.ExportActivity
import com.grinya.voicesampleprep.ExportToBankActivity
import com.grinya.voicesampleprep.audio.AudioPlayer
import com.grinya.voicesampleprep.audio.MultitrackPlayer
import com.grinya.voicesampleprep.edit.EditActivityHolder
import com.grinya.voicesampleprep.edit.MultitrackWaveformView
import com.grinya.voicesampleprep.model.AudioProject
import com.grinya.voicesampleprep.model.BankManager
import com.grinya.voicesampleprep.model.ProjectManager
import com.grinya.voicesampleprep.model.ProjectTrack
import com.grinya.voicesampleprep.util.AudioInfoDialog
import com.grinya.voicesampleprep.util.TimeFormat
import java.io.File
import java.io.FileOutputStream

class MultitrackActivity : AppCompatActivity(), MultitrackWaveformView.Listener {

    private var wave: MultitrackWaveformView? = null
    private var project: AudioProject? = null
    private var activeTrack: ProjectTrack? = null
    private var mtPlayer: MultitrackPlayer? = null
    private var txtTime: TextView? = null
    /** Позиция паузы, с которой продолжить воспроизведение (0 — начать с курсора). */
    private var pausePositionFrames = 0

    private var isChanged = false
    private var isEditMode = false

    private val undoStack = java.util.ArrayDeque<List<AudioProject.TrackSnapshot>>()
    private val redoStack = java.util.ArrayDeque<List<AudioProject.TrackSnapshot>>()

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.data?.let { uri -> importTrackToProject(uri) }
        }
    }
    private val recordLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            // Находим новый файл (самый свежий) в папке проекта
            val p = project ?: return@registerForActivityResult
            val projectDir = p.dir ?: return@registerForActivityResult

            val newestFile = projectDir.listFiles()
            ?.filter { it.extension == "wav" }
            ?.maxByOrNull { it.lastModified() }

            if (newestFile != null && p.tracks.none { it.clip.name == newestFile.name }) {
                // Добавляем с нужным laneIndex
                val maxLane = p.tracks.maxOfOrNull { it.laneIndex } ?: -1
                val targetLane = maxLane + 1
                val r = com.grinya.voicesampleprep.audio.WavReader.read(newestFile)
                val newClip = com.grinya.voicesampleprep.model.AudioClip(newestFile.name, r.pcm, r.sampleRate)
                newClip.dir = newestFile
                newClip.loadPeaks()
                val newTrack = com.grinya.voicesampleprep.model.ProjectTrack(newClip, 0, targetLane, 0xFFFFB300.toInt())
                p.tracks.add(newTrack)
                com.grinya.voicesampleprep.model.ProjectManager.saveProject(p)
            }

            reloadProject()
            Toast.makeText(this, "Трек записан", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_multitrack)

        // Перехват кнопки "Назад"
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    confirmExit()
                }
        })

        val projectDirPath = intent.getStringExtra("projectDir")
        if (projectDirPath == null) {
            finish()
            return
        }

        val dir = java.io.File(projectDirPath)
        if (!dir.exists()) {
            finish()
            return
        }

        project = ProjectManager.loadProject(dir)

        wave = findViewById(R.id.waveMultitrack)
        wave?.setListener(this)
        wave?.setProject(project)
        txtTime = findViewById(R.id.txtTime)
        val p = project
        if (p != null) {
            val minOffset = p.tracks.minOfOrNull { it.startOffsetFrames } ?: 0
            // Устанавливаем начальную позицию playhead и cursor на 0
            wave?.post {
                wave?.setInitialPlayhead(0)
            }
        }

        // Плеер
        mtPlayer = MultitrackPlayer()
        mtPlayer?.setListener(object : MultitrackPlayer.Listener {
                override fun onPosition(positionMs: Int) {
                    val p = project ?: return
                    val sr = p.sampleRate
                    if (sr <= 0) return
                    val frame = positionMs.toLong() * sr / 1000
                    // Автоскролл: сдвигаем view только если playhead уперся в правый или левый край экрана
                    wave?.setPlayheadFrame(frame.toInt(), autoScroll = true)
                    txtTime?.text = updateTimeText(frame.toInt(), p.totalFrames())
                }
                override fun onEnded() {
                    findViewById<com.google.android.material.floatingactionbutton.FloatingActionButton>(R.id.btnPlay)
                    .setImageResource(android.R.drawable.ic_media_play)
                    val cursor = wave?.getCursorFrame() ?: 0
                    val target = if (cursor > 0) cursor else 0
                    wave?.setPlayheadFrame(target, autoScroll = false)
                }
                override fun onStateChanged(playing: Boolean) {
                    val icon = if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                    findViewById<com.google.android.material.floatingactionbutton.FloatingActionButton>(R.id.btnPlay)
                    .setImageResource(icon)
                    // При паузе запоминаем позицию остановки, чтобы 다음 Play продолжал с этого места
                    if (!playing) {
                        mtPlayer?.let { pausePositionFrames = it.getCurrentFrame().coerceAtLeast(0) }
                    }
                }
        })

        project?.let { mtPlayer?.prepare(it) }

        // Кнопки
        findViewById<ImageButton>(R.id.btnSave).setOnLongClickListener {
            // Долгий тап по "Сохранить" = Экспорт
            exportProject()
            true
        }

        findViewById<ImageButton>(R.id.btnLock).setOnClickListener {
            isEditMode = !isEditMode
            wave?.setEditMode(isEditMode)
            findViewById<ImageButton>(R.id.btnLock).setColorFilter(
                if (isEditMode) 0xFFFFB300.toInt() else 0xFF808080.toInt()
            )
            Toast.makeText(this, if (isEditMode) "Режим редактирования" else "Режим просмотра", Toast.LENGTH_SHORT).show()
        }

        findViewById<ImageButton>(R.id.btnMenu).setOnClickListener { v ->
            val popup = androidx.appcompat.widget.PopupMenu(this, v)
            popup.menu.add(0, 1, 0, "Сохранить")
            popup.menu.add(0, 2, 0, "Экспорт")
            popup.menu.add(0, 3, 0, "Экспорт в банк")

            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> {
                        saveProject()
                        true
                    }
                    2 -> {
                        exportProject()
                        true
                    }
                    3 -> {
                        exportProjectToBank()
                        true
                    }
                    else -> false
                }
            }
            popup.show()
        }

        findViewById<Button>(R.id.btnL).setOnClickListener { toggleMute() }
        findViewById<Button>(R.id.btnR).setOnClickListener { toggleSolo() }
        findViewById<View>(R.id.btnPlay).setOnClickListener {
            if (mtPlayer?.isPlaying() == true) {
                mtPlayer?.pause()
            } else {
                // Продолжаем с места паузы, если была; иначе с курсора
                val target = if (pausePositionFrames > 0) pausePositionFrames else (wave?.getCursorFrame() ?: 0)
                pausePositionFrames = 0
                mtPlayer?.playFrom(target)
            }
        }
        findViewById<View>(R.id.btnStop).setOnClickListener {
            mtPlayer?.stop()
            val cursor = wave?.getCursorFrame() ?: 0
            val target = if (cursor > 0) cursor else 0
            wave?.setPlayheadFrame(target, autoScroll = false)
        }
        findViewById<View>(R.id.btnAddTrack).setOnClickListener {
            AlertDialog.Builder(this)
            .setTitle("Добавить трек")
            .setItems(arrayOf("Импорт из файла", "Запись с микрофона", "Импорт из банка")) { _, which ->
                when (which) {
                    0 -> pickTrackToAdd()
                    1 -> openRecordActivity()
                    2 -> pickBankToImportFrom()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
        }
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { confirmExit() }
        findViewById<ImageButton>(R.id.btnSave).setOnClickListener { saveProject() }
        findViewById<ImageButton>(R.id.btnUndo).setOnClickListener { undo() }
        findViewById<ImageButton>(R.id.btnRedo).setOnClickListener { redo() }
        findViewById<ImageButton>(R.id.btnInfo).setOnClickListener {
            project?.let { Toast.makeText(this, "Треков: ${it.tracks.size}", Toast.LENGTH_SHORT).show() }
        }

        updateTrackButtons()
    }
    private fun saveProject() {
        val p = project ?: return
        ProjectManager.saveProject(p)
        isChanged = false
        Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
    }

    private fun confirmExit() {
        if (isChanged) {
            AlertDialog.Builder(this)
            .setTitle("Сохранить проект?")
            .setMessage("В проекте есть несохранённые изменения.")
            .setPositiveButton("Сохранить") { _, _ ->
                saveProject()
                finish()
            }
            .setNegativeButton("Выйти без сохранения") { _, _ -> finish() }
            .setNeutralButton("Отмена", null)
            .show()
        } else {
            finish()
        }
    }

    private fun toggleMute() {
        val track = activeTrack ?: return
        pushUndo()
        track.isMuted = !track.isMuted
        isChanged = true
        refreshPlayer()
        updateTrackButtons()
    }

    private fun toggleSolo() {
        val track = activeTrack ?: return
        pushUndo()
        val newSolo = !track.isSolo
        project?.tracks?.forEach { it.isSolo = false }
        track.isSolo = newSolo
        isChanged = true
        refreshPlayer()
        updateTrackButtons()
    }

    private fun updateSoloButtonState() {
        val btnR = findViewById<Button>(R.id.btnR)
        val hasAnySolo = project?.tracks?.any { it.isSolo } == true
        btnR.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (hasAnySolo) 0xFFFF3B30.toInt() else 0xAAFFB300.toInt()
        )
    }

    private fun refreshPlayer() {
        val p = project ?: return
        val wasPlaying = mtPlayer?.isPlaying() == true
        mtPlayer?.pause()
        mtPlayer?.prepare(p)
        if (wasPlaying) {
            val cursor = wave?.getCursorFrame() ?: 0
            mtPlayer?.playFrom(cursor)
        }
        wave?.invalidate()
    }

    // --- Выбор трека и меню ---
    override fun onTrackSelected(track: ProjectTrack) {
        // Тап — берём первый наложенный трек, без диалога
        activeTrack = track
        val btnL = findViewById<Button>(R.id.btnL)
        btnL.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (track.isMuted) 0xFF555555.toInt() else 0xAAFFB300.toInt()
        )
        updateTrackButtons()
    }

    override fun onTrackLongPressed(track: ProjectTrack) {
        activeTrack = track
        showTrackActions(track)
    }

    override fun onTrackLongPressedAmbiguous(tracks: List<ProjectTrack>, touchX: Float, touchY: Float) {
        // Несколько наложенных на одной дорожке — предложить выбрать
        val names = tracks.mapIndexed { i, t -> "${i + 1}. ${t.displayName}" }.toTypedArray()
        AlertDialog.Builder(this)
        .setTitle("Выберите трек (${tracks.size})")
        .setItems(names) { _, which ->
            val track = tracks[which]
            activeTrack = track
            wave?.invalidate()
            if (isEditMode) {
                // В режиме перемещения — начинаем тащить выбранный трек
                onTrackMoveStarted()
                wave?.startDragging(track, touchX)
                wave?.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            } else {
                showTrackActions(track)
            }
        }
        .setNegativeButton("Отмена", null)
        .show()
    }

    private fun showTrackActions(track: ProjectTrack) {
        val p = project ?: return
        val maxLane = p.tracks.maxOf { it.laneIndex }

        val items = mutableListOf(
            "Редактировать",
            "Инфо",
            "Перенести на дорожку...",
            "Удалить из проекта"
        )

        AlertDialog.Builder(this)
        .setTitle(track.displayName)
        .setItems(items.toTypedArray()) { _, which ->
            when (which) {
                0 -> openEditor(track)
                1 -> AudioInfoDialog.show(this, track.clip, -1, -1)
                2 -> showMoveTrackDialog(track)
                3 -> deleteTrack(track)
            }
        }.show()
    }

    private fun openEditor(track: ProjectTrack) {
        val clip = track.clip
        // Загружаем PCM из файла для редактирования (в мультитреке PCM пуст, чтобы не держать в памяти)
        val file = clip.dir
        if (clip.pcm.isEmpty() && file != null && file.exists()) {
            try {
                val r = com.grinya.voicesampleprep.audio.WavReader.read(file)
                clip.pcm = r.pcm
            } catch (e: Exception) {
                android.util.Log.e("MULTITRACK", "Не удалось загрузить PCM для редактирования", e)
            }
        }
        EditActivityHolder.current = clip
        startActivity(Intent(this, com.grinya.voicesampleprep.edit.EditActivity::class.java))
    }

    private fun deleteTrack(track: ProjectTrack) {
        AlertDialog.Builder(this)
        .setTitle("Удалить трек?")
        .setMessage(track.displayName)
        .setPositiveButton("Удалить") { _, _ ->
            pushUndo() // Снапшот ДО удаления (файл остаётся на месте — undo восстановит трек)
            project?.tracks?.remove(track)
            // Не удаляем файл физически и не сохраняем на диск сразу.
            // Изменения применятся только после нажатия кнопки "Сохранить".
            isChanged = true
            refreshView() // Перерисовываем без сохранения
        }.setNegativeButton("Отмена", null).show()
    }

    private fun reloadProject() {
        val dir = project?.dir ?: return
        try {
            project = ProjectManager.loadProject(dir)
            wave?.setProject(project)
            project?.let { mtPlayer?.prepare(it) }
            updateSoloButtonState()
        } catch (e: Exception) {
            Toast.makeText(this, "Ошибка перезагрузки: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun pickTrackToAdd() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/wav", "audio/x-wav",
                    "audio/mpeg", "audio/mp4", "audio/aac", "audio/flac", "audio/x-flac", "audio/*"))
        }
        importLauncher.launch(i)
    }

    private fun importTrackToProject(uri: Uri) {
        val p = project ?: return
        val projectDir = p.dir ?: return
        Toast.makeText(this, "Импорт...", Toast.LENGTH_SHORT).show()

        Thread {
            try {
                val tmp = File(cacheDir, "track_import_tmp")
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                        }
                    }
                }
                val r = com.grinya.voicesampleprep.audio.AudioDecoder.decode(tmp)
                tmp.delete()

                var name = "track_${System.currentTimeMillis()}"
                var out = File(projectDir, "$name.wav")
                var counter = 1
                while (out.exists()) {
                    out = File(projectDir, "${name}_$counter.wav")
                    counter++
                }
                com.grinya.voicesampleprep.audio.WavWriter.write(out, r.pcm, r.sampleRate, r.sampleRate, 16, false, false, false, false, false)

                runOnUiThread {
                    // Всегда на новую дорожку
                    val maxLane = p.tracks.maxOfOrNull { it.laneIndex } ?: -1
                    val targetLane = maxLane + 1
                    val newClip = com.grinya.voicesampleprep.model.AudioClip(out.name, r.pcm, r.sampleRate)
                    newClip.dir = out
                    newClip.loadPeaks()
                    val newTrack = com.grinya.voicesampleprep.model.ProjectTrack(newClip, 0, targetLane, 0xFFFFB300.toInt())
                    p.tracks.add(newTrack)

                    // 2. Сохраняем проект
                    com.grinya.voicesampleprep.model.ProjectManager.saveProject(p)

                    // 3. Обновляем UI без полной перезагрузки (чтобы не перечитывать все WAV)
                    isChanged = true
                    wave?.setProject(p)
                    Toast.makeText(this, "Трек добавлен", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Ошибка импорта: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    override fun onSeek(frame: Int) {
        val f = frame.coerceAtLeast(0)
        mtPlayer?.seekToFrame(f)
        // Устанавливаем playhead напрямую с точным кадром, без прохода через мс (иначе теряется точность на длинных файлах)
        wave?.setPlayheadFrame(f, autoScroll = false)
        wave?.setCursorFrame(f)
        // Ручной тап перебивает позицию паузы
        pausePositionFrames = 0
    }

    override fun onTrackMoveStarted() {
        pushUndo() // Снапшот ДО сдвига
    }

    override fun onTrackMoved() {
        // Просто помечаем, что были изменения. На диск не пишем.
        isChanged = true
        refreshPlayer() // Пересобираем плеер с новыми
    }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.data?.let { uri -> exportProjectToUri(uri) }
        }
    }
    private fun exportProject() {
        val p = project ?: return
        val totalFrames = p.totalFrames()
        if (totalFrames <= 0) return

        Toast.makeText(this, "Подготовка...", Toast.LENGTH_SHORT).show()

        Thread {
            try {
                // Вычисляем минимальное смещение (может быть отрицательным)
                val minOffset = p.tracks.minOfOrNull { it.startOffsetFrames } ?: 0
                val shift = if (minOffset < 0) -minOffset else 0

                // Общая длина с учетом сдвига
                val maxEnd = p.tracks.maxOfOrNull { it.startOffsetFrames + it.clip.frameCount() } ?: 0
                val totalLen = maxEnd + shift

                // Микшируем проект
                val mixed = FloatArray(totalLen * 2)
                for (track in p.tracks) {
                    val pcm = track.clip.pcm
                    val start = track.startOffsetFrames + shift // Сдвигаем, чтобы не было отрицательных
                    for (i in 0 until pcm.size step 2) {
                        val destIdx = (start * 2) + i
                        if (destIdx + 1 < mixed.size) {
                            mixed[destIdx] += pcm[i]
                            mixed[destIdx + 1] += pcm[i + 1]
                        }
                    }
                }

                runOnUiThread {
                    ExportActivity.setRawPcm(mixed, p.sampleRate, p.name)
                    startActivity(Intent(this, ExportActivity::class.java))
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun exportProjectToUri(treeUri: android.net.Uri) {
        val p = project ?: return
        val totalFrames = p.totalFrames()
        if (totalFrames <= 0) return

        Toast.makeText(this, "Экспорт...", Toast.LENGTH_SHORT).show()

        Thread {
            try {
                // Вычисляем минимальное смещение (может быть отрицательным)
                val minOffset = p.tracks.minOfOrNull { it.startOffsetFrames } ?: 0
                val shift = if (minOffset < 0) -minOffset else 0

                // Общая длина с учетом сдвига
                val maxEnd = p.tracks.maxOfOrNull { it.startOffsetFrames + it.clip.frameCount() } ?: 0
                val totalLen = maxEnd + shift

                // 1. Микшируем все треки (без mute/solo, экспортируем всё)
                val mixed = FloatArray(totalLen * 2)
                for (track in p.tracks) {
                    val pcm = track.clip.pcm
                    val start = track.startOffsetFrames + shift // Сдвигаем, чтобы не было отрицательных
                    for (i in 0 until pcm.size step 2) {
                        val destIdx = (start * 2) + i
                        if (destIdx + 1 < mixed.size) {
                            mixed[destIdx] += pcm[i]
                            mixed[destIdx + 1] += pcm[i + 1]
                        }
                    }
                }

                // 2. Нормализация
                var maxAmp = 0f
                for (v in mixed) {
                    val a = kotlin.math.abs(v)
                    if (a > maxAmp) maxAmp = a
                }
                if (maxAmp > 1.0f) {
                    val mul = 1.0f / maxAmp
                    for (i in mixed.indices) mixed[i] *= mul
                }

                // 3. Сохраняем в WAV
                val dir = androidx.documentfile.provider.DocumentFile.fromTreeUri(this, treeUri)
                val fileName = "${p.name}_export.wav"
                val fileUri = dir?.createFile("audio/wav", fileName)?.uri

                if (fileUri != null) {
                    val tmp = java.io.File(cacheDir, "export_tmp.wav")
                    com.grinya.voicesampleprep.audio.WavWriter.write(
                        tmp, mixed, p.sampleRate, p.sampleRate, 16, false, false, false, false, false
                    )

                    contentResolver.openFileDescriptor(fileUri, "w")?.use { pfd ->
                        java.io.FileOutputStream(pfd.fileDescriptor).use { out ->
                            java.io.FileInputStream(tmp).use { input ->
                                val buf = ByteArray(65536)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                    }
                    tmp.delete()
                }

                runOnUiThread {
                    Toast.makeText(this, "Экспортировано: $fileName", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Ошибка экспорта: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun exportProjectToBank() {
        val p = project ?: return
        val totalFrames = p.totalFrames()
        if (totalFrames <= 0) return

        Toast.makeText(this, "Подготовка...", Toast.LENGTH_SHORT).show()

        Thread {
            try {
                // Вычисляем минимальное смещение (может быть отрицательным)
                val minOffset = p.tracks.minOfOrNull { it.startOffsetFrames } ?: 0
                val shift = if (minOffset < 0) -minOffset else 0

                // Общая длина с учетом сдвига
                val maxEnd = p.tracks.maxOfOrNull { it.startOffsetFrames + it.clip.frameCount() } ?: 0
                val totalLen = maxEnd + shift

                val mixed = FloatArray(totalLen * 2)
                for (track in p.tracks) {
                    val pcm = track.clip.pcm
                    val start = track.startOffsetFrames + shift // Сдвигаем, чтобы не было отрицательных
                    for (i in 0 until pcm.size step 2) {
                        val destIdx = (start * 2) + i
                        if (destIdx + 1 < mixed.size) {
                            mixed[destIdx] += pcm[i]
                            mixed[destIdx + 1] += pcm[i + 1]
                        }
                    }
                }

                runOnUiThread {
                    ExportToBankActivity.setRawPcm(mixed, p.sampleRate, p.name)
                    startActivity(Intent(this, ExportToBankActivity::class.java))
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun doExportToBank(p: AudioProject, bank: com.grinya.voicesampleprep.model.Bank) {
        val totalFrames = p.totalFrames()
        Toast.makeText(this, "Экспорт в банк...", Toast.LENGTH_SHORT).show()

        Thread {
            try {
                // Вычисляем минимальное смещение (может быть отрицательным)
                val minOffset = p.tracks.minOfOrNull { it.startOffsetFrames } ?: 0
                val shift = if (minOffset < 0) -minOffset else 0

                // Общая длина с учетом сдвига
                val maxEnd = p.tracks.maxOfOrNull { it.startOffsetFrames + it.clip.frameCount() } ?: 0
                val totalLen = maxEnd + shift

                // 1. Микшируем
                val mixed = FloatArray(totalLen * 2)
                for (track in p.tracks) {
                    val pcm = track.clip.pcm
                    val start = track.startOffsetFrames + shift // Сдвигаем, чтобы не было отрицательных
                    for (i in 0 until pcm.size step 2) {
                        val destIdx = (start * 2) + i
                        if (destIdx + 1 < mixed.size) {
                            mixed[destIdx] += pcm[i]
                            mixed[destIdx + 1] += pcm[i + 1]
                        }
                    }
                }

                // 2. Нормализация
                var maxAmp = 0f
                for (v in mixed) {
                    val a = kotlin.math.abs(v)
                    if (a > maxAmp) maxAmp = a
                }
                if (maxAmp > 1.0f) {
                    val mul = 1.0f / maxAmp
                    for (i in mixed.indices) mixed[i] *= mul
                }

                // 3. Сохраняем как WAV в банк
                val clip = com.grinya.voicesampleprep.model.AudioClip(
                    "${p.name}_mix.wav",
                    mixed,
                    p.sampleRate
                )
                val savedFile = BankManager(this).saveClipToBank(bank, clip, "${p.name}_mix")

                runOnUiThread {
                    Toast.makeText(this, "Сохранено: ${savedFile.name}", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun updateTrackButtons() {
        val track = activeTrack ?: return
        val btnL = findViewById<Button>(R.id.btnL)
        val btnR = findViewById<Button>(R.id.btnR)

        // Mute (L): серый если заглушен, янтарный если включен
        btnL.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (track.isMuted) 0xFF555555.toInt() else 0xAAFFB300.toInt()
        )

        // Solo (R): красный если ХОТЬ ОДИН трек в Solo, янтарный если нет
        val hasAnySolo = project?.tracks?.any { it.isSolo } == true
        btnR.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (hasAnySolo) 0xFFFF3B30.toInt() else 0xAAFFB300.toInt()
        )
    }

    override fun onResume() {
        super.onResume()
        // Перерисовываем текущий проект без перечитывания с диска
        if (project != null) {
            wave?.refreshProject(project)
            project?.let { mtPlayer?.prepare(it) }
            updateTrackButtons()
        }
    }

    private fun openRecordActivity() {
        val p = project ?: return
        val projectDir = p.dir ?: return

        val intent = Intent(this, com.grinya.voicesampleprep.RecordActivity::class.java)
        intent.putExtra("recordDir", projectDir.absolutePath)
        recordLauncher.launch(intent)
    }

    private fun pickBankToImportFrom() {
        val bm = com.grinya.voicesampleprep.model.BankManager(this)
        val banks = bm.listBanks()

        if (banks.isEmpty()) {
            Toast.makeText(this, "Нет банков", Toast.LENGTH_SHORT).show()
            return
        }

        val names = banks.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
        .setTitle("Выберите банк")
        .setItems(names) { _, which ->
            val bank = banks[which]
            pickClipFromBank(bank)
        }
        .setNegativeButton("Отмена", null)
        .show()
    }

    private fun pickClipFromBank(bank: com.grinya.voicesampleprep.model.Bank) {
        val bm = com.grinya.voicesampleprep.model.BankManager(this)
        // Перезагружаем банк, чтобы получить актуальный список клипов
        val updatedBank = bm.listBanks().firstOrNull { it.name == bank.name } ?: return

        if (updatedBank.clips.isEmpty()) {
            Toast.makeText(this, "Банк пуст", Toast.LENGTH_SHORT).show()
            return
        }

        val names = updatedBank.clips.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
        .setTitle("Выберите клип из ${bank.name}")
        .setItems(names) { _, which ->
            val clip = updatedBank.clips[which]
            importClipToProject(clip)
        }
        .setNegativeButton("Отмена", null)
        .show()
    }

    private fun importClipToProject(clip: com.grinya.voicesampleprep.model.AudioClip) {
        val p = project ?: return
        val projectDir = p.dir ?: return
        val srcFile = clip.dir

        if (srcFile == null || !srcFile.exists()) {
            Toast.makeText(this, "Файл не найден", Toast.LENGTH_SHORT).show()
            return
        }

        Toast.makeText(this, "Копирование...", Toast.LENGTH_SHORT).show()

        Thread {
            try {
                var out = File(projectDir, srcFile.name)
                var counter = 1
                while (out.exists()) {
                    val nameOnly = srcFile.nameWithoutExtension
                    out = File(projectDir, "${nameOnly}_$counter.wav")
                    counter++
                }
                srcFile.copyTo(out, overwrite = true)

                val srcMeta = File(srcFile.absolutePath + ".meta")
                if (srcMeta.exists()) {
                    val dstMeta = File(out.absolutePath + ".meta")
                    srcMeta.copyTo(dstMeta, overwrite = true)
                }

                runOnUiThread {
                    // 1. Добавляем трек в текущий project с нужным laneIndex
                    val maxLane = p.tracks.maxOfOrNull { it.laneIndex } ?: -1
                    val targetLane = maxLane + 1
                    val r = com.grinya.voicesampleprep.audio.WavReader.read(out)
                    val newClip = com.grinya.voicesampleprep.model.AudioClip(out.name, r.pcm, r.sampleRate)
                    newClip.dir = out
                    newClip.loadPeaks()
                    val newTrack = com.grinya.voicesampleprep.model.ProjectTrack(newClip, 0, targetLane, 0xFFFFB300.toInt())
                    p.tracks.add(newTrack)

                    // 2. Сохраняем проект, чтобы laneIndex запомнился
                    com.grinya.voicesampleprep.model.ProjectManager.saveProject(p)

                    // 3. Перезагружаем и обновляем UI
                    isChanged = true
                    reloadProject()
                    Toast.makeText(this, "Трек добавлен: ${out.name}", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun showMoveTrackDialog(track: ProjectTrack) {
        val p = project ?: return
        val maxLane = p.tracks.maxOf { it.laneIndex }

        // Список существующих дорожек (0..maxLane)
        val lanes = (0..maxLane).map { "Дорожка ${it + 1}" }.toMutableList()
        // Добавляем опцию "Новая дорожка"
        val newLaneIndex = maxLane + 1
        lanes.add("+ Новая дорожка")

        AlertDialog.Builder(this)
        .setTitle("Перенести на дорожку")
        .setItems(lanes.toTypedArray()) { _, which ->
            pushUndo()
            if (which == newLaneIndex) {
                // Новая дорожка
                track.laneIndex = newLaneIndex
            } else {
                // Существующая дорожка
                track.laneIndex = which
            }
            isChanged = true
            // Не сохраняем сразу — применится после нажатия кнопки "Сохранить"
            wave?.invalidate()
            Toast.makeText(this, "Перенесено на дорожку ${track.laneIndex + 1}", Toast.LENGTH_SHORT).show()
        }
        .setNegativeButton("Отмена", null)
        .show()
    }

    private fun pushUndo() {
        val p = project ?: return
        undoStack.push(p.createSnapshot())
        redoStack.clear() // Очищаем Redo при НОВОМ действии
        if (undoStack.size > 50) undoStack.removeLast()
    }

    private fun undo() {
        val p = project ?: return
        if (undoStack.isEmpty()) {
            Toast.makeText(this, "Нечего отменять", Toast.LENGTH_SHORT).show()
            return
        }
        // Текущее состояние кладем в Redo
        redoStack.push(p.createSnapshot())
        // Берем предыдущее из Undo
        val snapshot = undoStack.pop()
        p.restoreSnapshot(snapshot, p.dir!!)

        refreshView()
        isChanged = true
    }

    private fun redo() {
        val p = project ?: return
        if (redoStack.isEmpty()) {
            Toast.makeText(this, "Нечего повторять", Toast.LENGTH_SHORT).show()
            return
        }
        // Текущее состояние кладем в Undo
        undoStack.push(p.createSnapshot())
        // Берем следующее из Redo
        val snapshot = redoStack.pop()
        p.restoreSnapshot(snapshot, p.dir!!)

        refreshView()
        isChanged = true
    }

    private fun refreshView() {
        wave?.refreshProject(project)
        project?.let { mtPlayer?.prepare(it) }
        updateTrackButtons()
    }

    /** Форматирует время воспроизведения: "текущее / всего". Без переполнения Int на длинных файлах. */
    private fun updateTimeText(curFrame: Int, totalFrames: Int): String {
        val sr = project?.sampleRate ?: 1
        val curMs = ((curFrame.toLong() * 1000) / sr).toInt()
        val totalMs = ((totalFrames.toLong() * 1000) / sr).toInt()
        return "${TimeFormat.formatMs(curMs)} / ${TimeFormat.formatMs(totalMs)}"
    }

    override fun onStop() {
        super.onStop()
        mtPlayer?.pause()
    }

    override fun onPause() {
        super.onPause()
        // Останавливаем воспроизведение при уходе с экрана
        mtPlayer?.pause()
    }
}
