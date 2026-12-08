# RecallBox

Applicazione multi-piattaforma per estrarre concetti chiave da appunti o foto, generare domande a risposta multipla o aperta tramite intelligenza artificiale e riproporre nei giorni successivi gli argomenti sbagliati. Composta da app Android nativa (**Kotlin + Jetpack Compose**), Web App (**React + Vite + Tailwind CSS**) e app iOS nativa (**SwiftUI**, Non disponibile al momento).

## Funzionalità
- **Estrazione concetti & domande da testo e foto**: incolla appunti oppure scatta/carica la foto di pagine o slide; l'IA estrae i concetti chiave e genera un mix di domande a **risposta multipla** e a **risposta aperta** (con valutazione semantica automatica).
- **Ripasso mirato degli errori**: ogni concetto sbagliato viene tracciato e riproposto dal giorno successivo con intervalli crescenti al migliorare delle risposte corrette.
- **Sync privato tra dispositivi**: inserendo un Personal Access Token (PAT) GitHub con permesso `gist`, mazzi, concetti, domande e storico errori si sincronizzano automaticamente tramite un Gist privato (`recallbox_sync.json`), senza server esterni.
- **Backup portabile**: esporta e importa mazzi, domande e progressi in un file JSON compatibile tra Web e Android. L’importazione unisce i dati e conserva quelli esistenti; token e impostazioni non vengono esportati.
- Gli endpoint IA personalizzati devono usare HTTPS; HTTP è accettato solo per `localhost` durante lo sviluppo.

## Struttura del progetto
- `app/` — App Android nativa in Kotlin e Jetpack Compose.
- `web/` — Web App in React 19, Vite e Tailwind CSS v4.
- `ios/` — App iOS nativa in SwiftUI (progetto generato tramite XcodeGen).
- `.github/workflows/` — Pipeline CI/CD per build APK (`build-apk.yml`), build IPA iOS (`build-ios.yml`) e deploy su GitHub Pages (`deploy-web.yml`).

## Sito web (GitHub Pages)
La Web App viene compilata automaticamente dalla cartella `web/` tramite GitHub Actions:

1. Assicurati che la repository sia **Pubblica** (richiesto da GitHub Pages sui piani gratuiti).
2. Vai su **Settings → Pages** della repository.
3. In **Build and deployment**, imposta **Source** su **GitHub Actions**.
4. Ogni push su `main` avvia **Deploy Web to GitHub Pages**, che compila e pubblica il sito su `https://sosparkles.github.io/recall-box/`.

### Sviluppo locale (Web)
```bash
cd web
npm ci
npm run dev
