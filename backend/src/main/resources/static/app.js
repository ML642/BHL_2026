// RubbleMesh HQ dashboard (SPEC §14). Plain JS, no build step.
// Live updates over SSE; falls back to polling GET /api/victims every 5 s while SSE is down.
'use strict';

const KEY_STORAGE = 'rm.apiKey';
const POLL_MS = 5000;
const STATUS_COLOR = { DETECTED: '#e53935', TEAM_ASSIGNED: '#f9a825', EXTRACTED: '#43a047' };
const STATUS_LABEL = { DETECTED: 'Detected', TEAM_ASSIGNED: 'Team assigned', EXTRACTED: 'Extracted' };

const victims = new Map(); // nodeId -> victim
const markers = new Map(); // nodeId -> Leaflet marker
let map = null;
let pollTimer = null;
let fittedOnce = false;

function apiKey() { return localStorage.getItem(KEY_STORAGE); }

async function api(path, options = {}) {
  const res = await fetch(path, {
    ...options,
    headers: { 'X-Api-Key': apiKey(), 'Content-Type': 'application/json', ...(options.headers || {}) },
  });
  if (res.status === 401) { askForKey(); throw new Error('unauthorized'); }
  return res;
}

function askForKey() {
  localStorage.removeItem(KEY_STORAGE);
  document.getElementById('key-form').hidden = false;
}

document.getElementById('key-form').addEventListener('submit', (e) => {
  e.preventDefault();
  localStorage.setItem(KEY_STORAGE, document.getElementById('key-input').value.trim());
  document.getElementById('key-form').hidden = true;
  start();
});

// ---------------------------------------------------------------- data

async function loadAll() {
  const res = await api('/api/victims');
  const list = await res.json();
  victims.clear();
  list.forEach((v) => victims.set(v.nodeId, v));
  render();
}

function upsert(v) {
  victims.set(v.nodeId, v);
  render();
}

async function setStatus(nodeId, status) {
  const res = await api(`/api/victims/${nodeId}`, { method: 'PATCH', body: JSON.stringify({ status }) });
  if (res.ok) upsert(await res.json());
}

// ---------------------------------------------------------------- live updates

function connectStream() {
  const source = new EventSource(`/api/stream?key=${encodeURIComponent(apiKey())}`);
  source.onopen = () => {
    setLive('on', 'live');
    stopPolling();
    loadAll().catch(() => {});
  };
  source.addEventListener('victim', (e) => upsert(JSON.parse(e.data)));
  source.onerror = () => {
    setLive('poll', 'polling');
    startPolling(); // poll until the stream is back
    if (source.readyState === EventSource.CLOSED) { // the browser gave up (e.g. HQ restarted): reopen ourselves
      setTimeout(connectStream, POLL_MS);
    }
  };
}

function startPolling() {
  if (pollTimer) return;
  pollTimer = setInterval(() => loadAll().then(() => setLive('poll', 'polling')).catch(() => setLive('off', 'offline')), POLL_MS);
}

function stopPolling() {
  clearInterval(pollTimer);
  pollTimer = null;
}

function setLive(cls, text) {
  const el = document.getElementById('live');
  el.className = `live ${cls}`;
  el.textContent = text;
}

// ---------------------------------------------------------------- rendering

function sorted() {
  return [...victims.values()].sort((a, b) => b.priority - a.priority || a.createdAt - b.createdAt);
}

function shortId(nodeId) { return nodeId.slice(0, 4).toUpperCase(); }

function minutesSince(createdAt) { return Math.max(0, Math.floor((Date.now() / 1000 - createdAt) / 60)); }

function describe(v) {
  const parts = [];
  if (v.lat === null || v.lon === null) parts.push('no position (victim or rescuer phone has no location fix)');
  if (v.floor !== null && v.floor !== undefined) parts.push(`floor ${v.floor}`);
  if (v.dhDm) parts.push(`fell ${(-v.dhDm / 10).toFixed(1)} m`);
  parts.push(`${minutesSince(v.createdAt)} min since SOS`);
  parts.push(`battery ${v.battery}%`);
  parts.push(v.mode.replace('_', ' ').toLowerCase());
  if (v.lastRssi !== null && v.lastRssi !== undefined) parts.push(`${v.lastRssi} dBm`);
  return parts.join(' · ');
}

