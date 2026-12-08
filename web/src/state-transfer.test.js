import test from 'node:test';
import assert from 'node:assert/strict';
import {
  createTransferPayload,
  mergeTransferPayload,
  readTransferFile
} from './state-transfer.js';

function makePayload(id = 1) {
  return {
    version: 2,
    updatedAt: 10,
    decks: [{ id, title: 'Biologia', updatedAt: 10 }],
    concepts: [{ id: id + 1, deckId: id, title: 'Cellula', summary: 'Unità base', updatedAt: 10 }],
    questions: [{
      id: id + 2,
      deckId: id,
      conceptId: id + 1,
      type: 'mcq',
      prompt: 'Qual è l’unità base?',
      options: ['Cellula', 'Tessuto'],
      correctIndex: 0,
      expectedAnswer: 'La cellula',
      updatedAt: 10
    }],
    progress: {
      [id + 1]: {
        conceptId: id + 1,
        wrongCount: 1,
        streak: 0,
        intervalDays: 1,
        nextReviewDate: '2026-12-08',
        lastWrongAt: 10,
        lastUserMistake: '',
        updatedAt: 10
      }
    }
  };
}

test('exports only portable learning data, without settings or tombstones', () => {
  const payload = createTransferPayload({
    ...makePayload(),
    cfg: { key: 'secret', ghToken: 'token' },
    deletedIds: new Set([99])
  });

  assert.equal(payload.version, 2);
  assert.equal(payload.decks.length, 1);
  assert.equal('cfg' in payload, false);
  assert.equal('deletedIds' in payload, false);
});

test('merges imported learning data while preserving configuration and existing records', () => {
  const payload = makePayload();
  const currentState = {
    cfg: { key: 'local-secret' },
    decks: [{ id: 8, title: 'Chimica', updatedAt: 10 }],
    concepts: [],
    questions: [],
    progress: {},
    deletedIds: new Set()
  };

  const result = mergeTransferPayload(currentState, payload);
  assert.equal(result.state.cfg, currentState.cfg);
  assert.deepEqual(result.state.decks.map(deck => deck.id).sort(), [1, 8]);
  assert.equal(result.state.concepts.length, 1);
  assert.equal(result.state.questions.length, 1);
  assert.equal(result.state.progress['2'].wrongCount, 1);
  assert.deepEqual(result.added, { decks: 1, concepts: 1, questions: 1 });
});

test('does not re-import IDs previously deleted on this device', () => {
  const result = mergeTransferPayload(
    { decks: [], concepts: [], questions: [], progress: {}, deletedIds: new Set([1]) },
    makePayload()
  );
  assert.deepEqual(result.state.decks, []);
  assert.deepEqual(result.state.concepts, []);
  assert.deepEqual(result.state.questions, []);
  assert.deepEqual(result.state.progress, {});
  assert.deepEqual(result.added, { decks: 0, concepts: 0, questions: 0 });
});

test('rejects invalid files without returning partial data', async () => {
  const payload = makePayload();
  payload.questions[0].conceptId = 999;
  assert.throws(
    () => mergeTransferPayload(
      { decks: [], concepts: [], questions: [], progress: {}, deletedIds: new Set() },
      payload
    ),
    /domande senza un concetto valido/
  );
  await assert.rejects(
    readTransferFile({ size: 2, text: async () => '{' }),
    /JSON valido/
  );
});
