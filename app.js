'use strict';
/* Lauscher: Podcast-Player ohne eigenen Server.
   Verzeichnis: Apple-Podcasts-Suche (iTunes Search API). Audio kommt direkt vom Anbieter. */
const $ = s => document.querySelector(s);
// In der Android-App spielt ein Android-Dienst ab, damit Android Auto denselben Stand sieht. N ist die Brücke dorthin.
const N = window.LauscherNative;
let st = { t: 0, d: 0, errors: 0 };
const audio = N ? {
  get currentTime() { return st.t; }, get duration() { return st.d || NaN; }, get paused() { return !st.on; }, get readyState() { return st.ready ? 1 : 0; },
  pause() { N.pause(); }, addEventListener() {}
} : $('#audio');
const API = 'https://itunes.apple.com';
const GENRES = [['', 'Alle'], [1489, 'Nachrichten'], [1488, 'True Crime'], [1303, 'Comedy'], [1324, 'Gesellschaft'], [1533, 'Wissenschaft'], [1487, 'Geschichte'], [1318, 'Technik'], [1321, 'Wirtschaft'], [1545, 'Sport'], [1512, 'Gesundheit'], [1304, 'Bildung'], [1305, 'Kinder & Familie']];

/* ---------- Speicher ---------- */
const S = Object.assign({ subs: [], progress: {}, queue: [], current: null, recent: [], rate: 1, country: 'de' }, (() => {
  try { return JSON.parse(N ? N.state() : localStorage.getItem('lauscher')) || {}; } catch { return {}; }
})());
const sent = {};
function save() {
  if (N) {
    const patch = {}; // nur Geändertes schicken: Hörstand und aktuelle Folge gehören dem Dienst
    for (const k of ['subs', 'queue', 'rate', 'country']) { const v = JSON.stringify(S[k]); if (sent[k] !== v) { sent[k] = v; patch[k] = S[k]; } }
    if (Object.keys(patch).length) N.edit(JSON.stringify(patch));
    return;
  }
  const keys = Object.keys(S.progress);
  if (keys.length > 800) keys.sort((a, b) => S.progress[a].at - S.progress[b].at).slice(0, 200).forEach(k => delete S.progress[k]);
  try { localStorage.setItem('lauscher', JSON.stringify(S)); } catch { toast('Speicher voll: Der Hörstand wird nicht gesichert.'); }
}

/* ---------- Helfer ---------- */
function h(tag, props, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v == null || v === false) continue;
    if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else if (k === 'class') e.className = v;
    else e.setAttribute(k, v === true ? '' : v);
  }
  e.append(...kids.flat().filter(x => x != null && x !== false));
  return e;
}
function icon(name) {
  const NS = 'http://www.w3.org/2000/svg', s = document.createElementNS(NS, 'svg'), u = document.createElementNS(NS, 'use');
  u.setAttribute('href', '#i-' + name); s.append(u); s.setAttribute('aria-hidden', 'true'); return s;
}
let toastT;
function toast(m) { const t = $('#toast'); t.textContent = m; t.classList.add('show'); clearTimeout(toastT); toastT = setTimeout(() => t.classList.remove('show'), 3500); }
// Nur Web-Adressen zulassen; http wird auf https gehoben, sonst blockiert der Browser den Inhalt.
function web(u) { try { const x = new URL(u); if (!/^https?:$/.test(x.protocol)) return ''; if (x.protocol === 'http:' && !x.port) x.protocol = 'https:'; return x.href; } catch { return ''; } }
function clock(s) { s = Math.max(0, Math.floor(s || 0)); const H = Math.floor(s / 3600), m = Math.floor(s / 60) % 60, x = String(s % 60).padStart(2, '0'); return H ? `${H}:${String(m).padStart(2, '0')}:${x}` : `${m}:${x}`; }
function mins(s) { const m = Math.max(1, Math.round(s / 60)); return m < 60 ? `${m} Min.` : `${Math.floor(m / 60)} Std. ${m % 60 ? m % 60 + ' Min.' : ''}`.trim(); }
function day(d) {
  const t = new Date(d); if (!d || isNaN(t)) return '';
  const n = Math.round((new Date().setHours(0, 0, 0, 0) - new Date(t).setHours(0, 0, 0, 0)) / 864e5);
  if (n === 0) return 'Heute'; if (n === 1) return 'Gestern';
  return t.toLocaleDateString('de-DE', { day: 'numeric', month: 'short', year: t.getFullYear() === new Date().getFullYear() ? undefined : 'numeric' });
}
function plain(html) {
  const d = new DOMParser().parseFromString(String(html || '').replace(/<(br|\/p|\/li|\/div)\b[^>]*>/gi, '\n'), 'text/html');
  return d.body.textContent.replace(/[ \t]+\n/g, '\n').replace(/\n{3,}/g, '\n\n').trim();
}
const art = (u, n) => web(u).replace(/\/\d+x\d+(bb)?(-\d+)?\.(jpg|png|webp)$/, `/${n}x${n}bb.$3`);
function image(u, n) { const i = h('img', { alt: '', loading: 'lazy' }); setImg(i, u, n); return i; }
function setImg(i, u, n) { i.onerror = () => { i.onerror = null; i.src = 'icon.svg'; }; i.src = art(u, n) || 'icon.svg'; }

