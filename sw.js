// Keeps the app working offline. Raise VERSION with every change, or phones keep the old copy.
const VERSION = 'loadout-1';
const PICTURES = 'loadout-pictures';
const tiers = ['wood', 'bronze', 'silver', 'gold', 'platinum', 'diamond'].flatMap(t => [1, 2, 3].map(n => `${t}_${n}`)).concat('champion', 'legend');
const FILES = ['./', 'style.css', 'manifest.webmanifest', 'js/app.js', 'js/core.js', 'js/store.js', 'js/bodymap.js', 'js/rest.js', 'data/exercises.json',
  'data/standards.json', 'data/body.json', 'data/thumbs.json', 'img/thumbs.webp', 'img/body.jpg', 'img/body_f.jpg', 'img/icon-180.png', 'img/icon-192.png',
  ...tiers.map(t => `img/ranks/${t}.webp`)];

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
