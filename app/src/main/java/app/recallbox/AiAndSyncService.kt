package app.recallbox

import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ExtractedBundle(
    val deck: Deck,
    val concepts: List<Concept>,
    val questions: List<Question>
)

data class OpenEvalResult(
    val score: Double,
    val passed: Boolean,
    val feedback: String
)

object AiService {
    private const val PROMPT_EXTRACT = """
Sei un tutor universitario esperto. Analizza il materiale fornito (appunti, testo o foto), estrai i concetti chiave fondamentali e genera domande di verifica per ciascun concetto (alternando domande a risposta multipla "mcq" e domande a risposta aperta "open").
Rispondi SOLO con JSON valido nel formato:
{
  "deckTitle": "Titolo sintetico dell'argomento",
  "concepts": [
    {
      "tempId": "c1",
      "title": "Titolo del concetto",
      "summary": "Spiegazione sintetica e precisa in 1-2 frasi"
    }
  ],
  "questions": [
    {
      "conceptTempId": "c1",
      "type": "mcq",
      "prompt": "Domanda a risposta multipla",
      "options": ["Opzione A", "Opzione B", "Opzione C", "Opzione D"],
      "correctIndex": 0,
      "expectedAnswer": "Spiegazione breve del perché la risposta è corretta"
    },
    {
      "conceptTempId": "c1",
      "type": "open",
      "prompt": "Domanda aperta che richiede definizione o ragionamento",
      "options": [],
      "correctIndex": -1,
      "expectedAnswer": "Risposta modello con i punti chiave attesi"
    }
  ]
}
"""

    private const val PROMPT_GRADE = """
Sei un esaminatore universitario. Valuta la risposta dello studente confrontandola con la risposta attesa per la domanda indicata.
Rispondi SOLO con JSON valido nel formato:
{"score": 0.0, "passed": false, "feedback": "Spiegazione breve e chiara di cosa è corretto e cosa eventualmente manca"}
Regole: score è un numero tra 0.0 e 1.0; passed è true se score >= 0.6.
"""

