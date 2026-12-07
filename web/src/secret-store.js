const DB_NAME = 'recallbox_secure_secrets';
const STORE_NAME = 'keys';
const KEY_ID = 'secrets_aes_key';
const CIPHERTEXT_KEY = 'recallbox_secrets_v1';

function openDb() {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open(DB_NAME, 1);
    request.onupgradeneeded = () => {
      if (!request.result.objectStoreNames.contains(STORE_NAME)) {
        request.result.createObjectStore(STORE_NAME);
      }
    };
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
}

async function getKey() {
  const db = await openDb();
  const key = await new Promise((resolve, reject) => {
    const tx = db.transaction(STORE_NAME, 'readonly');
    const request = tx.objectStore(STORE_NAME).get(KEY_ID);
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
  if (key) return key;

  const generated = await crypto.subtle.generateKey(
    { name: 'AES-GCM', length: 256 },
    false,
    ['encrypt', 'decrypt']
  );
  await new Promise((resolve, reject) => {
    const tx = db.transaction(STORE_NAME, 'readwrite');
    tx.objectStore(STORE_NAME).put(generated, KEY_ID);
    tx.oncomplete = resolve;
    tx.onerror = () => reject(tx.error);
    tx.onabort = () => reject(tx.error || new Error('Salvataggio della chiave sicura annullato.'));
  });
  return generated;
}

export async function saveSecrets({ key = '', ghToken = '' } = {}) {
  const aesKey = await getKey();
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const plaintext = new TextEncoder().encode(JSON.stringify({ key, ghToken }));
  const encrypted = await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, aesKey, plaintext);
  const payload = {
    iv: Array.from(iv),
    data: Array.from(new Uint8Array(encrypted))
  };
  localStorage.setItem(CIPHERTEXT_KEY, JSON.stringify(payload));
}

export async function loadSecrets() {
  const raw = localStorage.getItem(CIPHERTEXT_KEY);
  if (!raw) return { key: '', ghToken: '' };
  const payload = JSON.parse(raw);
  const aesKey = await getKey();
  const decrypted = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: new Uint8Array(payload.iv) },
    aesKey,
    new Uint8Array(payload.data)
  );
  return JSON.parse(new TextDecoder().decode(decrypted));
}