import { DEFAULT_CFG, SYNC_FILENAME } from './api.js';

export function loadLocalState() {
  let cfg = { ...DEFAULT_CFG };
  let decks = [];
  let concepts = [];
  let questions = [];
  let progress = {};
  let deletedIds = new Set();

  try {
    cfg = { ...DEFAULT_CFG, ...JSON.parse(localStorage.getItem('recallbox_cfg') || '{}') };
  } catch {
    cfg = { ...DEFAULT_CFG };
  }

  try {
    const raw = JSON.parse(localStorage.getItem('recallbox_decks') || '[]');
    if (Array.isArray(raw)) decks = raw;
  } catch {
    decks = [];
  }

  try {
    const raw = JSON.parse(localStorage.getItem('recallbox_concepts') || '[]');
    if (Array.isArray(raw)) concepts = raw;
  } catch {
    concepts = [];
  }

  try {
    const raw = JSON.parse(localStorage.getItem('recallbox_questions') || '[]');
    if (Array.isArray(raw)) questions = raw;
  } catch {
    questions = [];
  }

  try {
    const raw = JSON.parse(localStorage.getItem('recallbox_progress') || '{}');
    if (raw && typeof raw === 'object' && !Array.isArray(raw)) progress = raw;
  } catch {
    progress = {};
  }

  try {
    deletedIds = new Set(JSON.parse(localStorage.getItem('recallbox_del') || '[]') || []);
  } catch {
    deletedIds = new Set();
  }

  return { cfg, decks, concepts, questions, progress, deletedIds };
}

export function saveLocalState({ cfg, decks, concepts, questions, progress, deletedIds }) {
  const storedCfg = { ...cfg, key: '', ghToken: '' };
  try {
    localStorage.setItem('recallbox_cfg', JSON.stringify(storedCfg));
    localStorage.setItem('recallbox_decks', JSON.stringify(decks));
    localStorage.setItem('recallbox_concepts', JSON.stringify(concepts));
    localStorage.setItem('recallbox_questions', JSON.stringify(questions));
    localStorage.setItem('recallbox_progress', JSON.stringify(progress));
    localStorage.setItem('recallbox_del', JSON.stringify([...deletedIds].slice(-500)));
  } catch (error) {
    if (error?.name === 'QuotaExceededError' || error?.code === 22 || error?.code === 1014) {
      throw new Error('Spazio locale esaurito: elimina qualche mazzo vecchio prima di continuare.');
    }
    throw error;
  }
}

function buildSyncPayload({ decks, concepts, questions, progress, deletedIds }) {
  return JSON.stringify(
    {
      version: 2,
      updatedAt: Date.now(),
      decks,
      concepts,
      questions,
      progress,
      deletedIds: [...deletedIds].slice(-500)
    },
    null,
    2
  );
}

export async function syncWithGitHub(currentState, onStatus) {
  const token = (currentState.cfg.ghToken || '').trim();
  if (!token) {
    onStatus('', 'Sync non configurato');
    return currentState;
  }

  onStatus('warn', 'Sincronizzazione...');
  const headers = {
    Authorization: `Bearer ${token}`,
    Accept: 'application/vnd.github+json',
    'Content-Type': 'application/json'
  };

  let gistId = (currentState.cfg.gistId || '').trim();

  if (gistId) {
    const res = await fetch(`https://api.github.com/gists/${gistId}`, { headers });
    if (res.ok) {
      await res.json();
    } else if (res.status === 404) {
      gistId = '';
    } else {
      throw new Error(`Errore Gist (${res.status})`);
    }
  }

  if (!gistId) {
    const listRes = await fetch('https://api.github.com/gists?per_page=50', { headers });
    if (!listRes.ok) throw new Error(`Token GitHub non valido (${listRes.status})`);
    const gists = await listRes.json();
    const found = Array.isArray(gists) ? gists.find(g => g.files && g.files[SYNC_FILENAME]) : null;
    if (found) gistId = found.id;
  }

  if (!gistId) {
    const nextState = { ...currentState, cfg: { ...currentState.cfg } };
    const createRes = await fetch('https://api.github.com/gists', {
      method: 'POST',
      headers,
      body: JSON.stringify({
        description: 'RecallBox Sync Data',
        public: false,
        files: { [SYNC_FILENAME]: { content: buildSyncPayload(nextState) } }
      })
    });
    if (!createRes.ok) throw new Error(`Creazione Gist fallita (${createRes.status})`);
    const created = await createRes.json();
    nextState.cfg.gistId = created.id;
    saveLocalState(nextState);
    onStatus('ok', 'Gist creato & sincronizzato');
    return nextState;
  }

  const remoteRes = await fetch(`https://api.github.com/gists/${gistId}`, { headers });
  if (!remoteRes.ok) throw new Error(`Lettura Gist fallita (${remoteRes.status})`);
  const remoteContent = await readGistContent(remoteRes, headers);
  const remote = parseRemoteContent(remoteContent);
  const merged = mergeSyncState(currentState, gistId, remote);

  const patchRes = await fetch(`https://api.github.com/gists/${gistId}`, {
    method: 'PATCH',
    headers,
    body: JSON.stringify({
      files: { [SYNC_FILENAME]: { content: buildSyncPayload(merged) } }
    })
  });
  if (!patchRes.ok) throw new Error(await formatGitHubError('Aggiornamento Gist fallito', patchRes));

  saveLocalState(merged);
  const nowTime = new Date().toLocaleTimeString('it-IT', { hour: '2-digit', minute: '2-digit' });
  onStatus('ok', `Sincronizzato alle ${nowTime}`);
  return merged;
}