    suspend fun generateFromText(cfg: AppCfg, text: String, customTitle: String = ""): ExtractedBundle =
        withContext(Dispatchers.IO) {
            val messages = JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", PROMPT_EXTRACT.trim()))
                put(JSONObject().put("role", "user").put("content", text.trim()))
            }
            val model = cfg.model.trim().ifEmpty { "llama-3.3-70b-versatile" }
            val parsed = callOpenAi(cfg, model, messages)
            normalizeBundle(parsed, customTitle)
        }

    suspend fun generateFromImage(
        cfg: AppCfg,
        bitmap: Bitmap,
        note: String = "",
        customTitle: String = ""
    ): ExtractedBundle = withContext(Dispatchers.IO) {
        val dataUrl = compressBitmap(bitmap)
        val userText = if (note.trim().isNotEmpty()) {
            "Estrai i concetti chiave e genera le domande da questa foto. Note utente: ${note.trim()}"
        } else {
            "Estrai i concetti chiave e genera le domande da questi appunti o slide."
        }
        val contentArr = JSONArray().apply {
            put(JSONObject().put("type", "text").put("text", userText))
            put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", dataUrl)))
        }
        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", PROMPT_EXTRACT.trim()))
            put(JSONObject().put("role", "user").put("content", contentArr))
        }
        val model = cfg.visionModel.trim().ifEmpty {
            cfg.model.trim().ifEmpty { "meta-llama/llama-4-scout-17b-16e-instruct" }
        }
        val parsed = callOpenAi(cfg, model, messages)
        normalizeBundle(parsed, customTitle)
    }

    suspend fun evaluateOpenAnswer(
        cfg: AppCfg,
        questionPrompt: String,
        expectedAnswer: String,
        userAnswer: String
    ): OpenEvalResult = withContext(Dispatchers.IO) {
        val userContent = "Domanda: $questionPrompt\nRisposta attesa: $expectedAnswer\nRisposta studente: $userAnswer"
        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", PROMPT_GRADE.trim()))
            put(JSONObject().put("role", "user").put("content", userContent))
        }
        val model = cfg.model.trim().ifEmpty { "llama-3.3-70b-versatile" }
        val parsed = callOpenAi(cfg, model, messages)
        val rawScore = parsed.optDouble("score", 0.0)
        val score = if (rawScore.isFinite()) min(1.0, max(0.0, rawScore)) else 0.0
        val passed = if (parsed.has("passed")) parsed.optBoolean("passed", score >= 0.6) else score >= 0.6
        val feedback = parsed.optString("feedback", "").trim().take(400)
            .ifEmpty { if (passed) "Risposta corretta." else "Risposta incompleta." }
        OpenEvalResult(score, passed, feedback)
    }

    private fun compressBitmap(bitmap: Bitmap, maxDim: Int = 1024, quality: Int = 82): String {
        val w = bitmap.width
        val h = bitmap.height
        val scaled = if (w > maxDim || h > maxDim) {
            if (w > h) {
                Bitmap.createScaledBitmap(bitmap, maxDim, (h * maxDim / w.toFloat()).roundToInt(), true)
            } else {
                Bitmap.createScaledBitmap(bitmap, (w * maxDim / h.toFloat()).roundToInt(), maxDim, true)
            }
        } else bitmap

        val baos = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        return "data:image/jpeg;base64,$b64"
    }

    private fun callOpenAi(cfg: AppCfg, model: String, messages: JSONArray): JSONObject {
        val apiKey = cfg.key.trim()
        require(apiKey.isNotEmpty()) { "Inserisci il Token API IA nelle Impostazioni." }

        var endpoint = cfg.url.trim().trimEnd('/')
        if (!endpoint.endsWith("/chat/completions")) endpoint += "/chat/completions"
        val url = URL(endpoint)
        val localHosts = setOf("localhost", "127.0.0.1", "::1", "[::1]")
        require(
            url.userInfo == null &&
                (url.protocol == "https" || (url.protocol == "http" && url.host.lowercase() in localHosts))
        ) {
            "L’endpoint IA deve usare HTTPS (HTTP è consentito solo su localhost)."
        }

        fun post(useJsonFormat: Boolean): Pair<Int, String> {
            val payload = JSONObject().apply {
                put("model", model)
                put("temperature", 0.2)
                put("messages", messages)
                if (useJsonFormat) put("response_format", JSONObject().put("type", "json_object"))
            }
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 30_000
                readTimeout = 60_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Authorization", "Bearer $apiKey")
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            conn.disconnect()
            return code to text
        }

        var (code, body) = post(true)
        if (code == 400 && body.lowercase().contains("response_format")) {
            val retry = post(false)
            code = retry.first
            body = retry.second
        }
        if (code !in 200..299) {
            throw IllegalStateException("Errore API ($code): ${body.take(140)}")
        }

        val root = JSONObject(body)
        val content = root.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content", "") ?: ""
        return extractFirstJsonObject(content)
    }

    private fun extractFirstJsonObject(raw: String): JSONObject {
        val start = raw.indexOf('{')
        if (start < 0) throw IllegalStateException("Risposta IA non valida. Riprova.")
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until raw.length) {
            val c = raw[i]
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
                continue
            }
            if (c == '"') inString = true
            else if (c == '{') depth++
            else if (c == '}') {
                depth--
                if (depth == 0) return JSONObject(raw.substring(start, i + 1))
            }
        }
        throw IllegalStateException("Risposta IA non valida. Riprova.")
    }

    private fun normalizeBundle(parsed: JSONObject, customTitle: String): ExtractedBundle {
        val rawConcepts = parsed.optJSONArray("concepts") ?: JSONArray()
        val rawQuestions = parsed.optJSONArray("questions") ?: JSONArray()
        require(rawConcepts.length() > 0 && rawQuestions.length() > 0) {
            "L’IA non ha estratto concetti o domande sufficienti. Riprova."
        }

        val now = System.currentTimeMillis()
        val deckId = IdGen.nextId()
        val title = customTitle.trim().ifEmpty { parsed.optString("deckTitle", "Nuovo argomento") }
            .trim().take(90).ifEmpty { "Nuovo argomento" }

        val tempMap = mutableMapOf<String, Long>()
        val concepts = (0 until rawConcepts.length()).map { i ->
            val o = rawConcepts.getJSONObject(i)
            val realId = IdGen.nextId()
            val tempId = o.optString("tempId", "")
            if (tempId.isNotEmpty()) tempMap[tempId] = realId
            Concept(
                id = realId,
                deckId = deckId,
                title = o.optString("title", "Concetto ${i + 1}").trim().take(100),
                summary = o.optString("summary", "").trim().take(500),
                updatedAt = now
            )
        }

        val fallbackCid = concepts.first().id
        val questions = (0 until rawQuestions.length()).mapNotNull { i ->
            val o = rawQuestions.getJSONObject(i)
            val cid = tempMap[o.optString("conceptTempId", "")] ?: fallbackCid
            val prompt = o.optString("prompt", "").trim().take(400)
            if (prompt.isEmpty()) return@mapNotNull null

            val optsArr = o.optJSONArray("options")
            val rawOpts = if (optsArr != null) {
                (0 until min(4, optsArr.length())).map { optsArr.optString(it, "").trim().take(200) }
            } else emptyList()

            val isMcq = o.optString("type", "mcq") == "mcq" && rawOpts.size >= 2
            val rawIdx = o.optInt("correctIndex", 0)
            val correctIdx = if (isMcq && rawIdx in rawOpts.indices) rawIdx else if (isMcq) 0 else -1
            val expected = o.optString("expectedAnswer", if (isMcq) rawOpts[correctIdx] else "")
                .trim().take(500)

            Question(
                id = IdGen.nextId(),
                deckId = deckId,
                conceptId = cid,
                type = if (isMcq) "mcq" else "open",
                prompt = prompt,
                options = if (isMcq) rawOpts else emptyList(),
                correctIndex = correctIdx,
                expectedAnswer = expected,
                updatedAt = now
            )
        }

        require(questions.isNotEmpty()) { "Nessuna domanda valida generata. Riprova." }
        return ExtractedBundle(Deck(deckId, title, now), concepts, questions)
    }
}

