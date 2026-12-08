package app.recallbox

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

data class TransferImportCounts(
    val decks: Int,
    val concepts: Int,
    val questions: Int
)

data class TransferImportResult(
    val state: RecallState,
    val added: TransferImportCounts
)

object RecallStateTransfer {
    private const val VERSION = 2
    private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

    fun encode(state: RecallState): String = JSONObject().apply {
        put("version", VERSION)
        put("updatedAt", System.currentTimeMillis())
        put("decks", LocalStore.encodeDecks(state.decks))
        put("concepts", LocalStore.encodeConcepts(state.concepts))
        put("questions", LocalStore.encodeQuestions(state.questions))
        put("progress", LocalStore.encodeProgress(state.progress))
    }.toString(2)

    fun merge(current: RecallState, raw: String): TransferImportResult {
        val payload = try {
            JSONObject(raw)
        } catch (_: Exception) {
            throw IllegalArgumentException("Il file selezionato non contiene JSON valido.")
        }
        val version = requireInteger(payload.opt("version"), "versione")
        if (version != VERSION.toLong()) {
            throw IllegalArgumentException("Versione del backup non supportata.")
        }

        val decksJson = requireObjectArray(payload.opt("decks"), "mazzi")
        val conceptsJson = requireObjectArray(payload.opt("concepts"), "concetti")
        val questionsJson = requireObjectArray(payload.opt("questions"), "domande")
        val progressJson = payload.optJSONObject("progress")
            ?: throw IllegalArgumentException("Il backup non contiene progressi validi.")

        val deckIds = validateDecks(decksJson)
        val conceptDeckIds = validateConcepts(conceptsJson, deckIds)
        validateQuestions(questionsJson, deckIds, conceptDeckIds)
        validateProgress(progressJson, conceptDeckIds.keys)

        val imported = RecallState(
            decks = LocalStore.parseDecks(decksJson.toString()),
            concepts = LocalStore.parseConcepts(conceptsJson.toString()),
            questions = LocalStore.parseQuestions(questionsJson.toString()),
            progress = LocalStore.parseProgress(progressJson.toString())
        )
        if (
            imported.decks.size != decksJson.length() ||
            imported.concepts.size != conceptsJson.length() ||
            imported.questions.size != questionsJson.length()
        ) {
            throw IllegalArgumentException("Il backup contiene dati incompleti.")
        }

        val decks = mergeById(
            current.decks,
            imported.decks,
            current.deletedIds,
            Deck::id,
            Deck::updatedAt
        )
        val validDeckIds = decks.mapTo(mutableSetOf(), Deck::id)
        val allConcepts = mergeById(
            current.concepts,
            imported.concepts,
            current.deletedIds,
            Concept::id,
            Concept::updatedAt
        )
        val concepts = allConcepts.filter { it.deckId in validDeckIds }
        val validConceptIds = concepts.mapTo(mutableSetOf(), Concept::id)
        val conceptDeckById = concepts.associate { it.id to it.deckId }
        val allQuestions = mergeById(
            current.questions,
            imported.questions,
            current.deletedIds,
            Question::id,
            Question::updatedAt
        )
        val questions = allQuestions.filter {
            it.deckId in validDeckIds &&
                it.conceptId in validConceptIds &&
                conceptDeckById[it.conceptId] == it.deckId
        }

        val progress = current.progress.toMutableMap()
        imported.progress.forEach { (conceptId, incoming) ->
            if (conceptId in validConceptIds && conceptId !in current.deletedIds) {
                val existing = progress[conceptId]
                if (existing == null || incoming.updatedAt > existing.updatedAt) {
                    progress[conceptId] = incoming
                }
            }
        }

        return TransferImportResult(
            state = current.copy(
                decks = decks,
                concepts = concepts,
                questions = questions,
                progress = progress
            ),
            added = TransferImportCounts(
                decks.count { deck -> current.decks.none { it.id == deck.id } },
                concepts.count { concept -> current.concepts.none { it.id == concept.id } },
                questions.count { question -> current.questions.none { it.id == question.id } }
            )
        )
    }

