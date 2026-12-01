package com.grinya.voicesampleprep

import android.view.View
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.ImageButton
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.grinya.voicesampleprep.audio.AudioPlayer
import com.grinya.voicesampleprep.audio.MultitrackPlayer
import com.grinya.voicesampleprep.edit.EditActivityHolder
import com.grinya.voicesampleprep.edit.MultitrackWaveformView
import com.grinya.voicesampleprep.model.AudioProject
import com.grinya.voicesampleprep.model.ProjectManager
import com.grinya.voicesampleprep.model.ProjectTrack
import com.grinya.voicesampleprep.util.AudioInfoDialog
import java.io.File
import com.grinya.voicesampleprep.model.BankManager
import com.grinya.voicesampleprep.ExportActivity
import com.grinya.voicesampleprep.ExportToBankActivity

class MultitrackActivity : AppCompatActivity(), MultitrackWaveformView.Listener {

    private var wave: MultitrackWaveformView? = null
    private var project: AudioProject? = null
    private var activeTrack: ProjectTrack? = null
    private var mtPlayer: MultitrackPlayer? = null

    private var isChanged = false
    private var isEditMode = false

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            result.data?.data?.let { uri -> importTrackToProject(uri) }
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

        // Плеер
        mtPlayer = MultitrackPlayer()
        mtPlayer?.setListener(object : AudioPlayer.Listener {
                override fun onPosition(positionMs: Int) {
                    val frame = (positionMs * (project?.sampleRate ?: 48000) / 1000)
                    wave?.setPlayheadFrame(frame)
                }
                override fun onEnded() {
                    findViewById<com.google.android.material.floatingactionbutton.FloatingActionButton>(R.id.btnPlay)
                    .setImageResource(android.R.drawable.ic_media_play)
                }
                override fun onStateChanged(playing: Boolean) {
                    val icon = if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                    findViewById<com.google.android.material.floatingactionbutton.FloatingActionButton>(R.id.btnPlay)
                    .setImageResource(icon)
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
            if (mtPlayer?.isPlaying() == true) mtPlayer?.pause() else mtPlayer?.play()
        }
        findViewById<View>(R.id.btnStop).setOnClickListener {
            mtPlayer?.stop()
            wave?.setPlayheadFrame(0)
        }
        findViewById<View>(R.id.btnAddTrack).setOnClickListener { pickTrackToAdd() }
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { confirmExit() }
        findViewById<ImageButton>(R.id.btnSave).setOnClickListener { saveProject() }
        findViewById<ImageButton>(R.id.btnUndo).setOnClickListener { Toast.makeText(this, "Undo", Toast.LENGTH_SHORT).show() }
        findViewById<ImageButton>(R.id.btnRedo).setOnClickListener { Toast.makeText(this, "Redo", Toast.LENGTH_SHORT).show() }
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
        val track = activeTrack ?: run {
            Toast.makeText(this, "Сначала выберите трек", Toast.LENGTH_SHORT).show()
            return
        }
        track.isMuted = !track.isMuted
        isChanged = true
        refreshPlayer()
        updateTrackButtons()
    }

    private fun toggleSolo() {
        val track = activeTrack ?: run {
            Toast.makeText(this, "Сначала выберите трек", Toast.LENGTH_SHORT).show()
            return
        }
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
        if (wasPlaying) mtPlayer?.play()
        wave?.invalidate()
    }

    // --- Выбор трека и меню ---
    override fun onTrackSelected(track: ProjectTrack) {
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

    private fun showTrackActions(track: ProjectTrack) {
        val items = arrayOf(
            "Редактировать",
            "Инфо",
            "Удалить из проекта"
        )
        AlertDialog.Builder(this)
        .setTitle(track.displayName)
        .setItems(items) { _, which ->
            when (which) {
                0 -> openEditor(track)
                1 -> AudioInfoDialog.show(this, track.clip, -1, -1)
                2 -> deleteTrack(track)
            }
        }.show()
    }

    private fun openEditor(track: ProjectTrack) {
        EditActivityHolder.current = track.clip
        startActivity(Intent(this, com.grinya.voicesampleprep.edit.EditActivity::class.java))
    }

    private fun deleteTrack(track: ProjectTrack) {
        AlertDialog.Builder(this)
        .setTitle("Удалить трек?")
        .setMessage(track.displayName)
        .setPositiveButton("Удалить") { _, _ ->
            val file = track.clip.dir
            if (file != null && file.exists()) {
                file.delete()
                val meta = File(file.absolutePath + ".meta")
                if (meta.exists()) meta.delete()
            }
            project?.tracks?.remove(track)
            isChanged = true
            reloadProject()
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
                    java.io.FileOutputStream(tmp).use { output ->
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
                    isChanged = true
                    reloadProject()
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
        mtPlayer?.seekToFrame(frame)
        wave?.setPlayheadFrame(frame)
    }

    override fun onTrackMoved() {
        isChanged = true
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
                // Микшируем проект
                val mixed = FloatArray(totalFrames * 2)
                for (track in p.tracks) {
                    val pcm = track.clip.pcm
                    val start = track.startOffsetFrames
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
                // 1. Микшируем все треки (без mute/solo, экспортируем всё)
                val mixed = FloatArray(totalFrames * 2)
                for (track in p.tracks) {
                    val pcm = track.clip.pcm
                    val start = track.startOffsetFrames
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
                val mixed = FloatArray(totalFrames * 2)
                for (track in p.tracks) {
                    val pcm = track.clip.pcm
                    val start = track.startOffsetFrames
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
                // 1. Микшируем
                val mixed = FloatArray(totalFrames * 2)
                for (track in p.tracks) {
                    val pcm = track.clip.pcm
                    val start = track.startOffsetFrames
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

    // Solo (R): красный если Solo, янтарный если нет
    btnR.backgroundTintList = android.content.res.ColorStateList.valueOf(
        if (track.isSolo) 0xFFFF3B30.toInt() else 0xAAFFB300.toInt()
    )
}

}
