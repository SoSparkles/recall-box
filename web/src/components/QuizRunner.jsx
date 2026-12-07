import { useState } from 'react';
import { evaluateOpenAnswer } from '../api.js';

export function QuizRunner({ sessionTitle, items, conceptsById, cfg, onAnswerRecorded, onExit }) {
  const [index, setIndex] = useState(0);
  const [selectedIdx, setSelectedIdx] = useState(null);
  const [openText, setOpenText] = useState('');
  const [evaluating, setEvaluating] = useState(false);
  const [result, setResult] = useState(null); // { isCorrect, feedback, score }
  const [sessionStats, setSessionStats] = useState({ correct: 0, wrong: 0 });
  const [errorMsg, setErrorMsg] = useState('');

  if (!items || items.length === 0) {
    return (
      <div className="bg-sf border border-ln rounded-2xl p-6 text-center space-y-4">
        <p className="text-sm text-mt">Nessuna domanda disponibile per questa sessione.</p>
        <button
          type="button"
          onClick={onExit}
          className="bg-bg border border-ln hover:border-ac rounded-xl px-4 py-2 text-sm transition"
        >
          Torna indietro
        </button>
      </div>
    );
  }

  if (index >= items.length) {
    return (
      <div className="bg-sf border border-ln rounded-2xl p-6 text-center space-y-4">
        <h2 className="text-xl font-bold">Sessione completata</h2>
        <div className="flex justify-center gap-4 text-sm">
          <span className="bg-bg border border-ac/40 text-ac px-4 py-2 rounded-xl font-semibold">
            Corrette: {sessionStats.correct}
          </span>
          <span className="bg-bg border border-wa/40 text-wa px-4 py-2 rounded-xl font-semibold">
            Da ripassare domani: {sessionStats.wrong}
          </span>
        </div>
        <button
          type="button"
          onClick={onExit}
          className="bg-ac text-acdark font-semibold rounded-xl px-5 py-2.5 text-sm hover:brightness-105 transition"
        >
          Torna alla dashboard
        </button>
      </div>
    );
  }

  const question = items[index];
  const concept = conceptsById.get(question.conceptId);

  function submitMcq() {
    if (selectedIdx === null || result) return;
    const isCorrect = selectedIdx === question.correctIndex;
    const chosenText = question.options[selectedIdx] || '';
    const resObj = {
      isCorrect,
      feedback: question.expectedAnswer || (isCorrect ? 'Risposta esatta!' : `Risposta corretta: ${question.options[question.correctIndex]}`)
    };
    setResult(resObj);
    setSessionStats(prev => ({
      correct: prev.correct + (isCorrect ? 1 : 0),
      wrong: prev.wrong + (isCorrect ? 0 : 1)
    }));
    onAnswerRecorded({
      conceptId: question.conceptId,
      isCorrect,
      mistakeNote: isCorrect ? '' : `Scelto "${chosenText}" invece di "${question.options[question.correctIndex]}"`
    });
  }

  async function submitOpen(e) {
    e.preventDefault();
    const answer = openText.trim();
    if (!answer || evaluating || result) return;
    setEvaluating(true);
    setErrorMsg('');
    try {
      const evalRes = await evaluateOpenAnswer(cfg, {
        questionPrompt: question.prompt,
        expectedAnswer: question.expectedAnswer,
        userAnswer: answer
      });
      const resObj = {
        isCorrect: evalRes.passed,
        score: evalRes.score,
        feedback: evalRes.feedback
      };
      setResult(resObj);
      setSessionStats(prev => ({
        correct: prev.correct + (evalRes.passed ? 1 : 0),
        wrong: prev.wrong + (evalRes.passed ? 0 : 1)
      }));
      onAnswerRecorded({
        conceptId: question.conceptId,
        isCorrect: evalRes.passed,
        mistakeNote: evalRes.passed ? '' : answer.slice(0, 140)
      });
    } catch (err) {
      setErrorMsg(err.message || 'Errore nella valutazione IA.');
    } finally {
      setEvaluating(false);
    }
  }

  function nextQuestion() {
    setSelectedIdx(null);
    setOpenText('');
    setResult(null);
    setErrorMsg('');
    setIndex(prev => prev + 1);
  }

  return (
    <div className="bg-sf border border-ln rounded-2xl p-6 space-y-5">
      <div className="flex items-center justify-between gap-2 border-b border-ln pb-3">
        <div>
          <div className="text-xs text-ac font-semibold uppercase tracking-wider">{sessionTitle}</div>
          <div className="text-xs text-mt mt-0.5">
            Domanda {index + 1} di {items.length} · {question.type === 'mcq' ? 'Risposta multipla' : 'Risposta aperta'}
          </div>
        </div>
        <button
          type="button"
          onClick={onExit}
          className="bg-bg border border-ln hover:border-ac rounded-xl px-3 py-1.5 text-xs transition"
        >
          Esci
        </button>
      </div>

      {concept && (
        <div className="text-xs text-mt bg-bg border border-ln rounded-xl px-3 py-2">
          Argomento: <strong className="text-tx">{concept.title}</strong>
        </div>
      )}

      <div className="text-base font-semibold leading-relaxed">{question.prompt}</div>

      {question.type === 'mcq' ? (
        <div className="space-y-2">
          {question.options.map((opt, idx) => {
            let style = 'bg-bg border-ln hover:border-ac/60';
            if (result) {
              if (idx === question.correctIndex) style = 'bg-ac/15 border-ac text-ac font-medium';
              else if (idx === selectedIdx) style = 'bg-rd/15 border-rd text-rd';
            } else if (idx === selectedIdx) {
              style = 'bg-ac/15 border-ac text-ac font-medium';
            }
            return (
              <button
                key={idx}
                type="button"
                disabled={Boolean(result)}
                onClick={() => setSelectedIdx(idx)}
                className={`w-full text-left border rounded-xl px-4 py-3 text-sm transition ${style}`}
              >
                {opt}
              </button>
            );
          })}

          {!result && (
            <button
              type="button"
              onClick={submitMcq}
              disabled={selectedIdx === null}
              className="mt-2 bg-ac text-acdark font-semibold disabled:opacity-40 rounded-xl px-5 py-2.5 text-sm transition"
            >
              Conferma risposta
            </button>
          )}
        </div>
      ) : (
        <form onSubmit={submitOpen} className="space-y-3">
          <textarea
            rows={4}
            value={openText}
            onChange={e => setOpenText(e.target.value)}
            disabled={Boolean(result) || evaluating}
            placeholder="Scrivi la tua risposta qui..."
            className="w-full bg-bg text-tx border border-ln focus:border-ac rounded-xl p-3 text-sm outline-none"
          />
          {!result && (
            <button
              type="submit"
              disabled={!openText.trim() || evaluating}
              className="bg-ac text-acdark font-semibold disabled:opacity-40 rounded-xl px-5 py-2.5 text-sm transition"
            >
              {evaluating ? 'Valutazione IA in corso…' : 'Verifica con IA'}
            </button>
          )}
        </form>
      )}

      {errorMsg && <div className="text-xs text-wa">{errorMsg}</div>}

      {result && (
        <div
          className={`border rounded-xl p-4 space-y-2 ${
            result.isCorrect ? 'bg-ac/10 border-ac/50' : 'bg-wa/10 border-wa/50'
          }`}
        >
          <div className="flex items-center justify-between text-sm font-bold">
            <span className={result.isCorrect ? 'text-ac' : 'text-wa'}>
              {result.isCorrect ? 'Corretto!' : 'Sbagliato — verrà riproposto domani'}
            </span>
            {typeof result.score === 'number' && (
              <span className="text-xs text-mt">Punteggio: {Math.round(result.score * 100)}%</span>
            )}
          </div>
          <p className="text-xs text-tx/90 leading-relaxed">{result.feedback}</p>
          {question.type === 'open' && question.expectedAnswer && (
            <p className="text-xs text-mt pt-1 border-t border-ln/60">
              <strong className="text-tx">Risposta modello:</strong> {question.expectedAnswer}
            </p>
          )}
          <div className="pt-2">
            <button
              type="button"
              onClick={nextQuestion}
              className="bg-ac text-acdark font-semibold rounded-xl px-4 py-2 text-xs hover:brightness-105 transition"
            >
              {index + 1 < items.length ? 'Prossima domanda →' : 'Vedi riepilogo'}
            </button>
          </div>
        </div>
      )}
    </div>
  );
}