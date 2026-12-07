package com.grinya.voicesampleprep.edit

import java.util.ArrayDeque

class UndoStack @JvmOverloads constructor(
    private val maxBytes: Long = 64L * 1024 * 1024 // 64 МБ
) {
    class Snapshot(
        val pcm: FloatArray?, // null, если PCM не менялся
        markers: List<Int>,
        exportIntervals: List<IntArray>?
    ) {
        val markers: MutableList<Int> = ArrayList(markers)
        val exportIntervals: MutableList<IntArray> = ArrayList()

        init {
            if (exportIntervals != null) {
                for (i in exportIntervals) {
                    this.exportIntervals.add(intArrayOf(i[0], i[1]))
                }
            }
        }
    }

    private val undo = ArrayDeque<Snapshot>()
    private val redo = ArrayDeque<Snapshot>()
    private var currentBytes: Long = 0

    /** Сохраняет состояние ПЕРЕД изменением. */
    fun push(pcm: FloatArray?, markers: List<Int>, exportIntervals: List<IntArray>?) {
        // Копируем PCM только если он передан (не null)
        val pcmCopy = pcm?.copyOf()
        val s = Snapshot(pcmCopy, markers, exportIntervals)
        undo.push(s)
        if (pcmCopy != null) {
            currentBytes += pcmCopy.size.toLong() * 4
        }
        redo.clear()
        
        // Выбрасываем старейшие, если превысили лимит (оставляем хотя бы 1)
        while (currentBytes > maxBytes && undo.size > 1) {
            val old = undo.removeLast()
            old.pcm?.let { currentBytes -= it.size.toLong() * 4 }
        }
    }

    fun canUndo(): Boolean = undo.isNotEmpty()
    fun canRedo(): Boolean = redo.isNotEmpty()

    /** Возвращает предыдущее состояние и кладет текущее в redo. */
    fun undo(currentPcm: FloatArray?, markers: List<Int>, exportIntervals: List<IntArray>?): Snapshot? {
        if (undo.isEmpty()) return null
        val prev = undo.pop()
        prev.pcm?.let { currentBytes -= it.size.toLong() * 4 }
        
        // Текущее состояние кладем в redo (с копией PCM, если prev содержал PCM)
        val curPcm = if (prev.pcm != null) currentPcm?.copyOf() else null
        val cur = Snapshot(curPcm, markers, exportIntervals)
        redo.push(cur)
        return prev
    }

    fun redo(currentPcm: FloatArray?, markers: List<Int>, exportIntervals: List<IntArray>?): Snapshot? {
        if (redo.isEmpty()) return null
        val next = redo.pop()
        
        // Текущее состояние кладем в undo (с копией PCM, если next содержит PCM)
        val curPcm = if (next.pcm != null) currentPcm?.copyOf() else null
        val cur = Snapshot(curPcm, markers, exportIntervals)
        undo.push(cur)
        if (curPcm != null) {
            currentBytes += curPcm.size.toLong() * 4
        }
        return next
    }

    fun clear() {
        undo.clear()
        redo.clear()
        currentBytes = 0
    }
}