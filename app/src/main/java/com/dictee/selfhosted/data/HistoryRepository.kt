package com.dictee.selfhosted.data

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject

/**
 * Historique local des dictées (texte + horodatage) et compteur de mots cumulé.
 *
 * Stocké en JSON Lines (`history.jsonl`, 1 entrée par ligne) dans le stockage
 * interne de l'app — jamais synchronisé, jamais transmis, purement local.
 */
class HistoryRepository(context: Context) {

    private val historyFile = File(context.filesDir, "history.jsonl")
    private val dateFormat = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.FRENCH)

    data class Entry(val text: String, val timestampMs: Long) {
        val wordCount: Int get() = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }
    }

    /** Ajoute une entrée à l'historique (appelé après chaque transcription réussie). */
    fun append(text: String) {
        if (text.isBlank()) return
        val entry = JSONObject().apply {
            put("text", text)
            put("ts", System.currentTimeMillis())
        }
        historyFile.appendText(entry.toString() + "\n")
    }

    /** Toutes les entrées, les plus récentes en premier. */
    fun getAll(): List<Entry> {
        if (!historyFile.exists()) return emptyList()
        return historyFile.readLines()
            .mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                try {
                    val json = JSONObject(line)
                    Entry(json.getString("text"), json.getLong("ts"))
                } catch (_: Exception) {
                    null
                }
            }
            .reversed()
    }

    /** Nombre total de mots dictés depuis le début. */
    fun totalWordCount(): Int = getAll().sumOf { it.wordCount }

    /** Nombre total de dictées effectuées. */
    fun totalCount(): Int = getAll().size

    fun formatTimestamp(ms: Long): String = dateFormat.format(Date(ms))

    fun clear() {
        historyFile.delete()
    }

    /** Supprime une entrée précise (identifiée par son horodatage) et réécrit le fichier. */
    fun delete(timestampMs: Long) {
        if (!historyFile.exists()) return
        val remaining = historyFile.readLines().filter { line ->
            if (line.isBlank()) return@filter false
            try {
                JSONObject(line).getLong("ts") != timestampMs
            } catch (_: Exception) {
                true
            }
        }
        historyFile.writeText(if (remaining.isEmpty()) "" else remaining.joinToString("\n") + "\n")
    }
}