/* ---------- Netz ---------- */
async function get(url, type) {
  const c = new AbortController(), t = setTimeout(() => c.abort(), 15000);
  try { const r = await fetch(url, { signal: c.signal }); if (!r.ok) throw Object.assign(Error('HTTP ' + r.status), { status: r.status }); return await r[type](); } finally { clearTimeout(t); }
}
// Die iTunes-Suche liefert nicht immer CORS-Kopfzeilen; dann hilft ihr offizieller callback-Parameter.
function jsonp(url) {
  return new Promise((ok, no) => {
    const cb = 'lauscher_' + Math.random().toString(36).slice(2), s = document.createElement('script');
    const end = () => { clearTimeout(t); s.remove(); window[cb] = () => { delete window[cb]; }; };
    const t = setTimeout(() => { end(); no(Error('Zeitüberschreitung')); }, 15000);
    window[cb] = d => { end(); delete window[cb]; ok(d); };
    s.onerror = () => { end(); no(Error('Netzfehler')); };
    s.src = `${url}&callback=${cb}`; document.head.append(s);
  });
}
const cache = new Map();
function cached(key, fn, fresh) {
  const c = cache.get(key);
  if (c && !fresh && Date.now() - c.at < 6e5) return c.p;
  const p = fn(); cache.set(key, { at: Date.now(), p }); p.catch(() => cache.delete(key)); return p;
}
const itunes = (path, fresh) => cached(path, () => get(API + path, 'json').catch(e => { if (e.status) throw e; return jsonp(API + path); }), fresh);

const fromItunes = r => ({ id: 'it:' + r.collectionId, title: r.collectionName || r.trackName || 'Ohne Titel', author: r.artistName || '', art: r.artworkUrl600 || r.artworkUrl100 || r.artworkUrl160 || '', feed: r.feedUrl || '' });

