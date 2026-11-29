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
        findViewById<ImageButton>(R.id.btnLock).setOnClickListener {
            isEditMode = !isEditMode
            wave?.setEditMode(isEditMode)
            findViewById<ImageButton>(R.id.btnLock).setColorFilter(
                if (isEditMode) 0xFF9C27B0.toInt() else 0xFF808080.toInt()
            )
            Toast.makeText(this, if (isEditMode) "Режим редактирования" else "Режим просмотра", Toast.LENGTH_SHORT).show()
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

        updateSoloButtonState()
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
        updateSoloButtonState()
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
        updateSoloButtonState()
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
        updateSoloButtonState()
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

}
