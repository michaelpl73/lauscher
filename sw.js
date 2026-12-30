// Hält nur die App selbst offline bereit. Audio und Verzeichnis gehen immer direkt ins Netz.
const NAME = 'lauscher-2';
const FILES = ['./', 'index.html', 'style.css', 'app.js', 'manifest.webmanifest', 'fonts/onest.woff2', 'icon.svg', 'icon-192.png', 'icon-512.png'];
self.addEventListener('install', e => e.waitUntil(caches.open(NAME).then(c => c.addAll(FILES)).then(() => self.skipWaiting())));
self.addEventListener('activate', e => e.waitUntil(caches.keys().then(k => Promise.all(k.filter(n => n.startsWith('lauscher-') && n !== NAME).map(n => caches.delete(n)))).then(() => self.clients.claim())));
self.addEventListener('fetch', e => {
  if (e.request.method !== 'GET' || !e.request.url.startsWith(self.registration.scope)) return;
  e.respondWith(fetch(e.request).then(r => { if (r.ok) { const c = r.clone(); e.waitUntil(caches.open(NAME).then(x => x.put(e.request, c))); } return r; }).catch(() => caches.open(NAME).then(c => c.match(e.request, { ignoreSearch: true })).then(r => r || Response.error())));
});