async function charts(genre) {
  const d = await cached(`charts/${S.country}/${genre}`, () => get(`${API}/${S.country}/rss/toppodcasts/limit=36/${genre ? `genre=${genre}/` : ''}json`, 'json'));
  return [].concat(d.feed.entry || []).map(e => ({ id: 'it:' + e.id.attributes['im:id'], title: e['im:name'].label, author: e['im:artist']?.label || '', art: e['im:image']?.at(-1)?.label || '', feed: '' }));
}
async function search(q) {
  const d = await itunes(`/search?media=podcast&entity=podcast&country=${S.country}&limit=50&term=${encodeURIComponent(q)}`);
  return d.results.filter(r => r.collectionId).map(fromItunes);
}
const episodes = (results, pod) => results.filter(r => r.episodeUrl && 'it:' + r.collectionId === pod.id).map(r => ({
  key: r.episodeGuid || String(r.trackId), title: r.trackName, url: web(r.episodeUrl), date: r.releaseDate, dur: (r.trackTimeMillis || 0) / 1000,
  desc: plain(r.description || r.shortDescription), podId: pod.id, podTitle: pod.title, art: r.artworkUrl600 || pod.art
})).filter(e => e.url).sort((a, b) => new Date(b.date) - new Date(a.date));
// Neue Folgen aller Abos. Gebündelt, weil Apple nur etwa 20 Anfragen pro Minute erlaubt.
async function latest(subs) {
  const it = subs.filter(s => s.id.startsWith('it:')), jobs = subs.filter(s => s.id.startsWith('rss:')).map(s => ({ n: 1, p: rss(s.id.slice(4)).then(d => d.eps.slice(0, 8)) }));
  for (let i = 0; i < it.length; i += 20) {
    const part = it.slice(i, i + 20);
    jobs.push({ n: part.length, p: itunes(`/lookup?id=${part.map(s => s.id.slice(3)).join(',')}&country=${S.country}&media=podcast&entity=podcastEpisode&limit=8`).then(d => part.flatMap(s => episodes(d.results, s))) });
  }
  const r = await Promise.allSettled(jobs.map(j => j.p));
  return { eps: r.flatMap(x => x.value || []).sort((a, b) => new Date(b.date || 0) - new Date(a.date || 0)).slice(0, 40), lost: jobs.reduce((n, j, i) => n + (r[i].status === 'rejected' ? j.n : 0), 0), err: r.find(x => x.reason)?.reason };
}
// Liefert { pod, eps }. Erst das Verzeichnis, sonst der RSS-Feed.
async function podcast(id, limit = 200, fresh) {
  if (id.startsWith('rss:')) return rss(id.slice(4), fresh);
  const d = await itunes(`/lookup?id=${encodeURIComponent(id.slice(3))}&country=${S.country}&media=podcast&entity=podcastEpisode&limit=${limit}`, fresh);
  const head = d.results.find(r => r.kind === 'podcast' || r.wrapperType === 'track' && r.feedUrl);
  if (!head) throw Error('nicht gefunden');
  const pod = fromItunes(head), eps = episodes(d.results, pod);
  if (!eps.length && pod.feed) { const f = await rss(pod.feed, fresh); return { pod, eps: f.eps.map(e => ({ ...e, podId: pod.id })) }; }
  return { pod, eps };
}
function rss(raw, fresh) {
  const url = web(raw);
  return cached('rss/' + url, async () => {
    const x = new DOMParser().parseFromString(await get(url, 'text'), 'text/xml'), ch = x.querySelector('channel');
    if (!ch || x.querySelector('parsererror')) throw Error('kein Feed');
    const one = (n, name) => [...n.children].find(c => c.nodeName.toLowerCase() === name);
    const txt = (n, name) => one(n, name)?.textContent.trim() || '';
    const pod = { id: 'rss:' + url, title: txt(ch, 'title') || url, author: txt(ch, 'itunes:author'), art: one(ch, 'itunes:image')?.getAttribute('href') || ch.querySelector('image > url')?.textContent.trim() || '', feed: url };
    const eps = [...ch.querySelectorAll('item')].map(i => {
      const src = web(one(i, 'enclosure')?.getAttribute('url')), d = new Date(txt(i, 'pubdate'));
      return { key: txt(i, 'guid') || src, title: txt(i, 'title') || 'Ohne Titel', url: src, date: isNaN(d) ? '' : d.toISOString(),
        dur: txt(i, 'itunes:duration').split(':').reduce((a, v) => a * 60 + (+v || 0), 0),
        desc: plain(txt(i, 'content:encoded') || txt(i, 'description')), podId: pod.id, podTitle: pod.title, art: one(i, 'itunes:image')?.getAttribute('href') || pod.art };
    }).filter(e => e.url).sort((a, b) => new Date(b.date || 0) - new Date(a.date || 0));
    return { pod, eps };
  }, fresh);
}

/* ---------- Player ---------- */
let loaded = null, waiting = false, sleepAt = 0, sleepEnd = false, lastSave = 0;
const prog = k => S.progress[k] || { t: 0, d: 0 };
// gekürzt speichern, damit localStorage nicht vollläuft
const slim = e => ({ ...e, desc: (e.desc || '').slice(0, 1500) });