    private fun validateDecks(array: JSONArray): Set<Long> {
        val ids = mutableSetOf<Long>()
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            val id = requireId(item.opt("id"), "Mazzo ${index + 1}")
            requireString(item.opt("title"), "Mazzo ${index + 1}: titolo")
            requireTimestamp(item.opt("updatedAt"), "Mazzo ${index + 1}: data")
            if (!ids.add(id)) throw IllegalArgumentException("Il backup contiene ID di mazzo duplicati.")
        }
        return ids
    }

    private fun validateConcepts(array: JSONArray, deckIds: Set<Long>): Map<Long, Long> {
        val concepts = mutableMapOf<Long, Long>()
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            val label = "Concetto ${index + 1}"
            val id = requireId(item.opt("id"), label)
            val deckId = requireId(item.opt("deckId"), "$label: mazzo")
            requireString(item.opt("title"), "$label: titolo")
            requireString(item.opt("summary"), "$label: riepilogo")
            requireTimestamp(item.opt("updatedAt"), "$label: data")
            if (!concepts.containsKey(id)) {
                concepts[id] = deckId
            } else {
                throw IllegalArgumentException("Il backup contiene ID di concetto duplicati.")
            }
            if (deckId !in deckIds) {
                throw IllegalArgumentException("Il backup contiene concetti senza un mazzo valido.")
            }
        }
        return concepts
    }

    private fun validateQuestions(
        array: JSONArray,
        deckIds: Set<Long>,
        conceptDeckIds: Map<Long, Long>
    ) {
        val ids = mutableSetOf<Long>()
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            val label = "Domanda ${index + 1}"
            val id = requireId(item.opt("id"), label)
            val deckId = requireId(item.opt("deckId"), "$label: mazzo")
            val conceptId = requireId(item.opt("conceptId"), "$label: concetto")
            val type = requireString(item.opt("type"), "$label: tipo")
            requireString(item.opt("prompt"), "$label: testo")
            requireString(item.opt("expectedAnswer"), "$label: risposta")
            requireTimestamp(item.opt("updatedAt"), "$label: data")
            val options = item.optJSONArray("options")
                ?: throw IllegalArgumentException("$label: opzioni non valide.")
            for (optionIndex in 0 until options.length()) {
                requireString(options.opt(optionIndex), "$label: opzioni")
            }
            val correctIndex = requireInteger(item.opt("correctIndex"), "$label: risposta corretta")
            val validAnswer = when (type) {
                "mcq" -> options.length() >= 2 && correctIndex >= 0 && correctIndex < options.length()
                "open" -> correctIndex == -1L
                else -> false
            }
            if (!validAnswer) throw IllegalArgumentException("$label: risposta corretta non valida.")
            if (!ids.add(id)) throw IllegalArgumentException("Il backup contiene ID di domanda duplicati.")
            if (deckId !in deckIds || conceptDeckIds[conceptId] != deckId) {
                throw IllegalArgumentException("Il backup contiene domande senza un concetto valido.")
            }
        }
    }

    private fun validateProgress(progress: JSONObject, conceptIds: Set<Long>) {
        val keys = progress.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val conceptId = key.toLongOrNull()
                ?: throw IllegalArgumentException("Il backup contiene progressi non validi.")
            if (conceptId !in conceptIds) {
                throw IllegalArgumentException("Il backup contiene progressi senza un concetto valido.")
            }
            val item = progress.optJSONObject(key)
                ?: throw IllegalArgumentException("Il backup contiene dati di ripasso non validi.")
            if (requireId(item.opt("conceptId"), "Progresso") != conceptId) {
                throw IllegalArgumentException("Il backup contiene dati di ripasso non validi.")
            }
            requireNonNegativeInt(item.opt("wrongCount"), "Errori")
            requireNonNegativeInt(item.opt("streak"), "Serie")
            val intervalDays = requireNonNegativeInt(item.opt("intervalDays"), "Intervallo")
            if (intervalDays == 0) {
                throw IllegalArgumentException("Il backup contiene dati di ripasso non validi.")
            }
            val reviewDate = requireString(item.opt("nextReviewDate"), "Data ripasso")
            try {
                LocalDate.parse(reviewDate)
            } catch (_: Exception) {
                throw IllegalArgumentException("Il backup contiene una data di ripasso non valida.")
            }
            requireTimestamp(item.opt("lastWrongAt"), "Ultimo errore")
            requireString(item.opt("lastUserMistake"), "Ultimo errore")
            requireTimestamp(item.opt("updatedAt"), "Data progresso")
        }
    }

    private fun requireObjectArray(value: Any?, label: String): JSONArray {
        val array = value as? JSONArray
            ?: throw IllegalArgumentException("Il backup non contiene $label validi.")
        for (index in 0 until array.length()) {
            if (array.optJSONObject(index) == null) {
                throw IllegalArgumentException("Il backup contiene un elemento $label non valido.")
            }
        }
        return array
    }

    private fun requireString(value: Any?, label: String): String =
        value as? String ?: throw IllegalArgumentException("$label non valido.")

    private fun requireId(value: Any?, label: String): Long {
        val id = requireInteger(value, "$label: ID")
        if (id <= 0 || id > MAX_SAFE_INTEGER) {
            throw IllegalArgumentException("$label: ID non valido.")
        }
        return id
    }

    private fun requireTimestamp(value: Any?, label: String): Long {
        val timestamp = requireInteger(value, label)
        if (timestamp < 0) throw IllegalArgumentException("$label non valida.")
        return timestamp
    }

    private fun requireNonNegativeInt(value: Any?, label: String): Int {
        val number = requireInteger(value, label)
        if (number < 0 || number > Int.MAX_VALUE) {
            throw IllegalArgumentException("Il backup contiene $label non validi.")
        }
        return number.toInt()
    }

    private fun requireInteger(value: Any?, label: String): Long {
        val number = value as? Number
            ?: throw IllegalArgumentException("Il backup contiene $label non validi.")
        val double = number.toDouble()
        if (!double.isFinite() || double % 1.0 != 0.0 || double > MAX_SAFE_INTEGER || double < -MAX_SAFE_INTEGER) {
            throw IllegalArgumentException("Il backup contiene $label non validi.")
        }
        return double.toLong()
    }

    private fun <T> mergeById(
        local: List<T>,
        imported: List<T>,
        deletedIds: Set<Long>,
        id: (T) -> Long,
        updatedAt: (T) -> Long
    ): List<T> {
        val merged = local.filterNot { id(it) in deletedIds }.associateByTo(mutableMapOf(), id)
        imported.forEach { item ->
            val itemId = id(item)
            if (itemId in deletedIds) return@forEach
            val existing = merged[itemId]
            if (existing == null) {
                merged[itemId] = item
            } else if (updatedAt(item) > updatedAt(existing)) {
                merged[itemId] = item
            }
        }
        return merged.values.toList()
    }
}
