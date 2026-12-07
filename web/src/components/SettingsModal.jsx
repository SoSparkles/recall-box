import { useEffect, useRef, useState } from 'react';
import { DEFAULT_CFG } from '../api.js';

export function SettingsModal({ open, cfg, onClose, onSave }) {
  const dlgRef = useRef(null);
  const [form, setForm] = useState({ ...DEFAULT_CFG });

  useEffect(() => {
    const dlg = dlgRef.current;
    if (!dlg) return;
    if (open) {
      setForm({ ...DEFAULT_CFG, ...cfg });
      if (!dlg.open) dlg.showModal();
    } else if (dlg.open) {
      dlg.close();
    }
  }, [open, cfg]);

  function updateField(key, value) {
    setForm(prev => ({ ...prev, [key]: value }));
  }

  function handleSubmit(e) {
    e.preventDefault();
    onSave({
      ...form,
      ghToken: (form.ghToken || '').trim(),
      gistId: (form.gistId || '').trim(),
      key: (form.key || '').trim(),
      model: (form.model || '').trim() || DEFAULT_CFG.model,
      visionModel: (form.visionModel || '').trim() || DEFAULT_CFG.visionModel,
      url: (form.url || '').trim() || DEFAULT_CFG.url
    });
  }

  return (
    <dialog
      ref={dlgRef}
      onClose={onClose}
      className="bg-sf text-tx border border-ln rounded-2xl p-6 max-w-md w-[calc(100%-28px)] m-auto"
    >
      <h2 className="text-lg font-bold mb-3">Impostazioni RecallBox</h2>
      <form onSubmit={handleSubmit} className="space-y-3">
        <div className="text-xs font-bold text-ac uppercase tracking-wider pt-1">
          Sync Automatico (GitHub Gist Privato)
        </div>
        <div>
          <label className="block text-xs text-mt mb-1">
            Token GitHub (permesso <code>gist</code>)
          </label>
          <input
            type="password"
            value={form.ghToken}
            onChange={e => updateField('ghToken', e.target.value)}
            placeholder="ghp_... oppure github_pat_..."
            className="w-full bg-bg text-tx border border-ln focus:border-ac rounded-xl px-3 py-2 text-sm outline-none"
          />
        </div>
        <div>
          <label className="block text-xs text-mt mb-1">
            Gist ID (lascia vuoto per rilevare o creare <code>recallbox_sync.json</code>)
          </label>
          <input
            type="text"
            value={form.gistId}
            onChange={e => updateField('gistId', e.target.value)}
            placeholder="Auto-rilevato"
            className="w-full bg-bg text-tx border border-ln focus:border-ac rounded-xl px-3 py-2 text-sm outline-none"
          />
        </div>

        <div className="text-xs font-bold text-ac uppercase tracking-wider pt-2">
          Intelligenza Artificiale
        </div>
        <div>
          <label className="block text-xs text-mt mb-1">
            Token API IA (Groq / OpenAI)
          </label>
          <input
            type="password"
            value={form.key}
            onChange={e => updateField('key', e.target.value)}
            placeholder="gsk_..."
            className="w-full bg-bg text-tx border border-ln focus:border-ac rounded-xl px-3 py-2 text-sm outline-none"
          />
        </div>
        <div className="grid grid-cols-2 gap-2.5">
          <div>
            <label className="block text-xs text-mt mb-1">Modello testo</label>
            <input
              type="text"
              value={form.model}
              onChange={e => updateField('model', e.target.value)}
              className="w-full bg-bg text-tx border border-ln focus:border-ac rounded-xl px-3 py-2 text-sm outline-none"
            />
          </div>
          <div>
            <label className="block text-xs text-mt mb-1">Modello Vision (foto)</label>
            <input
              type="text"
              value={form.visionModel}
              onChange={e => updateField('visionModel', e.target.value)}
              className="w-full bg-bg text-tx border border-ln focus:border-ac rounded-xl px-3 py-2 text-sm outline-none"
            />
          </div>
        </div>
        <div>
          <label className="block text-xs text-mt mb-1">
            Endpoint (compatibile OpenAI)
          </label>
          <input
            type="text"
            value={form.url}
            onChange={e => updateField('url', e.target.value)}
            className="w-full bg-bg text-tx border border-ln focus:border-ac rounded-xl px-3 py-2 text-sm outline-none"
          />
        </div>

        <p className="text-xs text-mt pt-1">
          I token sono salvati cifrati nel browser locale e non vengono mai caricati sul Gist.
        </p>

        <div className="flex justify-end gap-2 pt-3">
          <button
            type="button"
            onClick={onClose}
            className="bg-bg border border-ln hover:border-ac rounded-xl px-4 py-2 text-sm transition"
          >
            Annulla
          </button>
          <button
            type="submit"
            className="bg-ac text-acdark font-semibold rounded-xl px-4 py-2 text-sm hover:brightness-105 transition"
          >
            Salva e Sincronizza
          </button>
        </div>
      </form>
    </dialog>
  );
}