object GistSyncService {
    suspend fun sync(state: RecallState): Pair<RecallState, String> = withContext(Dispatchers.IO) {
        val token = state.cfg.ghToken.trim()
        require(token.isNotEmpty()) { "Token GitHub mancante" }

        var activeGistId = state.cfg.gistId.trim()

        if (activeGistId.isNotEmpty()) {
            val (code, _) = githubReq("https://api.github.com/gists/$activeGistId", "GET", token)
            if (code == 404) activeGistId = ""
            else if (code != 200) throw IllegalStateException("Errore Gist ($code)")
        }

        if (activeGistId.isEmpty()) {
            val (code, body) = githubReq("https://api.github.com/gists?per_page=50", "GET", token)
            if (code !in 200..299) throw IllegalStateException("Token GitHub non valido ($code)")
            val arr = JSONArray(body)
            for (i in 0 until arr.length()) {
                val g = arr.getJSONObject(i)
                val files = g.optJSONObject("files")
                if (files != null && files.has(SYNC_FILENAME)) {
                    activeGistId = g.getString("id")
                    break
                }
            }
        }

        if (activeGistId.isEmpty()) {
            val payload = encodePayload(state)
            val bodyObj = JSONObject().apply {
                put("description", "RecallBox Sync Data")
                put("public", false)
                put("files", JSONObject().put(SYNC_FILENAME, JSONObject().put("content", payload)))
            }
            val (code, body) = githubReq("https://api.github.com/gists", "POST", token, bodyObj.toString())
            if (code !in 200..299) throw IllegalStateException("Creazione Gist fallita ($code)")
            val newId = JSONObject(body).getString("id")
            return@withContext state.copy(cfg = state.cfg.copy(gistId = newId)) to "Gist creato & sincronizzato"
        }

        val (getCode, getBody) = githubReq("https://api.github.com/gists/$activeGistId", "GET", token)
        if (getCode != 200) throw IllegalStateException("Lettura Gist fallita ($getCode)")
        val content = extractContent(getBody, token)
        val remote = JSONObject(content)

        val mergedDeleted = state.deletedIds.toMutableSet()
        remote.optJSONArray("deletedIds")?.let { arr ->
            for (i in 0 until arr.length()) {
                val id = arr.optLong(i, 0L)
                if (id != 0L) mergedDeleted.add(id)
            }
        }

        val mergedDecks = mergeDecks(state.decks, LocalStore.parseDecks(remote.optJSONArray("decks")?.toString() ?: "[]"), mergedDeleted)
        val validDeckIds = mergedDecks.map { it.id }.toSet()

        val mergedConcepts = mergeConcepts(state.concepts, LocalStore.parseConcepts(remote.optJSONArray("concepts")?.toString() ?: "[]"), mergedDeleted)
            .filter { it.deckId in validDeckIds }
        val validConceptIds = mergedConcepts.map { it.id }.toSet()

        val mergedQuestions = mergeQuestions(state.questions, LocalStore.parseQuestions(remote.optJSONArray("questions")?.toString() ?: "[]"), mergedDeleted)
            .filter { it.deckId in validDeckIds && it.conceptId in validConceptIds }

        val remoteProgress = LocalStore.parseProgress(remote.optJSONObject("progress")?.toString() ?: "{}")
        val mergedProgress = mutableMapOf<Long, ConceptProgress>()
        for (cid in (state.progress.keys + remoteProgress.keys)) {
            if (cid in mergedDeleted || cid !in validConceptIds) continue
            val loc = state.progress[cid]
            val rem = remoteProgress[cid]
            mergedProgress[cid] = when {
                loc != null && rem == null -> loc
                rem != null && loc == null -> rem
                loc != null && rem != null -> if (loc.updatedAt >= rem.updatedAt) loc else rem
                else -> continue
            }
        }

        val trimmedDeleted = mergedDeleted.toList().takeLast(500).toSet()
        val mergedState = RecallState(
            cfg = state.cfg.copy(gistId = activeGistId),
            decks = mergedDecks,
            concepts = mergedConcepts,
            questions = mergedQuestions,
            progress = mergedProgress,
            deletedIds = trimmedDeleted
        )

        val patchBody = JSONObject().put(
            "files",
            JSONObject().put(SYNC_FILENAME, JSONObject().put("content", encodePayload(mergedState)))
        )
        val (patchCode, patchResp) = githubReq("https://api.github.com/gists/$activeGistId", "PATCH", token, patchBody.toString())
        if (patchCode !in 200..299) {
            throw IllegalStateException("Aggiornamento Gist fallito ($patchCode): ${patchResp.take(140)}")
        }
        val time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        mergedState to "Sincronizzato alle $time"
    }

