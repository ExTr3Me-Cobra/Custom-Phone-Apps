// Saves everything in this browser with IndexedDB. Nothing leaves the phone.
let db;
const open = () => new Promise((ok, no) => {
  const r = indexedDB.open('loadout', 1);
  r.onupgradeneeded = () => r.result.createObjectStore('kv');
  r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error);
});
const run = (mode, f) => new Promise((ok, no) => {
  const t = db.transaction('kv', mode), q = f(t.objectStore('kv'));
  t.oncomplete = () => ok(q?.result); t.onerror = t.onabort = () => no(t.error);
});
/** Loads the saved values for [keys]. */
export async function load(keys) {
  db = await open();
  return Promise.all(keys.map(k => run('readonly', s => s.get(k))));
}
let failed = () => {};
export const onFail = f => { failed = f; };
/** Saves several values together: all of them, or none. */
export function save(values) {
  if (!db) return Promise.resolve(failed());
  return run('readwrite', s => { for (const [k, v] of Object.entries(values)) s.put(v, k); }).catch(failed);
}
export const get = k => run('readonly', s => s.get(k));
export const del = keys => run('readwrite', s => { for (const k of keys) s.delete(k); }).catch(failed);
/** Every saved key that starts with [prefix]. */
export const keysWith = prefix => run('readonly', s => s.getAllKeys(IDBKeyRange.bound(prefix, prefix + '\uffff')));