function store(done) {
  if (N) return;
  const c = S.current; if (!c || loaded !== c.key) return;
  if (!done && audio.readyState < 1) return;
  const d = isFinite(audio.duration) ? audio.duration : c.dur;
  S.progress[c.key] = { t: done ? 0 : audio.currentTime, d, done: done || (prog(c.key).done && audio.currentTime < 5), at: Date.now() };
  lastSave = Date.now(); save();
}
function load(ep, autoplay) {
  if (N) { N.play(JSON.stringify(slim(ep))); return; }
  store();
  S.current = slim(ep); S.queue = S.queue.filter(e => e.key !== ep.key);
  S.recent = [S.current, ...S.recent.filter(e => e.key !== ep.key)].slice(0, 30);
  loaded = ep.key; waiting = autoplay;
  const p = prog(ep.key), start = p.t;
  audio.src = ep.url;
  audio.onloadedmetadata = () => { if (start > 3 && !(start > audio.duration - 5)) audio.currentTime = start; audio.playbackRate = S.rate; };
  audio.defaultPlaybackRate = audio.playbackRate = S.rate;
  save(); meta(); paint();
  if (autoplay) start_();
}
function start_() {
  audio.play().catch(e => { waiting = false; paint(); if (e.name === 'NotAllowedError') toast('Tippe auf Abspielen, um fortzufahren.'); });
}
function toggle(ep) {
  if (ep && ep.key !== S.current?.key) return load(ep, true);
  if (!S.current) return;
  if (N) return st.key !== S.current.key ? N.play(JSON.stringify(S.current)) : st.on ? N.pause() : N.resume();
  if (loaded !== S.current.key || audio.error) return load(S.current, true);
  audio.paused ? start_() : audio.pause();
}
function seekTo(t) {
  if (N) { t = Math.max(0, st.d ? Math.min(t, st.d - 0.5) : t); N.seek(t); st.t = t; return tick(); }
  if (loaded !== S.current?.key || audio.readyState < 1) {
    if (!S.current || loaded) return; // lädt noch
    const p = prog(S.current.key), d = p.d || S.current.dur;
    S.progress[S.current.key] = { ...p, d, t: Math.max(0, d ? Math.min(t, d - 1) : t), at: Date.now() }; save(); return tick();
  }
  audio.currentTime = Math.max(0, Math.min(t, (audio.duration || 1e9) - 0.5)); tick();
}
const now = () => loaded === S.current?.key && audio.readyState > 0 ? audio.currentTime : prog(S.current?.key).t;
const total = () => loaded === S.current?.key && isFinite(audio.duration) ? audio.duration : prog(S.current?.key).d || S.current?.dur || 0;

function meta() {
  const c = S.current; $('#mini').hidden = !c; if (!c) return;
  $('#full').style.setProperty('--art', art(c.art, 200) ? `url("${art(c.art, 200)}")` : 'none');
  setImg($('#miniArt'), c.art, 160); setImg($('#fullArt'), c.art, 600);
  $('#miniTitle').textContent = $('#fullTitle').textContent = c.title;
  $('#miniPod').textContent = $('#fullPod').textContent = c.podTitle;
  $('#fullPod').href = '#/p/' + encodeURIComponent(c.podId); $('#fullDesc').textContent = c.desc;
  if (!N && 'mediaSession' in navigator && 'MediaMetadata' in window) navigator.mediaSession.metadata = new MediaMetadata({ title: c.title, artist: c.podTitle, artwork: web(c.art) ? [{ src: art(c.art, 512), sizes: '512x512' }] : [] });
}
function setBtn(b, on, label) { if (b.dataset.on !== String(on)) { b.dataset.on = on; const old = b.querySelector('svg'), i = icon(on ? 'pause' : 'play'); old ? old.replaceWith(i) : b.prepend(i); } b.setAttribute('aria-label', (on ? 'Pause' : 'Abspielen') + (label ? ': ' + label : '')); }
function paint() {
  const on = loaded === S.current?.key && !audio.paused;
  document.querySelectorAll('.toggle').forEach(b => { setBtn(b, on); b.classList.toggle('wait', waiting); });
  document.querySelectorAll('[data-key]').forEach(li => {
    const me = li.dataset.key === S.current?.key; li.classList.toggle('now', me);
    const b = li.querySelector('.ep-play'); if (b) { setBtn(b, me && on, li.dataset.title); b.classList.toggle('wait', me && waiting); }
  });
  if (!N && 'mediaSession' in navigator) navigator.mediaSession.playbackState = on ? 'playing' : 'paused';
  tick();
}
let dragging = false;
function tick() {
  if (!S.current) return;
  const t = now(), d = total(), s = $('#seek');
  $('#full').style.setProperty('--p', d ? t / d : 0);
  document.querySelectorAll('.now .left').forEach(e => { e.textContent = d && t > 3 ? `noch ${mins(d - t)}` : d ? mins(d) : 'Abspielen'; });
  $('#miniFill').style.width = d ? Math.min(100, t / d * 100) + '%' : 0;
  s.max = Math.max(1, Math.floor(d)); if (!dragging) { s.value = t; $('#tNow').textContent = clock(t); }
  s.setAttribute('aria-valuetext', `${clock(t)} von ${clock(d)}`);
  $('#tLeft').textContent = d ? '−' + clock(d - t) : '';
}
audio.addEventListener('timeupdate', () => {
  tick(); if (Date.now() - lastSave > 5000) store();
  if (sleepAt && Date.now() >= sleepAt) { audio.pause(); clearSleep(); toast('Einschlaftimer: Wiedergabe pausiert.'); }
});
for (const ev of ['play', 'pause', 'durationchange']) audio.addEventListener(ev, paint);
audio.addEventListener('play', () => { if (sleepAt && Date.now() >= sleepAt) clearSleep(); }); // während der Pause abgelaufen
audio.addEventListener('playing', () => { waiting = false; paint(); });
audio.addEventListener('waiting', () => { waiting = true; paint(); });
audio.addEventListener('pause', () => { waiting = false; store(); paint(); });
audio.addEventListener('ended', () => {
  store(true); loaded = null; const next = S.queue[0];
  if (sleepEnd) clearSleep(); else if (next) { load(next, true); if (route().name === 'liste') render(); return; }
  paint(); refreshRows();
});
audio.addEventListener('error', () => { if (!loaded) return; waiting = false; paint(); toast(navigator.onLine ? 'Diese Folge lässt sich gerade nicht abspielen.' : 'Keine Internetverbindung.'); });
function clearSleep() { sleepAt = 0; sleepEnd = false; $('#sleep').value = '0'; }
addEventListener('pagehide', () => store());
document.addEventListener('visibilitychange', () => { if (document.hidden) store(); });