async function formatGitHubError(operation, response) {
  const body = await response.text();
  let detail = body.trim();
  try {
    const payload = JSON.parse(body);
    detail = (typeof payload.message === 'string' ? payload.message : '') || detail;
  } catch {
    // Mantieni il testo grezzo se non JSON
  }
  return `${operation} (${response.status})${detail ? `: ${detail.slice(0, 180)}` : ''}`;
}

async function readGistContent(response, headers) {
  const data = await response.json();
  const file = data.files?.[SYNC_FILENAME];
  if (!file) throw new Error('Il Gist non contiene il file di sincronizzazione: nessun dato modificato.');
  if (file.truncated === true) {
    const rawUrl = new URL(file.raw_url);
    if (rawUrl.protocol !== 'https:' || rawUrl.hostname !== 'gist.githubusercontent.com') {
      throw new Error('Origine del Gist raw non attendibile.');
    }
    const rawResponse = await fetch(rawUrl, { headers: { Authorization: headers.Authorization } });
    if (!rawResponse.ok) throw new Error(`Download del Gist completo fallito (${rawResponse.status})`);
    return rawResponse.text();
  }
  if (typeof file.content !== 'string') throw new Error('Contenuto Gist non leggibile.');
  return file.content;
}

function parseRemoteContent(content) {
  let remote;
  try {
    remote = JSON.parse(content);
  } catch {
    throw new Error('Il JSON remoto del Gist non è valido: sync interrotto per proteggere lo storico.');
  }
  if (!remote || typeof remote !== 'object' || Array.isArray(remote)) {
    throw new Error('Formato del Gist non riconosciuto.');
  }
  return remote;
}

function mergeById(localList, remoteList, deletedIds) {
  const byId = new Map();
  (Array.isArray(remoteList) ? remoteList : []).forEach(item => {
    if (item && item.id != null && !deletedIds.has(item.id)) {
      byId.set(item.id, { ...item, updatedAt: Number(item.updatedAt) || 0 });
    }
  });
  (Array.isArray(localList) ? localList : []).forEach(item => {
    if (item && item.id != null && !deletedIds.has(item.id)) {
      const local = { ...item, updatedAt: Number(item.updatedAt) || 0 };
      const existing = byId.get(item.id);
      if (!existing || local.updatedAt >= existing.updatedAt) {
        byId.set(item.id, local);
      }
    }
  });
  return [...byId.values()];
}

function mergeSyncState(currentState, gistId, remote) {
  const cfg = { ...currentState.cfg, gistId };
  const deletedIds = new Set(currentState.deletedIds);
  (remote.deletedIds || []).forEach(id => deletedIds.add(id));

  const decks = mergeById(currentState.decks, remote.decks, deletedIds);
  const validDeckIds = new Set(decks.map(d => d.id));

  const concepts = mergeById(currentState.concepts, remote.concepts, deletedIds).filter(c =>
    validDeckIds.has(c.deckId)
  );
  const validConceptIds = new Set(concepts.map(c => c.id));

  const questions = mergeById(currentState.questions, remote.questions, deletedIds).filter(
    q => validDeckIds.has(q.deckId) && validConceptIds.has(q.conceptId)
  );

  const progress = {};
  const remoteProgress = remote.progress && typeof remote.progress === 'object' ? remote.progress : {};
  const localProgress = currentState.progress || {};
  const allConceptKeys = new Set([...Object.keys(remoteProgress), ...Object.keys(localProgress)]);

  allConceptKeys.forEach(key => {
    const cid = Number(key);
    if (deletedIds.has(cid) || !validConceptIds.has(cid)) return;
    const rem = remoteProgress[key];
    const loc = localProgress[key];
    if (rem && !loc) {
      progress[key] = rem;
    } else if (loc && !rem) {
      progress[key] = loc;
    } else if (loc && rem) {
      progress[key] = (Number(loc.updatedAt) || 0) >= (Number(rem.updatedAt) || 0) ? loc : rem;
    }
  });

  return {
    cfg,
    decks,
    concepts,
    questions,
    progress,
    deletedIds: new Set([...deletedIds].slice(-500))
  };
}