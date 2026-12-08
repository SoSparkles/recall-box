const MAX_FILE_SIZE = 10 * 1024 * 1024;

function isRecord(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

function requireId(value, label) {
  if (!Number.isSafeInteger(value) || value <= 0) {
    throw new Error(`${label}: ID non valido.`);
  }
  return value;
}

function requireText(value, label) {
  if (typeof value !== 'string') throw new Error(`${label}: testo non valido.`);
  return value;
}

function requireTimestamp(value, label) {
  if (!Number.isSafeInteger(value) || value < 0) {
    throw new Error(`${label}: data non valida.`);
  }
  return value;
}

function isValidDate(value) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const date = new Date(`${value}T00:00:00.000Z`);
  return Number.isFinite(date.getTime()) && date.toISOString().slice(0, 10) === value;
}

function validateTransferPayload(payload) {
  if (!isRecord(payload) || payload.version !== 2) {
    throw new Error('File di backup RecallBox non riconosciuto.');
  }
  if (
    !Array.isArray(payload.decks) ||
    !Array.isArray(payload.concepts) ||
    !Array.isArray(payload.questions) ||
    !isRecord(payload.progress)
  ) {
    throw new Error('Il file di backup è incompleto o non valido.');
  }

  const decks = payload.decks.map((deck, index) => {
    const label = `Mazzo ${index + 1}`;
    if (!isRecord(deck)) throw new Error(`${label}: elemento non valido.`);
    const id = requireId(deck.id, label);
    const updatedAt = requireTimestamp(deck.updatedAt, label);
    return { ...deck, id, title: requireText(deck.title, label), updatedAt };
  });
  const deckIds = new Set(decks.map(deck => deck.id));
  if (deckIds.size !== decks.length) throw new Error('Il backup contiene ID di mazzo duplicati.');

  const concepts = payload.concepts.map((concept, index) => {
    const label = `Concetto ${index + 1}`;
    if (!isRecord(concept)) throw new Error(`${label}: elemento non valido.`);
    const id = requireId(concept.id, label);
    const deckId = requireId(concept.deckId, label);
    const updatedAt = requireTimestamp(concept.updatedAt, label);
    return {
      ...concept,
      id,
      deckId,
      title: requireText(concept.title, label),
      summary: requireText(concept.summary, label),
      updatedAt
    };
  });
  const conceptIds = new Set(concepts.map(concept => concept.id));
  if (conceptIds.size !== concepts.length) {
    throw new Error('Il backup contiene ID di concetto duplicati.');
  }
  if (concepts.some(concept => !deckIds.has(concept.deckId))) {
    throw new Error('Il backup contiene concetti senza un mazzo valido.');
  }
  const conceptDeckIds = new Map(concepts.map(concept => [concept.id, concept.deckId]));

  const questions = payload.questions.map((question, index) => {
    const label = `Domanda ${index + 1}`;
    if (!isRecord(question)) throw new Error(`${label}: elemento non valido.`);
    const id = requireId(question.id, label);
    const deckId = requireId(question.deckId, label);
    const conceptId = requireId(question.conceptId, label);
    const updatedAt = requireTimestamp(question.updatedAt, label);
    if (!Array.isArray(question.options) || question.options.some(option => typeof option !== 'string')) {
      throw new Error(`${label}: opzioni non valide.`);
    }
    if (question.type !== 'mcq' && question.type !== 'open') {
      throw new Error(`${label}: tipo non riconosciuto.`);
    }
    if (
      !Number.isInteger(question.correctIndex) ||
      (question.type === 'mcq' &&
        (question.options.length < 2 ||
          question.correctIndex < 0 ||
          question.correctIndex >= question.options.length)) ||
      (question.type === 'open' && question.correctIndex !== -1)
    ) {
      throw new Error(`${label}: risposta corretta non valida.`);
    }
    return {
      ...question,
      id,
      deckId,
      conceptId,
      type: question.type,
      prompt: requireText(question.prompt, label),
      options: question.options,
      correctIndex: question.correctIndex,
      expectedAnswer: requireText(question.expectedAnswer, label),
      updatedAt
    };
  });
  const questionIds = new Set(questions.map(question => question.id));
  if (questionIds.size !== questions.length) {
    throw new Error('Il backup contiene ID di domanda duplicati.');
  }
  if (
    questions.some(
      question =>
        !deckIds.has(question.deckId) ||
        conceptDeckIds.get(question.conceptId) !== question.deckId
    )
  ) {
    throw new Error('Il backup contiene domande senza un concetto valido.');
  }

  const progress = {};
  Object.entries(payload.progress).forEach(([key, item]) => {
    const conceptId = Number(key);
    if (!Number.isSafeInteger(conceptId) || conceptId <= 0 || !conceptIds.has(conceptId)) {
      throw new Error('Il backup contiene progressi senza un concetto valido.');
    }
    if (
      !isRecord(item) ||
      item.conceptId !== conceptId ||
      !Number.isInteger(item.wrongCount) ||
      item.wrongCount < 0 ||
      item.wrongCount > 2147483647 ||
      !Number.isInteger(item.streak) ||
      item.streak < 0 ||
      item.streak > 2147483647 ||
      !Number.isInteger(item.intervalDays) ||
      item.intervalDays < 1 ||
      item.intervalDays > 2147483647 ||
      !Number.isSafeInteger(item.lastWrongAt) ||
      item.lastWrongAt < 0 ||
      !Number.isSafeInteger(item.updatedAt) ||
      item.updatedAt < 0 ||
      typeof item.nextReviewDate !== 'string' ||
      !isValidDate(item.nextReviewDate) ||
      typeof item.lastUserMistake !== 'string'
    ) {
      throw new Error('Il backup contiene dati di ripasso non validi.');
    }
    progress[key] = item;
  });

  return { decks, concepts, questions, progress };
}

