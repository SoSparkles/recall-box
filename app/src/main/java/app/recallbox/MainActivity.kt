package app.recallbox

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.InputStream

private val BgColor = Color(0xFF14181A)
private val SfColor = Color(0xFF1D2326)
private val LnColor = Color(0xFF2B3338)
private val TxColor = Color(0xFFE6E9E4)
private val MtColor = Color(0xFF8D9A96)
private val AcColor = Color(0xFF7FB7A4)
private val AcDarkColor = Color(0xFF0F1A16)
private val WaColor = Color(0xFFD9A35F)
private val RdColor = Color(0xFFD96B6B)

private val AppColorScheme = darkColorScheme(
    primary = AcColor,
    onPrimary = AcDarkColor,
    background = BgColor,
    onBackground = TxColor,
    surface = SfColor,
    onSurface = TxColor,
    outline = LnColor,
    error = RdColor
)

data class QuizSession(
    val title: String,
    val questions: List<Question>
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = AppColorScheme) {
                Surface(modifier = Modifier.fillMaxSize(), color = BgColor) {
                    RecallBoxApp()
                }
            }
        }
    }
}

@Composable
fun RecallBoxApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var state by remember { mutableStateOf(LocalStore.load(context)) }
    var deckTitle by remember { mutableStateOf("") }
    var studyText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf("") }
    var statusIsInfo by remember { mutableStateOf(false) }
    var syncStatus by remember {
        mutableStateOf(if (state.cfg.ghToken.isBlank()) "Sync non configurato" else "Gist attivo")
    }

    var availableUpdate by remember { mutableStateOf<ReleaseUpdateInfo?>(null) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var downloadingUpdate by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var updateMessage by remember { mutableStateOf("") }

    var settingsOpen by remember { mutableStateOf(false) }
    var backupMenuExpanded by remember { mutableStateOf(false) }
    var selectedDeckId by remember { mutableStateOf<Long?>(null) }
    var activeQuiz by remember { mutableStateOf<QuizSession?>(null) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    var debounceCounter by remember { mutableIntStateOf(0) }

    fun updateState(next: RecallState, triggerAutoSync: Boolean = true) {
        state = next
        LocalStore.save(context, next)
        if (triggerAutoSync && next.cfg.ghToken.isNotBlank()) {
            debounceCounter++
        }
    }

    val backupExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            try {
                val output = context.contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("Impossibile creare il file di backup.")
                output.bufferedWriter(Charsets.UTF_8).use { it.write(RecallStateTransfer.encode(state)) }
                statusMsg = "Backup esportato. Token e impostazioni non inclusi."
                statusIsInfo = true
            } catch (e: Exception) {
                statusMsg = e.message ?: "Impossibile esportare il backup."
                statusIsInfo = false
            }
        }
    }

    val backupImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Impossibile leggere il file selezionato.")
                val raw = input.use(::readTransferText)
                val result = RecallStateTransfer.merge(state, raw)
                updateState(result.state)
                statusMsg =
                    "Backup unito: ${result.added.decks} nuovi mazzi, " +
                        "${result.added.concepts} concetti e ${result.added.questions} domande."
                statusIsInfo = true
            } catch (e: Exception) {
                statusMsg = e.message ?: "Impossibile importare il backup."
                statusIsInfo = false
            }
        }
    }

    suspend fun checkUpdates(manual: Boolean) {
        if (checkingUpdate) return
        checkingUpdate = true
        if (manual) updateMessage = "Controllo aggiornamenti..."
        try {
            val found = AppUpdater.checkForUpdate()
            availableUpdate = found
            updateMessage = if (found != null) {
                "Nuova versione disponibile: ${found.tagName}"
            } else if (manual) {
                "Hai già l'ultima versione (v${AppUpdater.currentVersionName()})."
            } else {
                ""
            }
        } catch (e: Exception) {
            if (manual) {
                updateMessage = e.message ?: "Errore controllo aggiornamenti."
            }
        } finally {
            checkingUpdate = false
        }
    }

    suspend fun performSync(manual: Boolean) {
        if (isSyncing || state.cfg.ghToken.isBlank()) return
        isSyncing = true
        syncStatus = "Sincronizzazione..."
        try {
            val (merged, msg) = GistSyncService.sync(state)
            state = merged
            LocalStore.save(context, merged)
            syncStatus = msg
            if (manual) {
                statusMsg = msg
                statusIsInfo = true
            }
        } catch (e: Exception) {
            syncStatus = "Errore sync"
            if (manual) {
                statusMsg = "Sync: ${e.message ?: "errore"}"
                statusIsInfo = false
            }
        } finally {
            isSyncing = false
        }
    }

    LaunchedEffect(Unit) {
        launch { checkUpdates(manual = false) }
        if (state.cfg.ghToken.isNotBlank()) {
            performSync(manual = false)
        }
    }

    LaunchedEffect(debounceCounter) {
        if (debounceCounter > 0) {
            delay(4000)
            performSync(manual = false)
        }
    }

    fun handleBitmap(bitmap: Bitmap) {
        if (busy) return
        scope.launch {
            busy = true
            statusMsg = "Analisi foto e generazione domande con IA…"
            statusIsInfo = true
            try {
                val bundle = AiService.generateFromImage(state.cfg, bitmap, studyText, deckTitle)
                val next = state.copy(
                    decks = listOf(bundle.deck) + state.decks,
                    concepts = state.concepts + bundle.concepts,
                    questions = state.questions + bundle.questions
                )
                updateState(next)
                deckTitle = ""
                studyText = ""
                selectedDeckId = bundle.deck.id
                statusMsg = "Estratti ${bundle.concepts.size} concetti dalla foto!"
                statusIsInfo = true
            } catch (e: Exception) {
                statusMsg = e.message ?: "Errore analisi foto."
                statusIsInfo = false
            } finally {
                busy = false
            }
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            val bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            if (bmp != null) handleBitmap(bmp)
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        val uri = pendingCameraUri
        if (success && uri != null) {
            val bmp = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            if (bmp != null) handleBitmap(bmp)
        }
    }

    fun launchCamera() {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        pendingCameraUri = uri
        cameraLauncher.launch(uri)
    }

    val dueConcepts = remember(state.progress, state.concepts) {
        SrsEngine.dueConcepts(state.progress, state.concepts)
    }
    val conceptsById = remember(state.concepts) {
        state.concepts.associateBy { it.id }
    }

    if (activeQuiz != null) {
        QuizScreen(
            session = activeQuiz!!,
            conceptsById = conceptsById,
            cfg = state.cfg,
            onAnswerRecorded = { conceptId, isCorrect, mistakeNote ->
                val nextProgress = SrsEngine.recordResult(
                    progress = state.progress,
                    conceptId = conceptId,
                    isCorrect = isCorrect,
                    mistakeNote = mistakeNote
                )
                updateState(state.copy(progress = nextProgress))
            },
            onExit = { activeQuiz = null }
        )
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp)
    ) {
        // Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text("RecallBox", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(syncStatus, style = MaterialTheme.typography.bodySmall, color = MtColor)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { scope.launch { performSync(manual = true) } },
                        enabled = !isSyncing && state.cfg.ghToken.isNotBlank(),
                        border = BorderStroke(1.dp, LnColor),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(if (isSyncing) "..." else "↻ Sync", color = TxColor)
                    }
                    Box {
                        OutlinedButton(
                            onClick = { backupMenuExpanded = true },
                            border = BorderStroke(1.dp, LnColor),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Backup", color = TxColor)
                        }
                        DropdownMenu(
                            expanded = backupMenuExpanded,
                            onDismissRequest = { backupMenuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Esporta backup") },
                                onClick = {
                                    backupMenuExpanded = false
                                    backupExportLauncher.launch("recallbox-backup-${SrsEngine.todayStr()}.json")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Importa backup") },
                                onClick = {
                                    backupMenuExpanded = false
                                    backupImportLauncher.launch(arrayOf("application/json", "text/*"))
                                }
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = { settingsOpen = true },
                        border = BorderStroke(1.dp, LnColor),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Impostazioni", color = TxColor)
                    }
                }
            }
        }

        // Banner Aggiornamento Disponibile
        val update = availableUpdate
        if (update != null) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = SfColor),
                    border = BorderStroke(1.dp, AcColor),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Aggiornamento disponibile (${update.tagName})",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = AcColor
                                )
                                Text(
                                    "Versione installata: v${AppUpdater.currentVersionName()}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MtColor
                                )
                            }
                            Button(
                                onClick = {
                                    scope.launch {
                                        downloadingUpdate = true
                                        downloadProgress = 0f
                                        updateMessage = ""
                                        try {
                                            AppUpdater.downloadAndInstall(context, update) { progress ->
                                                downloadProgress = progress
                                            }
                                        } catch (e: Exception) {
                                            updateMessage = e.message ?: "Errore aggiornamento."
                                        } finally {
                                            downloadingUpdate = false
                                        }
                                    }
                                },
                                enabled = !downloadingUpdate,
                                colors = ButtonDefaults.buttonColors(containerColor = AcColor, contentColor = AcDarkColor),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text(if (downloadingUpdate) "Download..." else "Aggiorna", fontWeight = FontWeight.Bold)
                            }
                        }

                        if (downloadingUpdate) {
                            LinearProgressIndicator(
                                progress = { downloadProgress },
                                modifier = Modifier.fillMaxWidth(),
                                color = AcColor,
                                trackColor = LnColor
                            )
                        }

                        if (updateMessage.isNotEmpty()) {
                            Text(updateMessage, style = MaterialTheme.typography.bodySmall, color = WaColor)
                        }
                    }
                }
            }
        }

        // Banner configurazione iniziale se manca Token IA
        if (state.cfg.key.isBlank()) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { settingsOpen = true },
                    colors = CardDefaults.cardColors(containerColor = SfColor),
                    border = BorderStroke(1.dp, WaColor),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Inserisci il Token API IA nelle Impostazioni per iniziare.",
                            style = MaterialTheme.typography.bodySmall,
                            color = WaColor,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Configura →", style = MaterialTheme.typography.labelMedium, color = WaColor, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Card Ripasso Errori di Oggi
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = SfColor),
                border = BorderStroke(1.dp, LnColor),
                shape = RoundedCornerShape(20.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "RIPASSO ERRORI DI OGGI",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = WaColor
                        )
                        Text(
                            "${dueConcepts.size}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = WaColor
                        )
                    }

                    if (dueConcepts.isEmpty()) {
                        Text(
                            "Nessun argomento sbagliato da ripassare oggi.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MtColor
                        )
                    } else {
                        dueConcepts.take(4).forEach { c ->
                            val wrongs = state.progress[c.id]?.wrongCount ?: 1
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    c.title,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("$wrongs err.", style = MaterialTheme.typography.bodySmall, color = WaColor)
                            }
                        }
                        Button(
                            onClick = {
                                val qs = dueConcepts.mapNotNull { SrsEngine.pickQuestion(state.questions, it.id) }
                                activeQuiz = QuizSession("Ripasso argomenti sbagliati", qs)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = WaColor, contentColor = AcDarkColor),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Ripassa ora (${dueConcepts.size})", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // Card Estrazione IA
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = SfColor),
                border = BorderStroke(1.dp, LnColor),
                shape = RoundedCornerShape(20.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "ESTRAI CONCETTI & DOMANDE",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = AcColor
                        )
                        if (studyText.isNotEmpty() || deckTitle.isNotEmpty()) {
                            Text(
                                "Pulisci",
                                style = MaterialTheme.typography.labelSmall,
                                color = MtColor,
                                modifier = Modifier.clickable {
                                    studyText = ""
                                    deckTitle = ""
                                }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = deckTitle,
                        onValueChange = { deckTitle = it },
                        placeholder = { Text("Titolo argomento (opzionale)", color = MtColor) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )
                    OutlinedTextField(
                        value = studyText,
                        onValueChange = { studyText = it },
                        placeholder = { Text("Incolla appunti o testo da studiare...", color = MtColor) },
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { launchCamera() },
                            enabled = !busy,
                            border = BorderStroke(1.dp, LnColor),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Scatta", color = TxColor)
                        }
                        OutlinedButton(
                            onClick = { galleryLauncher.launch("image/*") },
                            enabled = !busy,
                            border = BorderStroke(1.dp, LnColor),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Foto", color = TxColor)
                        }
                        Button(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    statusMsg = "Estrazione concetti chiave con IA…"
                                    statusIsInfo = true
                                    try {
                                        val bundle = AiService.generateFromText(state.cfg, studyText, deckTitle)
                                        val next = state.copy(
                                            decks = listOf(bundle.deck) + state.decks,
                                            concepts = state.concepts + bundle.concepts,
                                            questions = state.questions + bundle.questions
                                        )
                                        updateState(next)
                                        deckTitle = ""
                                        studyText = ""
                                        selectedDeckId = bundle.deck.id
                                        statusMsg = "Creati ${bundle.concepts.size} concetti e ${bundle.questions.size} domande!"
                                        statusIsInfo = true
                                    } catch (e: Exception) {
                                        statusMsg = e.message ?: "Errore generazione."
                                        statusIsInfo = false
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                            enabled = !busy && studyText.isNotBlank(),
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = AcColor, contentColor = AcDarkColor),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(if (busy) "Attendi..." else "Genera", fontWeight = FontWeight.SemiBold)
                        }
                    }

                    if (statusMsg.isNotEmpty()) {
                        Text(
                            statusMsg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (statusIsInfo) AcColor else WaColor
                        )
                    }
                }
            }
        }

        // Lista Argomenti o Dettaglio Argomento
        val activeDeck = state.decks.find { it.id == selectedDeckId }
        if (activeDeck != null) {
            val deckDue = dueConcepts.filter { it.deckId == activeDeck.id }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "← Tutti gli argomenti",
                        color = AcColor,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.clickable { selectedDeckId = null }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (deckDue.isNotEmpty()) {
                            Button(
                                onClick = {
                                    val qs = deckDue.mapNotNull { SrsEngine.pickQuestion(state.questions, it.id) }
                                    activeQuiz = QuizSession("Errori: ${activeDeck.title}", qs)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = WaColor, contentColor = AcDarkColor),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("Errori (${deckDue.size})", fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Button(
                            onClick = {
                                val qs = state.questions.filter { it.deckId == activeDeck.id }
                                activeQuiz = QuizSession(activeDeck.title, qs)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AcColor, contentColor = AcDarkColor),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Avvia quiz", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            val deckConcepts = state.concepts.filter { it.deckId == activeDeck.id }
            items(deckConcepts, key = { it.id }) { concept ->
                val prog = state.progress[concept.id]
                Card(
                    colors = CardDefaults.cardColors(containerColor = SfColor),
                    border = BorderStroke(1.dp, LnColor),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(concept.title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            if (prog != null && prog.wrongCount > 0) {
                                Text("Ripasso: ${prog.nextReviewDate}", style = MaterialTheme.typography.labelSmall, color = WaColor)
                            }
                        }
                        Text(concept.summary, style = MaterialTheme.typography.bodySmall, color = MtColor)
                    }
                }
            }
        } else {
            item {
                Text(
                    "I tuoi argomenti (${state.decks.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            items(state.decks, key = { it.id }) { deck ->
                val cCount = state.concepts.count { it.deckId == deck.id }
                val qCount = state.questions.count { it.deckId == deck.id }
                val dueCount = dueConcepts.count { it.deckId == deck.id }
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { selectedDeckId = deck.id },
                    colors = CardDefaults.cardColors(containerColor = SfColor),
                    border = BorderStroke(1.dp, LnColor),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(deck.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                buildString {
                                    append("$cCount concetti · $qCount domande")
                                    if (dueCount > 0) append(" · $dueCount da ripassare")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (dueCount > 0) WaColor else MtColor
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(
                                onClick = {
                                    val qs = state.questions.filter { it.deckId == deck.id }
                                    activeQuiz = QuizSession(deck.title, qs)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AcColor, contentColor = AcDarkColor),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text("Quiz", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }
                            TextButton(
                                onClick = {
                                    val remConcepts = state.concepts.filter { it.deckId == deck.id }
                                    val remQuestions = state.questions.filter { it.deckId == deck.id }
                                    val del = state.deletedIds + deck.id + remConcepts.map { it.id } + remQuestions.map { it.id }
                                    val nextProg = state.progress - remConcepts.map { it.id }.toSet()
                                    updateState(
                                        state.copy(
                                            decks = state.decks.filterNot { it.id == deck.id },
                                            concepts = state.concepts.filterNot { it.deckId == deck.id },
                                            questions = state.questions.filterNot { it.deckId == deck.id },
                                            progress = nextProg,
                                            deletedIds = del
                                        )
                                    )
                                }
                            ) {
                                Text("Elimina", color = MtColor, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }

    if (settingsOpen) {
        SettingsDialog(
            cfg = state.cfg,
            checkingUpdate = checkingUpdate,
            updateStatusText = updateMessage,
            onCheckUpdates = { scope.launch { checkUpdates(manual = true) } },
            onDismiss = { settingsOpen = false },
            onSave = { newCfg ->
                updateState(state.copy(cfg = newCfg), triggerAutoSync = false)
                settingsOpen = false
                scope.launch { performSync(manual = true) }
            }
        )
    }
}

private fun readTransferText(input: InputStream): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        total += count
        if (total > 10 * 1024 * 1024) {
            throw IllegalArgumentException("Il file di backup supera il limite di 10 MB.")
        }
        output.write(buffer, 0, count)
    }
    return output.toString(Charsets.UTF_8.name())
}

@Composable
private fun QuizScreen(
    session: QuizSession,
    conceptsById: Map<Long, Concept>,
    cfg: AppCfg,
    onAnswerRecorded: (Long, Boolean, String) -> Unit,
    onExit: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var index by remember { mutableIntStateOf(0) }
    var selectedIdx by remember { mutableStateOf<Int?>(null) }
    var openAnswer by remember { mutableStateOf("") }
    var evaluating by remember { mutableStateOf(false) }
    var isCorrectResult by remember { mutableStateOf<Boolean?>(null) }
    var feedbackText by remember { mutableStateOf("") }
    var correctCount by remember { mutableIntStateOf(0) }
    var wrongCount by remember { mutableIntStateOf(0) }
    var errorMsg by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(session.title, fontWeight = FontWeight.Bold, color = AcColor, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = onExit, border = BorderStroke(1.dp, LnColor), shape = RoundedCornerShape(10.dp)) {
                Text("Esci", color = TxColor)
            }
        }

        if (session.questions.isEmpty()) {
            Text("Nessuna domanda disponibile.", color = MtColor)
            return
        }

        if (index >= session.questions.size) {
            Card(
                colors = CardDefaults.cardColors(containerColor = SfColor),
                border = BorderStroke(1.dp, LnColor),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Sessione completata", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("Corrette: $correctCount", color = AcColor, fontWeight = FontWeight.SemiBold)
                    Text("Sbagliate (da ripassare domani): $wrongCount", color = WaColor, fontWeight = FontWeight.SemiBold)
                    Button(
                        onClick = onExit,
                        colors = ButtonDefaults.buttonColors(containerColor = AcColor, contentColor = AcDarkColor),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Torna alla home", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            return
        }

        val q = session.questions[index]
        val concept = conceptsById[q.conceptId]

        Text(
            "Domanda ${index + 1} di ${session.questions.size} · ${if (q.type == "mcq") "Scelta multipla" else "Risposta aperta"}",
            style = MaterialTheme.typography.bodySmall,
            color = MtColor
        )

        if (concept != null) {
            Text("Argomento: ${concept.title}", style = MaterialTheme.typography.labelMedium, color = MtColor)
        }

        Text(q.prompt, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

        if (q.type == "mcq") {
            q.options.forEachIndexed { idx, opt ->
                val border = when {
                    isCorrectResult != null && idx == q.correctIndex -> AcColor
                    isCorrectResult != null && idx == selectedIdx -> RdColor
                    selectedIdx == idx -> AcColor
                    else -> LnColor
                }
                OutlinedButton(
                    onClick = { if (isCorrectResult == null) selectedIdx = idx },
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.5.dp, border),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(opt, color = TxColor, modifier = Modifier.fillMaxWidth())
                }
            }
            if (isCorrectResult == null) {
                Button(
                    onClick = {
                        val chosen = selectedIdx ?: return@Button
                        val ok = chosen == q.correctIndex
                        isCorrectResult = ok
                        feedbackText = q.expectedAnswer.ifBlank {
                            if (ok) "Risposta corretta!" else "Risposta corretta: ${q.options.getOrElse(q.correctIndex) { "" }}"
                        }
                        if (ok) correctCount++ else wrongCount++
                        onAnswerRecorded(q.conceptId, ok, if (ok) "" else q.options.getOrElse(chosen) { "" })
                    },
                    enabled = selectedIdx != null,
                    colors = ButtonDefaults.buttonColors(containerColor = AcColor, contentColor = AcDarkColor),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Conferma risposta", fontWeight = FontWeight.SemiBold)
                }
            }
        } else {
            OutlinedTextField(
                value = openAnswer,
                onValueChange = { openAnswer = it },
                enabled = isCorrectResult == null && !evaluating,
                placeholder = { Text("Scrivi la tua risposta...", color = MtColor) },
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )
            if (isCorrectResult == null) {
                Button(
                    onClick = {
                        scope.launch {
                            evaluating = true
                            errorMsg = ""
                            try {
                                val res = AiService.evaluateOpenAnswer(cfg, q.prompt, q.expectedAnswer, openAnswer)
                                isCorrectResult = res.passed
                                feedbackText = "${res.feedback}\n\nModello: ${q.expectedAnswer}"
                                if (res.passed) correctCount++ else wrongCount++
                                onAnswerRecorded(q.conceptId, res.passed, if (res.passed) "" else openAnswer.take(140))
                            } catch (e: Exception) {
                                errorMsg = e.message ?: "Errore valutazione IA."
                            } finally {
                                evaluating = false
                            }
                        }
                    },
                    enabled = openAnswer.isNotBlank() && !evaluating,
                    colors = ButtonDefaults.buttonColors(containerColor = AcColor, contentColor = AcDarkColor),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(if (evaluating) "Valutazione IA..." else "Verifica con IA", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (errorMsg.isNotEmpty()) {
            Text(errorMsg, color = WaColor, style = MaterialTheme.typography.bodySmall)
        }

        if (isCorrectResult != null) {
            val ok = isCorrectResult == true
            Card(
                colors = CardDefaults.cardColors(containerColor = SfColor),
                border = BorderStroke(1.dp, if (ok) AcColor else WaColor),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (ok) "Corretto!" else "Sbagliato — verrà riproposto domani",
                        color = if (ok) AcColor else WaColor,
                        fontWeight = FontWeight.Bold
                    )
                    Text(feedbackText, style = MaterialTheme.typography.bodySmall)
                    Button(
                        onClick = {
                            selectedIdx = null
                            openAnswer = ""
                            isCorrectResult = null
                            feedbackText = ""
                            errorMsg = ""
                            index++
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AcColor, contentColor = AcDarkColor),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(if (index + 1 < session.questions.size) "Prossima domanda →" else "Vedi riepilogo")
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsDialog(
    cfg: AppCfg,
    checkingUpdate: Boolean,
    updateStatusText: String,
    onCheckUpdates: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (AppCfg) -> Unit
) {
    var ghToken by remember { mutableStateOf(cfg.ghToken) }
    var gistId by remember { mutableStateOf(cfg.gistId) }
    var apiKey by remember { mutableStateOf(cfg.key) }
    var model by remember { mutableStateOf(cfg.model) }
    var visionModel by remember { mutableStateOf(cfg.visionModel) }
    var url by remember { mutableStateOf(cfg.url) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SfColor,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Impostazioni", fontWeight = FontWeight.Bold)
                Text(
                    "v${AppUpdater.currentVersionName()}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MtColor
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = ghToken,
                    onValueChange = { ghToken = it },
                    label = { Text("Token GitHub (gist)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = gistId,
                    onValueChange = { gistId = it },
                    label = { Text("Gist ID (auto-rilevato)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("Token API IA") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("Modello testo") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = visionModel,
                    onValueChange = { visionModel = it },
                    label = { Text("Modello Vision") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Endpoint IA") },
                    singleLine = true
                )

                OutlinedButton(
                    onClick = onCheckUpdates,
                    enabled = !checkingUpdate,
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, LnColor),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        if (checkingUpdate) "Controllo in corso..." else "Controlla aggiornamenti",
                        color = TxColor
                    )
                }

                if (updateStatusText.isNotEmpty()) {
                    Text(updateStatusText, style = MaterialTheme.typography.bodySmall, color = AcColor)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        AppCfg(
                            key = apiKey.trim(),
                            model = model.trim().ifEmpty { "llama-3.3-70b-versatile" },
                            visionModel = visionModel.trim().ifEmpty { "meta-llama/llama-4-scout-17b-16e-instruct" },
                            url = url.trim().ifEmpty { "https://api.groq.com/openai/v1/chat/completions" },
                            ghToken = ghToken.trim(),
                            gistId = gistId.trim()
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = AcColor, contentColor = AcDarkColor)
            ) {
                Text("Salva")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Annulla", color = MtColor)
            }
        }
    )
}