    private fun mergeDecks(local: List<Deck>, remote: List<Deck>, deleted: Set<Long>): List<Deck> {
        val map = LinkedHashMap<Long, Deck>()
        remote.filter { it.id !in deleted }.forEach { map[it.id] = it }
        local.filter { it.id !in deleted }.forEach { loc ->
            val ex = map[loc.id]
            if (ex == null || loc.updatedAt >= ex.updatedAt) map[loc.id] = loc
        }
        return map.values.toList()
    }

    private fun mergeConcepts(local: List<Concept>, remote: List<Concept>, deleted: Set<Long>): List<Concept> {
        val map = LinkedHashMap<Long, Concept>()
        remote.filter { it.id !in deleted }.forEach { map[it.id] = it }
        local.filter { it.id !in deleted }.forEach { loc ->
            val ex = map[loc.id]
            if (ex == null || loc.updatedAt >= ex.updatedAt) map[loc.id] = loc
        }
        return map.values.toList()
    }

    private fun mergeQuestions(local: List<Question>, remote: List<Question>, deleted: Set<Long>): List<Question> {
        val map = LinkedHashMap<Long, Question>()
        remote.filter { it.id !in deleted }.forEach { map[it.id] = it }
        local.filter { it.id !in deleted }.forEach { loc ->
            val ex = map[loc.id]
            if (ex == null || loc.updatedAt >= ex.updatedAt) map[loc.id] = loc
        }
        return map.values.toList()
    }

    private fun encodePayload(state: RecallState): String = JSONObject().apply {
        put("version", 2)
        put("updatedAt", System.currentTimeMillis())
        put("decks", LocalStore.encodeDecks(state.decks))
        put("concepts", LocalStore.encodeConcepts(state.concepts))
        put("questions", LocalStore.encodeQuestions(state.questions))
        put("progress", LocalStore.encodeProgress(state.progress))
        put("deletedIds", JSONArray(state.deletedIds.toList().takeLast(500)))
    }.toString(2)

    private fun extractContent(gistJson: String, token: String): String {
        val files = JSONObject(gistJson).optJSONObject("files")
            ?: throw IllegalStateException("Gist non valido.")
        val target = files.optJSONObject(SYNC_FILENAME)
            ?: throw IllegalStateException("Il Gist non contiene $SYNC_FILENAME.")
        if (target.optBoolean("truncated", false)) {
            val rawUrl = URL(target.getString("raw_url"))
            require(rawUrl.protocol == "https" && rawUrl.host.equals("gist.githubusercontent.com", ignoreCase = true)) {
                "URL Gist raw non valido."
            }
            val conn = (rawUrl.openConnection() as HttpURLConnection).apply {
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (conn.responseCode != 200) throw IllegalStateException("Download Gist raw fallito.")
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        return target.getString("content")
    }

    private fun githubReq(urlStr: String, method: String, token: String, body: String? = null): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 30_000
            readTimeout = 30_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        if (body != null) {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        conn.disconnect()
        return code to text
    }
}