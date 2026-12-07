export const SYNC_FILENAME = 'recallbox_sync.json';

export const DEFAULT_CFG = {
  key: '',
  model: 'llama-3.3-70b-versatile',
  visionModel: 'meta-llama/llama-4-scout-17b-16e-instruct',
  url: 'https://api.groq.com/openai/v1/chat/completions',
  ghToken: '',
  gistId: ''
};

const PROMPT_EXTRACT = `Sei un tutor universitario esperto. Analizza il materiale fornito (appunti, testo o foto), estrai i concetti chiave fondamentali e genera domande di verifica per ciascun concetto (alternando domande a risposta multipla "mcq" e domande a risposta aperta "open").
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
}`;

const PROMPT_GRADE = `Sei un esaminatore universitario. Valuta la risposta dello studente confrontandola con la risposta attesa per la domanda indicata.
Rispondi SOLO con JSON valido nel formato:
{"score": 0.0, "passed": false, "feedback": "Spiegazione breve e chiara di cosa è corretto e cosa eventualmente manca"}
Regole: score è un numero tra 0.0 e 1.0; passed è true se score >= 0.6.`;

export function nextId(offset = 0) {
  const bytes = crypto.getRandomValues(new Uint8Array(7));
  bytes[0] &= 0x1f;
  let value = 0n;
  for (const byte of bytes) value = (value << 8n) | BigInt(byte);
  return Number(value || BigInt(offset + 1));
}

export function compressImageToDataUrl(file, maxDim = 1024, quality = 0.82) {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onerror = () => reject(new Error('Impossibile leggere l’immagine.'));
    reader.onload = () => {
      const img = new Image();
      img.onerror = () => reject(new Error('Formato immagine non valido.'));
      img.onload = () => {
        let { width, height } = img;
        if (width > maxDim || height > maxDim) {
          if (width > height) {
            height = Math.round((height * maxDim) / width);
            width = maxDim;
          } else {
            width = Math.round((width * maxDim) / height);
            height = maxDim;
          }
        }
        const canvas = document.createElement('canvas');
        canvas.width = width;
        canvas.height = height;
        const ctx = canvas.getContext('2d');
        ctx.drawImage(img, 0, 0, width, height);
        resolve(canvas.toDataURL('image/jpeg', quality));
      };
      img.src = reader.result;
    };
    reader.readAsDataURL(file);
  });
}