document.querySelectorAll('.toggle').forEach(b => b.onclick = () => toggle());
document.querySelectorAll('[data-skip]').forEach(b => b.onclick = () => seekTo(now() + +b.dataset.skip));
$('#seek').addEventListener('input', e => { dragging = true; $('#full').style.setProperty('--p', e.target.value / e.target.max); $('#tNow').textContent = clock(e.target.value); });
$('#seek').addEventListener('change', e => { dragging = false; seekTo(+e.target.value); });
$('#rate').value = String(S.rate);
$('#rate').onchange = e => { S.rate = +e.target.value; audio.defaultPlaybackRate = audio.playbackRate = S.rate; save(); };
$('#sleep').onchange = e => { const v = e.target.value; sleepEnd = v === 'end'; sleepAt = +v ? Date.now() + v * 6e4 : 0; if (N) N.sleep(sleepEnd ? -1 : v * 60); };
$('#miniOpen').onclick = () => { $('#full').showModal(); $('#full').scrollTop = 0; };
$('#fullClose').onclick = () => $('#full').close();
$('#fullPod').onclick = () => $('#full').close();
if (!N && 'mediaSession' in navigator) for (const [a, f] of Object.entries({
  play: () => toggle(), pause: () => audio.pause(), seekbackward: d => seekTo(now() - (d.seekOffset || 15)), seekforward: d => seekTo(now() + (d.seekOffset || 30)),
  seekto: d => seekTo(d.seekTime), nexttrack: () => { if (S.queue[0]) load(S.queue[0], true); }
})) try { navigator.mediaSession.setActionHandler(a, f); } catch { /* nicht unterstützt */ }
document.addEventListener('keydown', e => {
  if (e.target.closest('input,select,button,a,textarea') || e.ctrlKey || e.metaKey || e.altKey || !S.current) return;
  if (e.key === ' ') { e.preventDefault(); toggle(); }
  if (e.key === 'ArrowLeft') seekTo(now() - 15);
  if (e.key === 'ArrowRight') seekTo(now() + 30);
});

