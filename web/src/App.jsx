import { useState, useEffect, useMemo, useRef, useCallback } from 'react';
import { generateDeckFromText, generateDeckFromImage } from './api.js';
import { loadLocalState, saveLocalState, syncWithGitHub } from './sync.js';
import {
  localDateStr,
  recordConceptResult,
  getDueConcepts,
  pickQuestionForConcept
} from './srs.js';
import { loadSecrets, saveSecrets } from './secret-store.js';
import {
  createTransferPayload,
  mergeTransferPayload,
  readTransferFile
} from './state-transfer.js';
import { SettingsModal } from './components/SettingsModal.jsx';
import { QuizRunner } from './components/QuizRunner.jsx';

export default function App() {
  const [store, setStore] = useState(() => loadLocalState());
  const storeRef = useRef(store);
  storeRef.current = store;

  const [deckTitle, setDeckTitle] = useState('');
  const [studyText, setStudyText] = useState('');
  const [busy, setBusy] = useState(false);
  const [statusMsg, setStatusMsg] = useState('');
  const [statusIsInfo, setStatusIsInfo] = useState(false);

  const [isSyncing, setIsSyncing] = useState(false);
  const syncLockRef = useRef(false);
  const pendingSyncRef = useRef(false);
  const pendingManualSyncRef = useRef(false);
  const pendingSyncStoreRef = useRef(null);
  const syncRunnerRef = useRef(null);
  const syncTimerRef = useRef(null);
  const [syncState, setSyncState] = useState('');
  const [syncText, setSyncText] = useState('Sync non configurato');

  const [settingsOpen, setSettingsOpen] = useState(false);
  const [transferBusy, setTransferBusy] = useState(false);
  const [selectedDeckId, setSelectedDeckId] = useState(null);
  const [activeQuiz, setActiveQuiz] = useState(null); // { title, questions }
  const photoInputRef = useRef(null);
  const transferInputRef = useRef(null);

  const setMsg = useCallback((text, isInfo = false) => {
    setStatusMsg(text);
    setStatusIsInfo(isInfo);
  }, []);

  const persistLocalState = useCallback(
    nextStore => {
      try {
        saveLocalState(nextStore);
        return true;
      } catch (err) {
        setMsg(err.message || 'Impossibile salvare i dati localmente.');
        return false;
      }
    },
    [setMsg]
  );

  const handleSyncStatus = useCallback((state, text) => {
    setSyncState(state);
    setSyncText(text);
  }, []);

  const runSyncNow = useCallback(
    async (manual, explicitStore = null) => {
      if (syncLockRef.current) {
        pendingSyncRef.current = true;
        pendingManualSyncRef.current = pendingManualSyncRef.current || manual;
        pendingSyncStoreRef.current = explicitStore || storeRef.current;
        return;
      }
      syncLockRef.current = true;
      setIsSyncing(true);
      try {
        const snapshot = explicitStore || storeRef.current;
        const updated = await syncWithGitHub(snapshot, handleSyncStatus);
        setStore(updated);
        if (manual) setMsg('Sincronizzazione completata!', true);
      } catch (err) {
        handleSyncStatus('warn', err.message || 'Errore sync');
        if (manual) setMsg(`Sync: ${err.message}`, false);
      } finally {
        syncLockRef.current = false;
        setIsSyncing(false);
        if (pendingSyncRef.current) {
          const nextManual = pendingManualSyncRef.current;
          const nextStore = pendingSyncStoreRef.current;
          pendingSyncRef.current = false;
          pendingManualSyncRef.current = false;
          pendingSyncStoreRef.current = null;
          setTimeout(() => syncRunnerRef.current?.(nextManual, nextStore), 0);
        }
      }
    },
    [handleSyncStatus, setMsg]
  );
  syncRunnerRef.current = runSyncNow;

  const triggerSync = useCallback(
    (manual = false, explicitStore = null) => {
      if (!manual) {
        if (syncTimerRef.current) clearTimeout(syncTimerRef.current);
        syncTimerRef.current = setTimeout(() => {
          syncTimerRef.current = null;
          runSyncNow(false, explicitStore);
        }, 4000);
        return;
      }
      if (syncTimerRef.current) {
        clearTimeout(syncTimerRef.current);
        syncTimerRef.current = null;
      }
      runSyncNow(true, explicitStore);
    },
    [runSyncNow]
  );

  useEffect(() => {
    let cancelled = false;
    loadSecrets()
      .then(async secrets => {
        if (cancelled) return;
        const legacyKey = storeRef.current.cfg.key || '';
        const legacyToken = storeRef.current.cfg.ghToken || '';
        const key = secrets.key || legacyKey;
        const ghToken = secrets.ghToken || legacyToken;
        if (legacyKey || legacyToken) {
          await saveSecrets({ key, ghToken });
        }
        const nextCfg = { ...storeRef.current.cfg, key, ghToken };
        const nextStore = { ...storeRef.current, cfg: nextCfg };
        if (!persistLocalState(nextStore) && (legacyKey || legacyToken)) return;
        setStore(nextStore);
        if (ghToken) triggerSync(false, nextStore);
      })
      .catch(err => {
        if (cancelled) return;
        handleSyncStatus('warn', 'Credenziali sicure non disponibili');
        setMsg(`Impossibile caricare le credenziali: ${err.message}`);
      });
    return () => {
      cancelled = true;
    };
  }, [handleSyncStatus, persistLocalState, setMsg, triggerSync]);

  const today = localDateStr();

  const dueConcepts = useMemo(
    () => getDueConcepts(store.progress, store.concepts, today),
    [store.progress, store.concepts, today]
  );

  const conceptsById = useMemo(() => {
    const map = new Map();
    store.concepts.forEach(c => map.set(c.id, c));
    return map;
  }, [store.concepts]);

  async function handleGenerateFromText(e) {
    e.preventDefault();
    const raw = studyText.trim();
    if (!raw || busy) return;
    setBusy(true);
    setMsg('Estrazione concetti chiave e generazione domande con IA…', true);
    try {
      const { deck, concepts, questions } = await generateDeckFromText(store.cfg, raw, deckTitle);
      const nextStore = {
        ...storeRef.current,
        decks: [deck, ...storeRef.current.decks],
        concepts: [...storeRef.current.concepts, ...concepts],
        questions: [...storeRef.current.questions, ...questions]
      };
      if (!persistLocalState(nextStore)) return;
      setStore(nextStore);
      setDeckTitle('');
      setStudyText('');
      setSelectedDeckId(deck.id);
      setMsg(`Creati ${concepts.length} concetti e ${questions.length} domande!`, true);
      triggerSync(false, nextStore);
    } catch (err) {
      setMsg(err.message || 'Errore generazione IA.');
    } finally {
      setBusy(false);
    }
  }

  function openPhotoPicker() {
    if (!photoInputRef.current) return;
    photoInputRef.current.value = '';
    photoInputRef.current.click();
  }

  async function handlePhotoSelected(e) {
    const file = e.target.files?.[0];
    if (!file || busy) return;
    setBusy(true);
    setMsg('Analisi foto e creazione domande con IA…', true);
    try {
      const { deck, concepts, questions } = await generateDeckFromImage(
        store.cfg,
        file,
        studyText,
        deckTitle
      );
      const nextStore = {
        ...storeRef.current,
        decks: [deck, ...storeRef.current.decks],
        concepts: [...storeRef.current.concepts, ...concepts],
        questions: [...storeRef.current.questions, ...questions]
      };
      if (!persistLocalState(nextStore)) return;
      setStore(nextStore);
      setDeckTitle('');
      setStudyText('');
      setSelectedDeckId(deck.id);
      setMsg(`Estratti ${concepts.length} concetti dalla foto!`, true);
      triggerSync(false, nextStore);
    } catch (err) {
      setMsg(err.message || 'Errore analisi foto.');
    } finally {
      setBusy(false);
    }
  }

  function startDueReview() {
    const quizQuestions = dueConcepts
      .map(c => pickQuestionForConcept(store.questions, c.id))
      .filter(Boolean);
    setActiveQuiz({
      title: 'Ripasso argomenti sbagliati',
      questions: quizQuestions
    });
  }

  function startDeckQuiz(deck) {
    const deckQuestions = store.questions.filter(q => q.deckId === deck.id);
    setActiveQuiz({
      title: deck.title,
      questions: deckQuestions
    });
  }

  function handleAnswerRecorded({ conceptId, isCorrect, mistakeNote }) {
    const nextProgress = recordConceptResult(
      storeRef.current.progress,
      { conceptId, isCorrect, mistakeNote },
      localDateStr()
    );
    const nextStore = {
      ...storeRef.current,
      progress: nextProgress
    };
    if (!persistLocalState(nextStore)) return;
    setStore(nextStore);
    triggerSync(false, nextStore);
  }

  function handleDeleteDeck(deckId) {
    const removedConcepts = storeRef.current.concepts.filter(c => c.deckId === deckId);
    const removedQuestions = storeRef.current.questions.filter(q => q.deckId === deckId);
    const nextDeleted = new Set(storeRef.current.deletedIds);
    nextDeleted.add(deckId);
    removedConcepts.forEach(c => nextDeleted.add(c.id));
    removedQuestions.forEach(q => nextDeleted.add(q.id));

    const nextProgress = { ...storeRef.current.progress };
    removedConcepts.forEach(c => delete nextProgress[String(c.id)]);

    const nextStore = {
      ...storeRef.current,
      decks: storeRef.current.decks.filter(d => d.id !== deckId),
      concepts: storeRef.current.concepts.filter(c => c.deckId !== deckId),
      questions: storeRef.current.questions.filter(q => q.deckId !== deckId),
      progress: nextProgress,
      deletedIds: nextDeleted
    };
    if (!persistLocalState(nextStore)) return;
    setStore(nextStore);
    if (selectedDeckId === deckId) setSelectedDeckId(null);
    triggerSync(false, nextStore);
  }

  async function handleSaveSettings(newCfg) {
    try {
      await saveSecrets({ key: newCfg.key || '', ghToken: newCfg.ghToken || '' });
    } catch (err) {
      setMsg(`Impossibile salvare le credenziali: ${err.message}`);
      return;
    }
    const nextStore = { ...storeRef.current, cfg: newCfg };
    if (!persistLocalState(nextStore)) return;
    setStore(nextStore);
    setSettingsOpen(false);
    triggerSync(true, nextStore);
  }

  function handleExportData() {
    try {
      const payload = createTransferPayload(storeRef.current);
      const blob = new Blob([JSON.stringify(payload, null, 2)], {
        type: 'application/json'
      });
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url;
      link.download = `recallbox-backup-${localDateStr()}.json`;
      link.click();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
      setMsg('Backup esportato. I token e le impostazioni non sono inclusi.', true);
    } catch (err) {
      setMsg(err.message || 'Impossibile esportare il backup.');
    }
  }

  async function handleImportData(e) {
    const file = e.target.files?.[0];
    if (!file || transferBusy) return;
    setTransferBusy(true);
    try {
      const payload = await readTransferFile(file);
      const { state: nextStore, added } = mergeTransferPayload(storeRef.current, payload);
      if (!persistLocalState(nextStore)) return;
      setStore(nextStore);
      triggerSync(false, nextStore);
      setMsg(
        `Backup unito: ${added.decks} nuovi mazzi, ${added.concepts} concetti e ${added.questions} domande.`,
        true
      );
    } catch (err) {
      setMsg(err.message || 'Impossibile importare il backup.');
    } finally {
      setTransferBusy(false);
      e.target.value = '';
    }
  }

  const activeDeck = store.decks.find(d => d.id === selectedDeckId) || null;
  const activeDeckConcepts = activeDeck
    ? store.concepts.filter(c => c.deckId === activeDeck.id)
    : [];

  return (
    <div className="max-w-5xl mx-auto px-4 pt-5 pb-16">
      <header className="flex items-center justify-between pb-4 mb-6 border-b border-ln gap-3 flex-wrap">
        <div className="flex items-center gap-3">
          <svg width="36" height="36" viewBox="0 0 108 108" aria-hidden="true">
            <rect width="108" height="108" rx="24" fill="#1D2326" stroke="#2B3338" strokeWidth="2" />
            <rect x="26" y="28" width="56" height="52" rx="12" fill="none" stroke="#7FB7A4" strokeWidth="5" />
            <line x1="38" y1="45" x2="70" y2="45" stroke="#7FB7A4" strokeWidth="5" strokeLinecap="round" />
            <line x1="38" y1="58" x2="58" y2="58" stroke="#7FB7A4" strokeWidth="5" strokeLinecap="round" />
            <circle cx="68" cy="62" r="4" fill="#D9A35F" />
          </svg>
          <div>
            <h1 className="text-xl font-bold tracking-tight">RecallBox</h1>
            <div className="inline-flex items-center gap-1.5 text-xs text-mt bg-sf border border-ln px-2.5 py-0.5 rounded-full">
              <span
                className={`w-2 h-2 rounded-full ${
                  syncState === 'ok' ? 'bg-ac' : syncState === 'warn' ? 'bg-wa' : 'bg-mt'
                }`}
              />
              <span>{syncText}</span>
            </div>
          </div>
        </div>

        <div className="flex items-center gap-2">
          <input
            ref={transferInputRef}
            type="file"
            accept=".json,application/json"
            className="hidden"
            onChange={handleImportData}
          />
          <button
            type="button"
            onClick={handleExportData}
            disabled={transferBusy}
            className="bg-sf text-tx border border-ln hover:border-ac disabled:opacity-50 rounded-xl px-3.5 py-2 text-sm font-medium transition"
          >
            Esporta
          </button>
          <button
            type="button"
            onClick={() => transferInputRef.current?.click()}
            disabled={transferBusy}
            className="bg-sf text-tx border border-ln hover:border-ac disabled:opacity-50 rounded-xl px-3.5 py-2 text-sm font-medium transition"
          >
            {transferBusy ? 'Importazione…' : 'Importa'}
          </button>
          <button
            type="button"
            onClick={() => triggerSync(true)}
            disabled={isSyncing}
            className="bg-sf text-tx border border-ln hover:border-ac disabled:opacity-50 rounded-xl px-3.5 py-2 text-sm font-medium transition"
          >
            ↻ Sync
          </button>
          <button
            type="button"
            onClick={() => setSettingsOpen(true)}
            className="bg-sf text-tx border border-ln hover:border-ac rounded-xl px-3.5 py-2 text-sm font-medium transition"
          >
            Impostazioni
          </button>
        </div>
      </header>

      {activeQuiz ? (
        <QuizRunner
          sessionTitle={activeQuiz.title}
          items={activeQuiz.questions}
          conceptsById={conceptsById}
          cfg={store.cfg}
          onAnswerRecorded={handleAnswerRecorded}
          onExit={() => setActiveQuiz(null)}
        />
      ) : (
        <div className="grid grid-cols-1 md:grid-cols-[360px_1fr] gap-5 items-start">
          <div className="space-y-4">
            <div className="bg-sf border border-ln rounded-2xl p-5 space-y-3">
              <div className="flex items-center justify-between">
                <h2 className="text-sm font-bold uppercase tracking-wider text-wa">
                  Ripasso errori di oggi
                </h2>
                <span className="text-xs font-bold bg-bg border border-ln px-2.5 py-1 rounded-full">
                  {dueConcepts.length}
                </span>
              </div>

              {dueConcepts.length === 0 ? (
                <p className="text-xs text-mt leading-relaxed">
                  Nessun argomento sbagliato da ripassare oggi. Continua così!
                </p>
              ) : (
                <>
                  <ul className="space-y-1.5 text-xs">
                    {dueConcepts.slice(0, 4).map(c => {
                      const p = store.progress[String(c.id)];
                      return (
                        <li
                          key={c.id}
                          className="bg-bg border border-ln rounded-xl px-3 py-2 flex items-center justify-between gap-2"
                        >
                          <span className="truncate font-medium">{c.title}</span>
                          <span className="text-wa shrink-0">{p?.wrongCount || 1} err.</span>
                        </li>
                      );
                    })}
                  </ul>
                  <button
                    type="button"
                    onClick={startDueReview}
                    className="w-full bg-wa text-acdark font-semibold rounded-xl py-2.5 text-sm hover:brightness-105 transition"
                  >
                    Ripassa ora ({dueConcepts.length})
                  </button>
                </>
              )}
            </div>

            <div className="bg-sf border border-ln rounded-2xl p-5 space-y-3">
              <h2 className="text-sm font-bold uppercase tracking-wider text-ac">
                Estrai concetti & domande
              </h2>
              <form onSubmit={handleGenerateFromText} className="space-y-2.5">
                <input
                  type="text"
                  value={deckTitle}
                  onChange={e => setDeckTitle(e.target.value)}
                  placeholder="Titolo argomento (opzionale)"
                  className="w-full bg-bg text-tx border border-ln focus:border-ac rounded-xl px-3 py-2 text-sm outline-none"
                />
                <textarea
                  rows={5}
                  value={studyText}
                  onChange={e => setStudyText(e.target.value)}
                  placeholder="Incolla appunti, definizioni o testo da cui estrarre i concetti chiave..."
                  className="w-full bg-bg text-tx border border-ln focus:border-ac rounded-xl p-3 text-sm outline-none"
                />
                <input
                  ref={photoInputRef}
                  type="file"
                  accept="image/*"
                  className="hidden"
                  onChange={handlePhotoSelected}
                />
                <div className="flex gap-2">
                  <button
                    type="button"
                    onClick={openPhotoPicker}
                    disabled={busy}
                    title="Estrai da foto di appunti o slide"
                    className="bg-bg text-tx border border-ln hover:border-ac disabled:opacity-50 rounded-xl px-3.5 py-2 text-sm transition"
                  >
                    📷 Foto
                  </button>
                  <button
                    type="submit"
                    disabled={busy || !studyText.trim()}
                    className="flex-1 bg-ac text-acdark font-semibold hover:brightness-105 disabled:opacity-50 rounded-xl py-2 text-sm transition"
                  >
                    {busy ? 'Elaborazione…' : 'Genera domande'}
                  </button>
                </div>
              </form>

              {statusMsg && (
                <div className={`text-xs ${statusIsInfo ? 'text-ac' : 'text-wa'}`}>{statusMsg}</div>
              )}
            </div>
          </div>

          <div className="bg-sf border border-ln rounded-2xl p-5 space-y-4">
            <div className="flex items-center justify-between">
              <h2 className="text-base font-bold">I tuoi argomenti ({store.decks.length})</h2>
              {activeDeck && (
                <button
                  type="button"
                  onClick={() => setSelectedDeckId(null)}
                  className="text-xs text-ac hover:underline"
                >
                  ← Tutti gli argomenti
                </button>
              )}
            </div>

            {store.decks.length === 0 ? (
              <div className="text-center text-mt py-12 text-sm leading-relaxed">
                Nessun argomento salvato.
                <br />
                Incolla degli appunti o carica una foto a sinistra per estrarre i concetti chiave.
              </div>
            ) : activeDeck ? (
              <div className="space-y-4">
                <div className="flex items-center justify-between gap-3 bg-bg border border-ln rounded-2xl p-4">
                  <div>
                    <h3 className="font-bold text-base">{activeDeck.title}</h3>
                    <p className="text-xs text-mt">
                      {activeDeckConcepts.length} concetti ·{' '}
                      {store.questions.filter(q => q.deckId === activeDeck.id).length} domande
                    </p>
                  </div>
                  <button
                    type="button"
                    onClick={() => startDeckQuiz(activeDeck)}
                    className="bg-ac text-acdark font-semibold rounded-xl px-4 py-2 text-sm hover:brightness-105 transition"
                  >
                    Avvia quiz
                  </button>
                </div>

                <div className="space-y-2.5">
                  {activeDeckConcepts.map(concept => {
                    const p = store.progress[String(concept.id)];
                    return (
                      <div key={concept.id} className="bg-bg border border-ln rounded-2xl p-3.5 space-y-1">
                        <div className="flex items-center justify-between gap-2">
                          <span className="font-semibold text-sm">{concept.title}</span>
                          {p && p.wrongCount > 0 && (
                            <span className="text-[11px] bg-wa/15 text-wa border border-wa/40 px-2 py-0.5 rounded-full">
                              Ripasso: {p.nextReviewDate}
                            </span>
                          )}
                        </div>
                        <p className="text-xs text-mt leading-relaxed">{concept.summary}</p>
                      </div>
                    );
                  })}
                </div>
              </div>
            ) : (
              <div className="space-y-2.5">
                {store.decks.map(deck => {
                  const cCount = store.concepts.filter(c => c.deckId === deck.id).length;
                  const qCount = store.questions.filter(q => q.deckId === deck.id).length;
                  return (
                    <div
                      key={deck.id}
                      onClick={() => setSelectedDeckId(deck.id)}
                      className="bg-bg border border-ln hover:border-ac/60 rounded-2xl p-4 flex items-center justify-between gap-3 cursor-pointer transition"
                    >
                      <div className="min-w-0">
                        <div className="font-semibold text-sm truncate">{deck.title}</div>
                        <div className="text-xs text-mt mt-0.5">
                          {cCount} concetti chiave · {qCount} domande
                        </div>
                      </div>
                      <div className="flex items-center gap-2 shrink-0">
                        <button
                          type="button"
                          onClick={e => {
                            e.stopPropagation();
                            startDeckQuiz(deck);
                          }}
                          className="bg-ac text-acdark font-semibold rounded-xl px-3 py-1.5 text-xs hover:brightness-105 transition"
                        >
                          Quiz
                        </button>
                        <button
                          type="button"
                          onClick={e => {
                            e.stopPropagation();
                            handleDeleteDeck(deck.id);
                          }}
                          className="text-mt hover:text-tx px-2 py-1 text-xs transition"
                        >
                          Elimina
                        </button>
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </div>
      )}

      <SettingsModal
        open={settingsOpen}
        cfg={store.cfg}
        onClose={() => setSettingsOpen(false)}
        onSave={handleSaveSettings}
      />
      <footer className="flex items-center justify-center gap-2 mt-10 pt-5 border-t border-ln text-xs text-mt">
        <span>© {new Date().getFullYear()} SoSparkles</span>
        <a
          href="https://github.com/SoSparkles/recall-box"
          target="_blank"
          rel="noreferrer"
          aria-label="Repository RecallBox su GitHub"
          className="hover:text-tx transition"
        >
          <svg viewBox="0 0 16 16" width="18" height="18" fill="currentColor" aria-hidden="true">
            <path d="M8 0C3.58 0 0 3.58 0 8c0 3.54 2.29 6.53 5.47 7.59.4.07.55-.17.55-.38v-1.33c-2.22.48-2.69-.94-2.69-.94-.36-.92-.89-1.17-.89-1.17-.73-.5.06-.49.06-.49.8.06 1.22.82 1.22.82.72 1.23 1.88.87 2.34.66.07-.52.28-.87.51-1.07-1.77-.2-3.64-.89-3.64-3.95 0-.87.31-1.59.82-2.15-.08-.2-.36-1.02.08-2.12 0 0 .67-.21 2.2.82A7.65 7.65 0 0 1 8 4.01c.68 0 1.36.09 2 .27 1.53-1.04 2.2-.82 2.2-.82.44 1.1.16 1.92.08 2.12.51.56.82 1.27.82 2.15 0 3.07-1.87 3.75-3.65 3.95.29.25.54.73.54 1.48v2.05c0 .21.15.46.55.38A8.01 8.01 0 0 0 16 8c0-4.42-3.58-8-8-8Z" />
          </svg>
        </a>
      </footer>
    </div>
  );
}