async function callOpenAiCompatible(cfg, model, messages) {
  if (!cfg.key.trim()) throw new Error('Inserisci il Token API IA nelle Impostazioni.');
  let endpoint = cfg.url.trim().replace(/\/+$/, '');
  if (!endpoint.endsWith('/chat/completions')) endpoint += '/chat/completions';

  let endpointUrl;
  try {
    endpointUrl = new URL(endpoint);
  } catch {
    throw new Error('Endpoint IA non valido.');
  }
  const localHosts = new Set(['localhost', '127.0.0.1', '[::1]']);
  if (
    endpointUrl.username ||
    endpointUrl.password ||
    (endpointUrl.protocol !== 'https:' &&
      !(endpointUrl.protocol === 'http:' && localHosts.has(endpointUrl.hostname)))
  ) {
    throw new Error('L’endpoint IA deve usare HTTPS (HTTP è consentito solo su localhost).');
  }

  const makeReq = async (useJsonFormat) => {
    const body = {
      model: model.trim(),
      temperature: 0.2,
      messages
    };
    if (useJsonFormat) body.response_format = { type: 'json_object' };
    return fetch(endpoint, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${cfg.key.trim()}`
      },
      body: JSON.stringify(body)
    });
  };

  let res = await makeReq(true);
  if (res.status === 400) {
    const errTxt = await res.text();
    if (errTxt.toLowerCase().includes('response_format')) {
      res = await makeReq(false);
    } else {
      throw new Error(`Errore API (400): ${errTxt.slice(0, 140)}`);
    }
  }
  if (!res.ok) {
    const errTxt = await res.text();
    throw new Error(`Errore API (${res.status}): ${errTxt.slice(0, 140)}`);
  }

  const data = await res.json();
  const raw = data.choices?.[0]?.message?.content || '';
  return parseFirstJsonObject(raw);
}

function parseFirstJsonObject(raw) {
  const start = raw.indexOf('{');
  if (start < 0) throw new Error('Risposta IA non valida. Riprova.');
  let depth = 0;
  let inString = false;
  let escaped = false;
  for (let i = start; i < raw.length; i += 1) {
    const char = raw[i];
    if (inString) {
      if (escaped) escaped = false;
      else if (char === '\\') escaped = true;
      else if (char === '"') inString = false;
      continue;
    }
    if (char === '"') inString = true;
    else if (char === '{') depth += 1;
    else if (char === '}' && --depth === 0) return JSON.parse(raw.slice(start, i + 1));
  }
  throw new Error('Risposta IA non valida. Riprova.');
}

function normalizeExtractedPayload(parsed, customTitle = '') {
  const rawConcepts = Array.isArray(parsed.concepts) ? parsed.concepts : [];
  const rawQuestions = Array.isArray(parsed.questions) ? parsed.questions : [];
  if (rawConcepts.length === 0 || rawQuestions.length === 0) {
    throw new Error('L’IA non ha estratto concetti o domande sufficienti. Riprova con più testo.');
  }

  const now = Date.now();
  const deckId = nextId(1);
  const title =
    String(customTitle || parsed.deckTitle || 'Nuovo argomento').trim().slice(0, 90) || 'Nuovo argomento';

  const tempToRealId = new Map();
  const concepts = rawConcepts.map((c, idx) => {
    const realId = nextId(idx + 10);
    if (c.tempId) tempToRealId.set(String(c.tempId), realId);
    return {
      id: realId,
      deckId,
      title: String(c.title || `Concetto ${idx + 1}`).trim().slice(0, 100),
      summary: String(c.summary || '').trim().slice(0, 500),
      updatedAt: now
    };
  });

  const fallbackConceptId = concepts[0].id;
  const questions = rawQuestions
    .map((q, idx) => {
      const mappedConceptId = tempToRealId.get(String(q.conceptTempId)) || fallbackConceptId;
      const isMcq = q.type === 'mcq' && Array.isArray(q.options) && q.options.length >= 2;
      const options = isMcq
        ? q.options.slice(0, 4).map(opt => String(opt).trim().slice(0, 200))
        : [];
      const rawIdx = Number(q.correctIndex);
      const correctIndex = isMcq
        ? Number.isInteger(rawIdx) && rawIdx >= 0 && rawIdx < options.length
          ? rawIdx
          : 0
        : -1;

      const prompt = String(q.prompt || '').trim().slice(0, 400);
      if (!prompt) return null;

      return {
        id: nextId(idx + 100),
        deckId,
        conceptId: mappedConceptId,
        type: isMcq ? 'mcq' : 'open',
        prompt,
        options,
        correctIndex,
        expectedAnswer: String(q.expectedAnswer || (isMcq ? options[correctIndex] : '')).trim().slice(0, 500),
        updatedAt: now
      };
    })
    .filter(Boolean);

  if (questions.length === 0) {
    throw new Error('Nessuna domanda valida generata. Riprova.');
  }

  return {
    deck: { id: deckId, title, updatedAt: now },
    concepts,
    questions
  };
}

export async function generateDeckFromText(cfg, text, customTitle = '') {
  const messages = [
    { role: 'system', content: PROMPT_EXTRACT },
    { role: 'user', content: text.trim() }
  ];
  const parsed = await callOpenAiCompatible(cfg, cfg.model || DEFAULT_CFG.model, messages);
  return normalizeExtractedPayload(parsed, customTitle);
}

export async function generateDeckFromImage(cfg, file, note = '', customTitle = '') {
  const dataUrl = await compressImageToDataUrl(file);
  const userText = note.trim()
    ? `Estrai i concetti chiave e genera le domande da questa foto. Note utente: ${note.trim()}`
    : 'Estrai i concetti chiave e genera le domande da questi appunti o slide.';
  const visionModel = (cfg.visionModel || '').trim() || cfg.model || DEFAULT_CFG.visionModel;

  const messages = [
    { role: 'system', content: PROMPT_EXTRACT },
    {
      role: 'user',
      content: [
        { type: 'text', text: userText },
        { type: 'image_url', image_url: { url: dataUrl } }
      ]
    }
  ];
  const parsed = await callOpenAiCompatible(cfg, visionModel, messages);
  return normalizeExtractedPayload(parsed, customTitle);
}

export async function evaluateOpenAnswer(cfg, { questionPrompt, expectedAnswer, userAnswer }) {
  const userContent = `Domanda: ${questionPrompt}\nRisposta attesa: ${expectedAnswer}\nRisposta studente: ${userAnswer}`;
  const messages = [
    { role: 'system', content: PROMPT_GRADE },
    { role: 'user', content: userContent }
  ];
  const parsed = await callOpenAiCompatible(cfg, cfg.model || DEFAULT_CFG.model, messages);
  const rawScore = Number(parsed.score);
  const score = Number.isFinite(rawScore) ? Math.min(1, Math.max(0, rawScore)) : 0;
  const passed = typeof parsed.passed === 'boolean' ? parsed.passed : score >= 0.6;
  const feedback = String(parsed.feedback || '').trim().slice(0, 400) || (passed ? 'Risposta corretta.' : 'Risposta incompleta.');
  return { score, passed, feedback };
}