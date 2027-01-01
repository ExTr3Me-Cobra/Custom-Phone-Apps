// Keeps the page itself on the device, so the game opens with no connection. Songs are never fetched: they
// are added from a file on the device and kept in the browser's own storage.
const CACHE = 'cobra-keys-333';
const FILES = ['./', 'index.html', 'manifest.webmanifest', 'icon-180.png', 'icon-512.png', 'badge.png', 'note.png', 'levels.js', 'maker.js', 'logo.png'];
self.addEventListener('install', e => { e.waitUntil(caches.open(CACHE).then(c => c.addAll(FILES))); self.skipWaiting(); });
self.addEventListener('activate', e => { e.waitUntil(caches.keys().then(keys => Promise.all(keys.filter(k => k !== CACHE).map(k => caches.delete(k))))); self.clients.claim(); });
// The newest page when the connection gives it within WAIT, the saved one when it does not or when there is none: a tap on the icon
// must open the game on a slow connection too. What comes in later is still kept for the next time.
const WAIT = 2500;
self.addEventListener('fetch', e => {
  if (e.request.method !== 'GET') return;
  if (new URL(e.request.url).origin !== location.origin) return;     // the library is never kept by this page's cache
  const saved = () => caches.match(e.request, { ignoreSearch: true });
  // A page that came back as an error (the site being updated, say) is never kept as the saved copy.
  const stop = new AbortController(); setTimeout(() => stop.abort(), 30000);      // a request that hangs is given up, or it would keep the next ones waiting
  const fresh = fetch(e.request, { cache: 'no-cache', signal: stop.signal }).then(async r => {
    if (!r.ok) return await saved() || r;
    const copy = r.clone(); caches.open(CACHE).then(c => c.put(e.request, copy)).catch(() => {}); return r;
  });
  const late = new Promise(ok => setTimeout(ok, WAIT)).then(saved).then(r => r || fresh);
  e.waitUntil(fresh.then(() => new Promise(ok => setTimeout(ok, 300)), () => {}));
  e.respondWith(Promise.race([fresh, late]).catch(saved));
});

// A notification from the PC helper: an invite to a 1v1, or the other player being ready.
self.addEventListener('push', e => {
  let m = {};
  try { m = e.data.json(); } catch (err) {}
  // (badge: Android paints it all white and only keeps its see-through parts, so it has to be a cut-out shape)
  const note = () => self.registration.showNotification(String(m.title || 'Cobra Keys'), { body: String(m.body || ''), tag: String(m.tag || 'cobra-keys'), renotify: true, icon: 'note.png', badge: 'badge.png', data: { open: m.open || '' } });
  // While the game is open and in front, it shows its own popup: no notification. (An iPhone insists on one
  // for every message, so there it is shown and taken away again at once.)
  e.waitUntil(self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(async list => {
    const open = list.filter(c => c.visibilityState === 'visible');
    if (!open.length) return note();
    for (const c of open) c.postMessage({ news: 1 });
    if (!/iPhone|iPad|iPod|Macintosh/.test(self.navigator.userAgent)) return;
    await note();
    for (const n of await self.registration.getNotifications({ tag: String(m.tag || 'cobra-keys') })) n.close();
  }));
});
// Tapping it brings the game to the front, on its 1v1 screen.
self.addEventListener('notificationclick', e => {
  e.notification.close();
  const open = (e.notification.data || {}).open;
  e.waitUntil(self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(list => {
    const c = list.find(x => 'focus' in x);
    if (c) { c.postMessage({ open }); return c.focus(); }
    return self.clients.openWindow('./' + (open ? '?open=' + open : ''));
  }));
});
