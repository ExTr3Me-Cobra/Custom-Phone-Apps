// Keeps the app working offline. The file list and version come from sw-files.js (python3 tools/build_sw.py).
importScripts('sw-files.js');
const PICTURES = 'loadout-pictures';

self.addEventListener('install', e => e.waitUntil(caches.open(VERSION)
  .then(c => c.addAll(FILES.map(f => new Request(f, { cache: 'reload' })))).then(() => self.skipWaiting())));
self.addEventListener('activate', e => e.waitUntil(caches.keys()
  .then(ks => Promise.all(ks.filter(k => k.startsWith('loadout-') && k !== VERSION && k !== PICTURES).map(k => caches.delete(k)))).then(() => self.clients.claim())));
self.addEventListener('fetch', e => {
  const url = new URL(e.request.url);
  if (e.request.method !== 'GET' || url.origin !== location.origin) return;
  e.respondWith((async () => {
    const hit = await caches.match(e.request.mode === 'navigate' ? './' : e.request, { ignoreSearch: true });
    if (hit) return hit;
    const res = await fetch(e.request);
    // Big exercise pictures are kept once you've looked at them.
    if (res.ok && url.pathname.includes('/pictures/')) { const copy = res.clone(); e.waitUntil(caches.open(PICTURES).then(c => c.put(e.request, copy))); }
    return res;
  })());
});
