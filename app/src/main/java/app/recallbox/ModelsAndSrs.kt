package app.recallbox

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.min
import kotlin.math.roundToInt

const val SYNC_FILENAME = "recallbox_sync.json"

data class AppCfg(
    val key: String = "",
    val model: String = "llama-3.3-70b-versatile",
    val visionModel: String = "meta-llama/llama-4-scout-17b-16e-instruct",
    val url: String = "https://api.groq.com/openai/v1/chat/completions",
    val ghToken: String = "",
    val gistId: String = ""
)

data class Deck(
    val id: Long,
    val title: String,
    val updatedAt: Long = System.currentTimeMillis()
)

data class Concept(
    val id: Long,
    val deckId: Long,
    val title: String,
    val summary: String,
    val updatedAt: Long = System.currentTimeMillis()
)

data class Question(
    val id: Long,
    val deckId: Long,
    val conceptId: Long,
    val type: String, // "mcq" | "open"
    val prompt: String,
    val options: List<String> = emptyList(),
    val correctIndex: Int = 0,
    val expectedAnswer: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

data class ConceptProgress(
    val conceptId: Long,
    val wrongCount: Int,
    val streak: Int,
    val intervalDays: Int,
    val nextReviewDate: String,
    val lastWrongAt: Long,
    val lastUserMistake: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

data class RecallState(
    val cfg: AppCfg = AppCfg(),
    val decks: List<Deck> = emptyList(),
    val concepts: List<Concept> = emptyList(),
    val questions: List<Question> = emptyList(),
    val progress: Map<Long, ConceptProgress> = emptyMap(),
    val deletedIds: Set<Long> = emptySet()
)

object IdGen {
    private val random = SecureRandom()
    fun nextId(): Long {
        val raw = random.nextLong() and ((1L shl 53) - 1L)
        return if (raw == 0L) 1L else raw
    }
}

object SrsEngine {
    private val fmt = DateTimeFormatter.ISO_LOCAL_DATE

    fun todayStr(): String = LocalDate.now().format(fmt)

    fun shiftDate(dateStr: String, days: Long): String {
        val base = runCatching { LocalDate.parse(dateStr, fmt) }.getOrElse { LocalDate.now() }
        return base.plusDays(days).format(fmt)
    }

    fun recordResult(
        progress: Map<Long, ConceptProgress>,
        conceptId: Long,
        isCorrect: Boolean,
        mistakeNote: String = "",
        today: String = todayStr()
    ): Map<Long, ConceptProgress> {
        val prev = progress[conceptId]
        val now = System.currentTimeMillis()

        if (!isCorrect) {
            val updated = ConceptProgress(
                conceptId = conceptId,
                wrongCount = (prev?.wrongCount ?: 0) + 1,
                streak = 0,
                intervalDays = 1,
                nextReviewDate = shiftDate(today, 1),
                lastWrongAt = now,
                lastUserMistake = (mistakeNote.ifBlank { prev?.lastUserMistake ?: "" }).take(240),
                updatedAt = now
            )
            return progress + (conceptId to updated)
        }

        if (prev == null || prev.wrongCount <= 0) return progress

        val nextStreak = prev.streak + 1
        val nextInterval = when (nextStreak) {
            1 -> 2
            2 -> 4
            else -> min(60, (prev.intervalDays.coerceAtLeast(2) * 2.0).roundToInt())
        }
        val updated = prev.copy(
            streak = nextStreak,
            intervalDays = nextInterval,
            nextReviewDate = shiftDate(today, nextInterval.toLong()),
            updatedAt = now
        )
        return progress + (conceptId to updated)
    }

    fun dueConcepts(
        progress: Map<Long, ConceptProgress>,
        concepts: List<Concept>,
        today: String = todayStr()
    ): List<Concept> {
        return concepts.filter { c ->
            val p = progress[c.id]
            p != null && p.wrongCount > 0 && p.nextReviewDate <= today
        }.sortedWith(
            compareBy<Concept> { progress[it.id]?.nextReviewDate ?: "9999-12-31" }
                .thenByDescending { progress[it.id]?.wrongCount ?: 0 }
        )
    }

    fun pickQuestion(questions: List<Question>, conceptId: Long): Question? {
        val pool = questions.filter { it.conceptId == conceptId }
        return if (pool.isEmpty()) null else pool.random()
    }
}

object LocalStore {
    private const val PREFS = "recallbox_prefs_v1"

    fun load(context: Context): RecallState {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val (apiKey, ghPat) = SecureCredentials.load(context)
        val cfg = AppCfg(
            key = apiKey,
            model = sp.getString("model", "llama-3.3-70b-versatile") ?: "llama-3.3-70b-versatile",
            visionModel = sp.getString("visionModel", "meta-llama/llama-4-scout-17b-16e-instruct")
                ?: "meta-llama/llama-4-scout-17b-16e-instruct",
            url = sp.getString("url", "https://api.groq.com/openai/v1/chat/completions")
                ?: "https://api.groq.com/openai/v1/chat/completions",
            ghToken = ghPat,
            gistId = sp.getString("gistId", "") ?: ""
        )

        val decks = parseDecks(sp.getString("decks", "[]") ?: "[]")
        val concepts = parseConcepts(sp.getString("concepts", "[]") ?: "[]")
        val questions = parseQuestions(sp.getString("questions", "[]") ?: "[]")
        val progress = parseProgress(sp.getString("progress", "{}") ?: "{}")
        val deletedIds = parseDeleted(sp.getString("deletedIds", "[]") ?: "[]")

        return RecallState(cfg, decks, concepts, questions, progress, deletedIds)
    }

    fun save(context: Context, state: RecallState) {
        SecureCredentials.save(context, state.cfg.key, state.cfg.ghToken)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("model", state.cfg.model)
            .putString("visionModel", state.cfg.visionModel)
            .putString("url", state.cfg.url)
            .putString("gistId", state.cfg.gistId)
            .putString("decks", encodeDecks(state.decks).toString())
            .putString("concepts", encodeConcepts(state.concepts).toString())
            .putString("questions", encodeQuestions(state.questions).toString())
            .putString("progress", encodeProgress(state.progress).toString())
            .putString("deletedIds", JSONArray(state.deletedIds.toList().takeLast(500)).toString())
            .apply()
    }

    fun encodeDecks(list: List<Deck>): JSONArray = JSONArray().apply {
        list.forEach { d ->
            put(JSONObject().apply {
                put("id", d.id)
                put("title", d.title)
                put("updatedAt", d.updatedAt)
            })
        }
    }

    fun parseDecks(raw: String): List<Deck> {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optLong("id", 0L)
            if (id == 0L) return@mapNotNull null
            Deck(id, o.optString("title", "Argomento"), o.optLong("updatedAt", 0L))
        }
    }

    fun encodeConcepts(list: List<Concept>): JSONArray = JSONArray().apply {
        list.forEach { c ->
            put(JSONObject().apply {
                put("id", c.id)
                put("deckId", c.deckId)
                put("title", c.title)
                put("summary", c.summary)
                put("updatedAt", c.updatedAt)
            })
        }
    }

    fun parseConcepts(raw: String): List<Concept> {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optLong("id", 0L)
            if (id == 0L) return@mapNotNull null
            Concept(
                id = id,
                deckId = o.optLong("deckId", 0L),
                title = o.optString("title", "Concetto"),
                summary = o.optString("summary", ""),
                updatedAt = o.optLong("updatedAt", 0L)
            )
        }
    }

    fun encodeQuestions(list: List<Question>): JSONArray = JSONArray().apply {
        list.forEach { q ->
            put(JSONObject().apply {
                put("id", q.id)
                put("deckId", q.deckId)
                put("conceptId", q.conceptId)
                put("type", q.type)
                put("prompt", q.prompt)
                put("options", JSONArray(q.options))
                put("correctIndex", q.correctIndex)
                put("expectedAnswer", q.expectedAnswer)
                put("updatedAt", q.updatedAt)
            })
        }
    }

    fun parseQuestions(raw: String): List<Question> {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optLong("id", 0L)
            if (id == 0L) return@mapNotNull null
            val optsArr = o.optJSONArray("options")
            val opts = if (optsArr != null) {
                (0 until optsArr.length()).map { optsArr.optString(it, "") }
            } else emptyList()
            Question(
                id = id,
                deckId = o.optLong("deckId", 0L),
                conceptId = o.optLong("conceptId", 0L),
                type = o.optString("type", "mcq"),
                prompt = o.optString("prompt", ""),
                options = opts,
                correctIndex = o.optInt("correctIndex", 0),
                expectedAnswer = o.optString("expectedAnswer", ""),
                updatedAt = o.optLong("updatedAt", 0L)
            )
        }
    }

    fun encodeProgress(map: Map<Long, ConceptProgress>): JSONObject = JSONObject().apply {
        map.forEach { (k, p) ->
            put(k.toString(), JSONObject().apply {
                put("conceptId", p.conceptId)
                put("wrongCount", p.wrongCount)
                put("streak", p.streak)
                put("intervalDays", p.intervalDays)
                put("nextReviewDate", p.nextReviewDate)
                put("lastWrongAt", p.lastWrongAt)
                put("lastUserMistake", p.lastUserMistake)
                put("updatedAt", p.updatedAt)
            })
        }
    }

    fun parseProgress(raw: String): Map<Long, ConceptProgress> {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = mutableMapOf<Long, ConceptProgress>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val cid = k.toLongOrNull() ?: continue
            val p = obj.optJSONObject(k) ?: continue
            out[cid] = ConceptProgress(
                conceptId = cid,
                wrongCount = p.optInt("wrongCount", 0),
                streak = p.optInt("streak", 0),
                intervalDays = p.optInt("intervalDays", 1),
                nextReviewDate = p.optString("nextReviewDate", SrsEngine.todayStr()),
                lastWrongAt = p.optLong("lastWrongAt", 0L),
                lastUserMistake = p.optString("lastUserMistake", ""),
                updatedAt = p.optLong("updatedAt", 0L)
            )
        }
        return out
    }

    fun parseDeleted(raw: String): Set<Long> {
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptySet()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optLong(i, 0L).takeIf { it != 0L }
        }.toSet()
    }
}