/* ---------- Android-App ---------- */
let rev = -1;
function sync() {
  if (!N) return;
  const old = st, key = S.current?.key, queue = S.queue.map(e => e.key).join();
  st = Object.assign({ t: 0, d: 0, errors: 0 }, JSON.parse(N.status()));
  if (st.rev !== rev) {
    Object.assign(S, JSON.parse(N.state())); rev = st.rev;
    for (const k of ['subs', 'queue', 'rate', 'country']) sent[k] = JSON.stringify(S[k]);
    if (S.current?.key !== key) meta();
    $('#rate').value = String(S.rate); refreshRows();
    if (route().name === 'liste' && (S.queue.map(e => e.key).join() !== queue || S.current?.key !== key)) render();
  }
  loaded = st.key ?? null; waiting = !!st.wait;
  if (!st.sleep && old.sleep) clearSleep();
  if (st.errors > old.errors) toast(navigator.onLine ? 'Diese Folge lässt sich gerade nicht abspielen.' : 'Keine Internetverbindung.');
  if (st.on !== old.on || st.wait !== old.wait || st.key !== old.key) paint(); else tick();
}
// Zurück-Taste: erst den großen Player schließen.
window.androidBack = () => { const f = $('#full'), open = f.open; if (open) f.close(); return open; };

/* ---------- Bausteine ---------- */
const podUrl = id => '#/p/' + encodeURIComponent(id);
const grid = pods => h('ul', { class: 'grid' }, pods.map(p => h('li', {}, h('a', { href: podUrl(p.id) }, image(p.art, 400), h('b', {}, p.title), h('small', {}, p.author)))));
function empty(title, text, action) { return h('div', { class: 'empty' }, h('b', {}, title), text, action && h('div', {}, action)); }
function failed(text) { const e = empty('Das hat nicht geklappt', text || (navigator.onLine ? 'Das Podcast-Verzeichnis antwortet nicht. Versuche es gleich noch einmal.' : 'Du bist offline. Sobald du wieder Internet hast, geht es weiter.'), h('button', { class: 'btn', onclick: () => render() }, 'Erneut versuchen')); e.classList.add('error'); return e; }
const limit = e => e?.status === 403 || e?.status === 429 ? 'Zu viele Anfragen an das Podcast-Verzeichnis. Warte etwa eine Minute und versuche es dann erneut.' : '';
const loading = () => h('p', { class: 'load', role: 'status' }, 'Wird geladen …');

function left(ep) {
  const p = prog(ep.key), dur = p.d || ep.dur;
  return p.done && !p.t ? 'Gehört' : p.t > 3 && dur ? `noch ${mins(dur - p.t)}` : dur ? mins(dur) : 'Abspielen';
}
// Abspielknopf, der gleich die Restzeit zeigt
function playBtn(ep) { const b = h('button', { class: 'ep-play', onclick: () => toggle(ep) }, h('span', { class: 'left' }, left(ep))); setBtn(b, false, ep.title); return b; }
function card(ep) {
  const li = h('li', { 'data-key': ep.key, 'data-title': ep.title }, image(ep.art, 400), h('b', {}, ep.title), h('small', {}, ep.podTitle), playBtn(ep));
  li._ep = ep; return li;
}
function row(ep, { withArt, remove } = {}) {
  const p = prog(ep.key), queued = () => S.queue.some(e => e.key === ep.key);
  const desc = h('p', { hidden: true }, ep.desc || 'Zu dieser Folge gibt es keine Beschreibung.');
  const text = h('button', { class: 'ep-text', 'aria-expanded': 'false', onclick: () => { desc.hidden = !desc.hidden; text.setAttribute('aria-expanded', String(!desc.hidden)); } },
    h('b', {}, ep.title), withArt && h('small', {}, ep.podTitle));
  const q = h('button', { class: 'icon' });
  const paintQ = () => { const on = queued(); q.classList.toggle('on', on); q.replaceChildren(icon(remove ? 'x' : on ? 'check' : 'queue')); q.setAttribute('aria-label', `${on ? 'Von der Warteliste entfernen' : 'Auf die Warteliste'}: ${ep.title}`); };
  q.onclick = () => {
    sync();
    if (queued()) { S.queue = S.queue.filter(e => e.key !== ep.key); toast('Von der Warteliste entfernt.'); }
    else { S.queue.push(slim(ep)); toast('Auf der Warteliste.'); }
    save(); remove ? render() : paintQ();
  };
  paintQ();
  const li = h('li', { class: 'ep' + (withArt ? ' with-art' : '') + (p.done && !p.t ? ' done' : ''), 'data-key': ep.key, 'data-title': ep.title },
    withArt && image(ep.art, 160), text, h('div', { class: 'acts' }, playBtn(ep), h('small', {}, day(ep.date)), q), desc);
  li._ep = ep;
  return li;
}
function refreshRows() { document.querySelectorAll('[data-key]').forEach(li => { const p = prog(li._ep.key); li.classList.toggle('done', !!p.done && !p.t); li.querySelector('.left').textContent = left(li._ep); }); tick(); }

