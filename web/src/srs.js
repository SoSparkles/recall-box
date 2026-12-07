export function localDateStr(d = new Date()) {
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, '0');
  const day = String(d.getDate()).padStart(2, '0');
  return `${y}-${m}-${day}`;
}

export function parseLocalDate(str) {
  const [y, m, d] = str.split('-').map(Number);
  return new Date(y, m - 1, d);
}

export function shiftDate(str, days) {
  const d = parseLocalDate(str);
  d.setDate(d.getDate() + days);
  return localDateStr(d);
}

/**
 * Aggiorna lo stato di ripasso di un concetto.
 * Traccia solo gli argomenti sbagliati almeno una volta per riproporli nei giorni successivi.
 */
export function recordConceptResult(progressMap, { conceptId, isCorrect, mistakeNote = '' }, today = localDateStr()) {
  const key = String(conceptId);
  const prev = progressMap[key];
  const now = Date.now();

  if (!isCorrect) {
    const nextRecord = {
      conceptId: Number(conceptId),
      wrongCount: (prev?.wrongCount || 0) + 1,
      streak: 0,
      intervalDays: 1,
      nextReviewDate: shiftDate(today, 1), // Riproponi da domani
      lastWrongAt: now,
      lastUserMistake: String(mistakeNote || prev?.lastUserMistake || '').slice(0, 240),
      updatedAt: now
    };
    return { ...progressMap, [key]: nextRecord };
  }

  // Se non era mai stato sbagliato, non serve tracciarlo nella coda errori
  if (!prev || prev.wrongCount <= 0) {
    return progressMap;
  }

  const nextStreak = (prev.streak || 0) + 1;
  const nextInterval =
    nextStreak === 1 ? 2 : nextStreak === 2 ? 4 : Math.min(60, Math.round((prev.intervalDays || 2) * 2));

  const nextRecord = {
    ...prev,
    streak: nextStreak,
    intervalDays: nextInterval,
    nextReviewDate: shiftDate(today, nextInterval),
    updatedAt: now
  };
  return { ...progressMap, [key]: nextRecord };
}

/**
 * Restituisce i concetti sbagliati in passato la cui data di ripasso è oggi o scaduta.
 */
export function getDueConcepts(progressMap, concepts, today = localDateStr()) {
  return concepts
    .filter(concept => {
      const p = progressMap[String(concept.id)];
      return p && p.wrongCount > 0 && p.nextReviewDate && p.nextReviewDate <= today;
    })
    .sort((a, b) => {
      const pa = progressMap[String(a.id)];
      const pb = progressMap[String(b.id)];
      if (pa.nextReviewDate !== pb.nextReviewDate) {
        return pa.nextReviewDate.localeCompare(pb.nextReviewDate);
      }
      return (pb.wrongCount || 0) - (pa.wrongCount || 0);
    });
}

/**
 * Sceglie una domanda associata al concetto (evitando se possibile l'ultima appena vista).
 */
export function pickQuestionForConcept(questions, conceptId, excludeQuestionId = null) {
  const matching = questions.filter(q => q.conceptId === conceptId);
  if (matching.length === 0) return null;
  if (matching.length === 1) return matching[0];
  const alternatives = matching.filter(q => q.id !== excludeQuestionId);
  const pool = alternatives.length > 0 ? alternatives : matching;
  return pool[Math.floor(Math.random() * pool.length)];
}