function el(tag, cls, text) {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  if (text !== undefined) e.textContent = text;
  return e;
}

function render() {
  const list = document.getElementById('list');
  list.replaceChildren(...sorted().map(card));
  document.getElementById('empty').hidden = victims.size > 0;
  const counts = { DETECTED: 0, TEAM_ASSIGNED: 0, EXTRACTED: 0 };
  victims.forEach((v) => counts[v.status]++);
  document.getElementById('counts').textContent =
    `${counts.DETECTED} detected · ${counts.TEAM_ASSIGNED} team assigned · ${counts.EXTRACTED} extracted`;
  renderMap();
}

function card(v) {
  const li = el('li', `victim ${v.status}`);
  const top = el('div', 'top');
  top.append(el('span', 'id', shortId(v.nodeId)), el('span', 'score', `score ${v.priority}`),
    el('span', 'status', STATUS_LABEL[v.status]));
  top.querySelector('.status').style.color = STATUS_COLOR[v.status];

  const tags = el('div', 'tags');
  v.tags.forEach((t) => tags.append(el('span', 'tag', t.replace('_', ' '))));

  const actions = el('div', 'actions');
  const assign = el('button', 'assign', 'Assign team');
  assign.disabled = v.status !== 'DETECTED';
  assign.onclick = () => setStatus(v.nodeId, 'TEAM_ASSIGNED');
  const extract = el('button', 'extract', 'Extracted');
  extract.disabled = v.status === 'EXTRACTED';
  extract.onclick = () => setStatus(v.nodeId, 'EXTRACTED');
  const show = el('button', 'show', 'Show on map');
  show.disabled = !map || v.lat === null || v.lon === null;
  show.title = show.disabled ? 'No position: the victim phone or the rescuer phone had no location fix' : '';
  show.onclick = () => focusOnMap(v.nodeId);
  actions.append(show, assign, extract);

  li.append(top, tags, el('div', 'meta', describe(v)), actions);
  li.onclick = (e) => { if (e.target.tagName !== 'BUTTON') focusOnMap(v.nodeId); };
  return li;
}

// ---------------------------------------------------------------- map

function initMap() {
  if (typeof L === 'undefined') {
    document.getElementById('map-offline').hidden = false;
    return;
  }
  map = L.map('map').setView([52.2297, 21.0122], 15);
  L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
    maxZoom: 19,
    attribution: '&copy; OpenStreetMap contributors',
  }).addTo(map);
}

function popup(v) {
  const div = el('div');
  div.append(el('b', null, shortId(v.nodeId)), el('div', null, v.tags.join(', ') || 'no tags'),
    el('div', null, describe(v)));
  return div;
}

function renderMap() {
  if (!map) return;
  const located = sorted().filter((v) => v.lat !== null && v.lon !== null);
  markers.forEach((m, id) => { if (!victims.has(id)) { m.remove(); markers.delete(id); } });
  located.forEach((v) => {
    const style = {
      radius: 8 + Math.min(v.priority, 40) / 2,
      color: '#000',
      weight: 2,
      fillColor: STATUS_COLOR[v.status],
      fillOpacity: 0.9,
    };
    let m = markers.get(v.nodeId);
    if (!m) {
      m = L.circleMarker([v.lat, v.lon], style).addTo(map);
      markers.set(v.nodeId, m);
    }
    m.setLatLng([v.lat, v.lon]).setStyle(style).setRadius(style.radius).bindPopup(popup(v));
  });
  if (!fittedOnce && located.length) {
    map.fitBounds(L.latLngBounds(located.map((v) => [v.lat, v.lon])).pad(0.5), { maxZoom: 18 });
    fittedOnce = true;
  }
}

function focusOnMap(nodeId) {
  const m = markers.get(nodeId);
  if (map && m) { map.setView(m.getLatLng(), Math.max(map.getZoom(), 17)); m.openPopup(); }
}

// ---------------------------------------------------------------- start

function start() {
  loadAll().then(connectStream).catch((e) => {
    if (e.message === 'unauthorized') return; // the key form is shown again
    setLive('off', 'offline');
    setTimeout(start, POLL_MS); // HQ not reachable yet (e.g. still starting): try again
  });
}

initMap();
setInterval(render, 60_000); // keep "min since SOS" and priorities fresh
if (apiKey()) start(); else askForKey();