/* ---------- Seiten ---------- */
let genre = '', runId = 0;
function route() {
  const [, name, arg] = location.hash.split('/');
  let a = ''; try { a = decodeURIComponent(arg || ''); } catch { /* defekte Adresse */ }
  return { name: name || 'home', arg: a };
}
function searchForm(q) {
  const i = h('input', { type: 'search', placeholder: 'Titel oder RSS-Link', 'aria-label': 'Podcasts suchen', value: q || '', enterkeyhint: 'search', autocomplete: 'off' });
  return h('form', { class: 'search', role: 'search', onsubmit: e => {
    e.preventDefault(); const v = i.value.trim(); i.blur(); if (!v) return void (location.hash = '#/');
    const next = /^https?:\/\//i.test(v) ? podUrl('rss:' + web(v)) : '#/suche/' + encodeURIComponent(v);
    location.hash === next ? render() : location.hash = next;
  } }, i, h('button', { 'aria-label': 'Suchen' }, icon('search')));
}
const pages = {
  async home(v, alive) {
    const open = S.recent.filter(e => prog(e.key).t > 30 && e.key !== S.current?.key).slice(0, 8);
    v.append(h('h1', {}, 'Entdecken'), searchForm());
    if (open.length) v.append(h('h2', {}, 'Weiterhören'), h('ul', { class: 'shelf' }, open.map(card)));
    const box = h('div'), chips = h('div', { class: 'chips', role: 'group', 'aria-label': 'Kategorie' });
    const country = h('select', { 'aria-label': 'Land der Charts', onchange: e => { S.country = e.target.value; save(); show(); } }, [['de', 'Deutschland'], ['at', 'Österreich'], ['ch', 'Schweiz']].map(([c, n]) => h('option', { value: c, selected: c === S.country }, n)));
    let n = 0;
    const show = async () => {
      const me = ++n; chips.replaceChildren(...GENRES.map(([id, name]) => h('button', { 'aria-pressed': String(id === genre), onclick: () => { const x = chips.scrollLeft; genre = id; show(); chips.scrollLeft = x; } }, name)));
      box.replaceChildren(loading()); let out;
      try { const p = await charts(genre); out = p.length ? grid(p) : empty('Keine Podcasts gefunden', 'In dieser Kategorie gibt es gerade keine Charts.'); } catch (e) { out = failed(limit(e)); }
      if (alive() && me === n) box.replaceChildren(out);
    };
    v.append(h('div', { class: 'head' }, h('h2', {}, 'Charts'), country), chips, box);
    await show();
  },
  async suche(v, alive, q) {
    const box = h('div', {}, loading()); v.append(h('h1', {}, `Suche: ${q}`), searchForm(q), box); let out;
    try { const p = await search(q); out = p.length ? grid(p) : empty('Nichts gefunden', 'Prüfe die Schreibweise oder suche nach einem anderen Begriff. Du kannst auch die RSS-Adresse eines Podcasts eingeben.'); } catch (e) { out = failed(limit(e)); }
    if (alive()) box.replaceChildren(out);
  },
  async p(v, alive, id) {
    const box = h('div', {}, loading());
    v.append(h('button', { class: 'back', onclick: () => history.length > 1 ? history.back() : location.hash = '#/' }, icon('back'), 'Zurück'), box);
    let d; try { d = await podcast(id); } catch (e) {
      if (alive()) box.replaceChildren(failed(id.startsWith('rss:') && navigator.onLine ? 'Der Feed lässt sich nicht laden. Entweder stimmt die Adresse nicht, oder der Anbieter erlaubt keinen Abruf aus dem Browser. Suche den Podcast dann über seinen Titel.' : limit(e)));
      return;
    }
    if (!alive()) return;
    const { pod, eps } = d, isSub = () => S.subs.some(s => s.id === pod.id);
    const sub = h('button', { class: 'btn' });
    const paintSub = () => { sub.textContent = isSub() ? 'Abo beenden' : 'Abonnieren'; sub.classList.toggle('line', isSub()); };
    sub.onclick = () => { sync(); if (isSub()) S.subs = S.subs.filter(s => s.id !== pod.id); else S.subs.push(pod); save(); paintSub(); toast(isSub() ? 'Abonniert. Neue Folgen findest du unter Abos.' : 'Abo beendet.'); };
    paintSub(); document.title = pod.title + ' – Lauscher';
    const list = h('ul', { class: 'eps' }), more = h('button', { class: 'btn line more' }), none = empty('Keine Folge gefunden', 'Kein Titel passt zu deiner Eingabe.');
    let q = '', shown = 40;
    const fill = () => {
      const hit = eps.filter(e => e.title.toLowerCase().includes(q));
      list.replaceChildren(...hit.slice(0, shown).map(e => row(e))); more.hidden = hit.length <= shown; more.textContent = `Weitere Folgen (${hit.length - shown})`; none.hidden = !!hit.length || !eps.length; paint();
    };
    more.onclick = () => { shown += 40; fill(); };
    const filter = h('input', { type: 'search', placeholder: 'Folgen durchsuchen', 'aria-label': 'Folgen durchsuchen', oninput: e => { q = e.target.value.trim().toLowerCase(); shown = 40; fill(); } });
    box.replaceChildren(h('div', { class: 'pod' }, image(pod.art, 400), h('div', {}, h('h1', {}, pod.title), h('p', {}, pod.author), sub)),
      eps.length ? h('div', { class: 'search' }, filter) : empty('Noch keine Folgen', 'Dieser Podcast hat keine abspielbaren Folgen.'), list, none, more);
    fill();
  },
  async abos(v, alive) {
    v.append(h('h1', {}, 'Abos'));
    if (!S.subs.length) return v.append(empty('Noch keine Abos', 'Abonniere einen Podcast, dann erscheinen seine neuen Folgen hier.', h('button', { class: 'btn', onclick: () => location.hash = '#/' }, 'Podcasts entdecken')));
    const box = h('div', {}, loading());
    v.append(grid(S.subs), h('h2', {}, 'Neue Folgen'), box);
    const { eps, lost, err } = await latest(S.subs);
    if (!alive()) return;
    if (lost === S.subs.length) return box.replaceChildren(failed(limit(err)));
    box.replaceChildren(h('ul', { class: 'eps' }, eps.map(e => row(e, { withArt: true }))));
    if (lost) box.prepend(h('p', { class: 'empty' }, `${lost} von ${S.subs.length} Podcasts konnten nicht geladen werden.`));
    paint();
  },
  liste(v) {
    v.append(h('h1', {}, 'Warteliste'));
    v.append(S.queue.length ? h('ul', { class: 'eps' }, S.queue.map(e => row(e, { withArt: true, remove: true }))) : empty('Die Warteliste ist leer', 'Füge Folgen über das Listensymbol hinzu. Sie laufen dann nacheinander.'));
    const past = S.recent.filter(e => !S.queue.some(q => q.key === e.key));
    if (past.length) v.append(h('h2', {}, 'Zuletzt gehört'), h('ul', { class: 'eps' }, past.map(e => row(e, { withArt: true }))));
  }
};
function render(focus) {
  const r = route(), id = ++runId, v = $('#view'), name = Object.hasOwn(pages, r.name) ? r.name : 'home';
  v.replaceChildren(); document.title = 'Lauscher – Podcasts hören';
  document.querySelectorAll('[data-nav]').forEach(a => a.dataset.nav === (name === 'suche' ? 'home' : name) ? a.setAttribute('aria-current', 'page') : a.removeAttribute('aria-current'));
  pages[name](v, () => id === runId, r.arg); paint();
  if (focus === true) { scrollTo(0, 0); v.focus({ preventScroll: true }); }
}
addEventListener('hashchange', () => { if ($('#full').open) $('#full').close(); render(true); });

if (N) { sync(); setInterval(() => { if (!document.hidden) sync(); }, 400); }
meta(); render();
if (!N && 'serviceWorker' in navigator && location.protocol.startsWith('http')) navigator.serviceWorker.register('sw.js').catch(() => {});