export function createTransferPayload({ decks, concepts, questions, progress }) {
  return {
    version: 2,
    updatedAt: Date.now(),
    decks,
    concepts,
    questions,
    progress
  };
}

export function mergeTransferPayload(currentState, payload) {
  const imported = validateTransferPayload(payload);
  const deletedIds =
    currentState.deletedIds instanceof Set
      ? currentState.deletedIds
      : new Set(currentState.deletedIds || []);
  const mergeById = (localItems, importedItems) => {
    const records = new Map(
      localItems.filter(item => !deletedIds.has(item.id)).map(item => [item.id, item])
    );
    importedItems.forEach(item => {
      if (deletedIds.has(item.id)) return;
      const current = records.get(item.id);
      if (!current) {
        records.set(item.id, item);
      } else if ((Number(item.updatedAt) || 0) > (Number(current.updatedAt) || 0)) {
        records.set(item.id, item);
      }
    });
    return [...records.values()];
  };

  const decks = mergeById(currentState.decks, imported.decks);
  const validDeckIds = new Set(decks.map(deck => deck.id));
  const concepts = mergeById(currentState.concepts, imported.concepts);
  const validConceptIds = new Set(
    concepts
      .filter(concept => validDeckIds.has(concept.deckId))
      .map(concept => concept.id)
  );
  const validConcepts = concepts.filter(concept => validConceptIds.has(concept.id));
  const conceptDeckById = new Map(validConcepts.map(concept => [concept.id, concept.deckId]));
  const questions = mergeById(currentState.questions, imported.questions);
  const validQuestions = questions.filter(
    question =>
      validDeckIds.has(question.deckId) &&
      validConceptIds.has(question.conceptId) &&
      conceptDeckById.get(question.conceptId) === question.deckId
  );

  const progress = { ...currentState.progress };
  Object.entries(imported.progress).forEach(([key, item]) => {
    if (deletedIds.has(Number(key)) || !validConceptIds.has(Number(key))) return;
    const current = progress[key];
    if (!current || (Number(item.updatedAt) || 0) > (Number(current.updatedAt) || 0)) {
      progress[key] = item;
    }
  });

  return {
    state: {
      ...currentState,
      decks: decks.filter(deck => validDeckIds.has(deck.id)),
      concepts: validConcepts,
      questions: validQuestions,
      progress,
      deletedIds
    },
    added: {
      decks: decks.filter(deck => !currentState.decks.some(item => item.id === deck.id)).length,
      concepts: validConcepts.filter(concept => !currentState.concepts.some(item => item.id === concept.id)).length,
      questions: validQuestions.filter(question => !currentState.questions.some(item => item.id === question.id)).length
    }
  };
}

export async function readTransferFile(file) {
  if (file.size > MAX_FILE_SIZE) {
    throw new Error('Il file di backup supera il limite di 10 MB.');
  }
  let payload;
  try {
    payload = JSON.parse(await file.text());
  } catch {
    throw new Error('Il file selezionato non contiene JSON valido.');
  }
  return payload;
}
