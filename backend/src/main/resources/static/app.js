// RubbleMesh HQ dashboard (SPEC §14). Plain JS, no build step.
// Live updates over SSE; falls back to polling GET /api/victims, /api/links and /api/rescuers every 5 s while SSE is down.
'use strict';

const KEY_STORAGE = 'rm.apiKey';
const POLL_MS = 5000;
const STATUS_COLOR = { DETECTED: '#e53935', TEAM_ASSIGNED: '#f9a825', EXTRACTED: '#43a047' };
const STATUS_LABEL = { DETECTED: 'Detected', TEAM_ASSIGNED: 'Team assigned', EXTRACTED: 'Extracted' };

const STALE_LINK_S = 600;
const RESCUER_COLOR = '#1e88e5';
const STALE_RESCUER_S = 1800; // a fix older than 30 min is drawn faded: the team has probably moved on
const SHOW_RESCUERS_STORAGE = 'rm.showRescuers';

const victims = new Map(); // nodeId -> victim
const links = new Map(); // "from>to" -> link (directed, as reported)
const layout = new Map(); // nodeId -> {x, y}: kept between renders so the graph does not jump
let view = 'map';
const markers = new Map(); // nodeId -> Leaflet marker
const rescuers = new Map(); // rescuerId -> {rescuerId, lat, lon, accuracyM, updatedAt}
const rescuerMarkers = new Map(); // rescuerId -> {dot, area}: blue dot plus GPS accuracy circle
let rescuerLayer = null; // Leaflet layer group, on the map only while the toggle is on
let showRescuers = localStorage.getItem(SHOW_RESCUERS_STORAGE) !== 'off';
let map = null;
let pollTimer = null;
let stream = null;
let reconnectTimer = null;
let startTimer = null;
let fittedOnce = false;
let graphFrame = null;

function apiKey() { return localStorage.getItem(KEY_STORAGE); }

async function api(path, options = {}) {
  const res = await fetch(path, {
    ...options,
    headers: { 'X-Api-Key': apiKey(), 'Content-Type': 'application/json', ...(options.headers || {}) },
  });
  if (res.status === 401) { askForKey(); throw new Error('unauthorized'); }
  if (!res.ok) throw new Error(`http ${res.status}`);
  return res;
}

function stopLive() {
  stopPolling();
  clearTimeout(reconnectTimer);
  reconnectTimer = null;
  clearTimeout(startTimer);
  startTimer = null;
  if (stream) { stream.close(); stream = null; }
}

function askForKey() {
  stopLive();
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
  const [victimRes, linkRes, rescuerRes] = await Promise.all([api('/api/victims'), api('/api/links'), api('/api/rescuers')]);
  const [victimList, linkList, rescuerList] = await Promise.all([victimRes.json(), linkRes.json(), rescuerRes.json()]);
  // A live event may have arrived while these requests were in flight: never replace it with an older copy.
  replaceKeepingNewer(victims, victimList, (v) => v.nodeId, (v) => v.updatedAt);
  replaceKeepingNewer(links, linkList, (l) => `${l.from}>${l.to}`, (l) => l.observedAt);
  replaceKeepingNewer(rescuers, rescuerList, (r) => r.rescuerId, (r) => r.updatedAt);
  render();
}

/** Replaces [map] with [list], except entries the map already holds in a strictly newer version. */
function replaceKeepingNewer(map, list, keyOf, timeOf) {
  const previous = new Map(map);
  map.clear();
  list.forEach((item) => {
    const key = keyOf(item);
    const known = previous.get(key);
    map.set(key, known && timeOf(known) > timeOf(item) ? known : item);
  });
}

function upsertRescuer(r) {
  rescuers.set(r.rescuerId, r);
  renderRescuers();
}

function upsertLink(l) {
  links.set(`${l.from}>${l.to}`, l);
  scheduleGraphRender();
}

function scheduleGraphRender() {
  if (view !== 'mesh' || graphFrame !== null) return;
  graphFrame = requestAnimationFrame(() => {
    graphFrame = null;
    renderGraph();
  });
}

function upsert(v) {
  victims.set(v.nodeId, v);
  render();
}

async function setStatus(nodeId, status) {
  try {
    const res = await api(`/api/victims/${nodeId}`, { method: 'PATCH', body: JSON.stringify({ status }) });
    if (res.ok) upsert(await res.json());
  } catch (e) {
    if (e.message !== 'unauthorized') loadAll().catch(() => {});
  }
}

// ---------------------------------------------------------------- live updates

function connectStream() {
  if (!apiKey()) return;
  clearTimeout(reconnectTimer);
  reconnectTimer = null;
  if (stream) { stream.close(); stream = null; }
  const source = new EventSource(`/api/stream?key=${encodeURIComponent(apiKey())}`);
  stream = source;
  source.onopen = () => {
    setLive('on', 'live');
    stopPolling();
    loadAll().catch(() => {});
  };
  source.addEventListener('victim', (e) => upsert(JSON.parse(e.data)));
  source.addEventListener('link', (e) => upsertLink(JSON.parse(e.data)));
  source.addEventListener('rescuer', (e) => upsertRescuer(JSON.parse(e.data)));
  source.onerror = () => {
    if (stream !== source) return;
    if (!apiKey()) { stopLive(); return; }
    setLive('poll', 'polling');
    startPolling(); // poll until the stream is back
    if (source.readyState === EventSource.CLOSED) { // the browser gave up (e.g. HQ restarted): reopen ourselves
      stream = null;
      reconnectTimer = setTimeout(connectStream, POLL_MS);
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

function livePriority(v) {
  if (!v.createdAt) return 0;
  const hours = Math.max(0, Math.min(72, Math.floor((Date.now() / 1000 - v.createdAt) / 3600)));
  return v.basePriority + hours + (v.battery < 20 ? 2 : 0);
}

function sorted() {
  return [...victims.values()].sort(
    (a, b) => (a.createdAt === 0) - (b.createdAt === 0) || livePriority(b) - livePriority(a) || a.createdAt - b.createdAt,
  );
}

function shortId(nodeId) { return nodeId.slice(0, 4).toUpperCase(); }

function minutesSince(createdAt) { return Math.max(0, Math.floor((Date.now() / 1000 - createdAt) / 60)); }

function describe(v) {
  const parts = [];
  if (v.lat === null || v.lon === null) parts.push('no position (victim or rescuer phone has no location fix)');
  if (v.floor !== null && v.floor !== undefined) parts.push(`floor ${v.floor}`);
  if (v.dhDm) parts.push(v.dhDm < 0 ? `fell ${(-v.dhDm / 10).toFixed(1)} m` : `rose ${(v.dhDm / 10).toFixed(1)} m`);
  if (v.createdAt > 0) parts.push(`${minutesSince(v.createdAt)} min since SOS`);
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
  renderRescuers();
  renderGraph();
}

function card(v) {
  const li = el('li', `victim ${v.status}`);
  const top = el('div', 'top');
  top.append(el('span', 'id', shortId(v.nodeId)), el('span', 'score', `score ${livePriority(v)}`),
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
  rescuerLayer = L.layerGroup();
  if (showRescuers) rescuerLayer.addTo(map);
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
  const locatedIds = new Set(located.map((v) => v.nodeId));
  markers.forEach((m, id) => { if (!locatedIds.has(id)) { m.remove(); markers.delete(id); } });
  located.forEach((v) => {
    const style = {
      radius: 8 + Math.min(livePriority(v), 40) / 2,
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
  fitOnce();
}

/** Frames the first points that arrive (victims, plus rescuers while shown); later updates keep the user's view. */
function fitOnce() {
  if (fittedOnce || view !== 'map') return;
  const points = sorted().filter((v) => v.lat !== null && v.lon !== null).map((v) => [v.lat, v.lon]);
  if (showRescuers) rescuers.forEach((r) => points.push([r.lat, r.lon]));
  if (!points.length) return;
  map.fitBounds(L.latLngBounds(points).pad(0.5), { maxZoom: 18 });
  fittedOnce = true;
}

// ---------------------------------------------------------------- rescuers on the map
// Blue dots: each rescuer phone's own GPS fix, sent with every Sync (SPEC §13.1 rescuer). Toggle hides them.

function rescuerPopup(r) {
  const ageMin = minutesSince(r.updatedAt);
  const div = el('div');
  div.append(el('b', null, `Rescuer ${shortId(r.rescuerId)}`),
    el('div', null, [r.accuracyM ? `±${r.accuracyM} m` : 'accuracy unknown', `synced ${ageMin} min ago`].join(' · ')));
  return div;
}

function renderRescuers() {
  document.getElementById('rescuer-count').textContent = rescuers.size ? `· ${rescuers.size}` : '';
  if (!map) return;
  const now = Date.now() / 1000;
  rescuers.forEach((r) => {
    const opacity = now - r.updatedAt > STALE_RESCUER_S ? 0.4 : 1;
    let m = rescuerMarkers.get(r.rescuerId);
    if (!m) {
      m = {
        area: L.circle([r.lat, r.lon], { radius: 1, color: RESCUER_COLOR, weight: 1, fillOpacity: 0.12, interactive: false }),
        dot: L.circleMarker([r.lat, r.lon], { radius: 9, color: '#fff', weight: 3, fillColor: RESCUER_COLOR, fillOpacity: 1 })
          .bindTooltip(shortId(r.rescuerId), { permanent: true, direction: 'right', offset: [10, 0], className: 'rescuer-label' }),
      };
      m.area.addTo(rescuerLayer);
      m.dot.addTo(rescuerLayer);
      rescuerMarkers.set(r.rescuerId, m);
    }
    m.area.setLatLng([r.lat, r.lon]).setRadius(r.accuracyM || 0).setStyle({ opacity: opacity * 0.6, fillOpacity: opacity * 0.12 });
    m.dot.setLatLng([r.lat, r.lon]).setStyle({ opacity, fillOpacity: opacity }).bindPopup(rescuerPopup(r));
  });
  fitOnce();
}

function setShowRescuers(on) {
  showRescuers = on;
  localStorage.setItem(SHOW_RESCUERS_STORAGE, on ? 'on' : 'off');
  document.getElementById('toggle-rescuers').setAttribute('aria-pressed', String(on));
  if (!rescuerLayer) return;
  if (on) { rescuerLayer.addTo(map); fitOnce(); } else rescuerLayer.remove();
}

document.getElementById('toggle-rescuers').onclick = () => setShowRescuers(!showRescuers);

function focusOnMap(nodeId) {
  const m = markers.get(nodeId);
  if (!map || !m) return;
  if (view !== 'map') showView('map');
  map.setView(m.getLatLng(), Math.max(map.getZoom(), 17));
  m.openPopup();
}

// ---------------------------------------------------------------- mesh graph (SPEC §14)
// Who hears whom over BLE: every node reports its strongest neighbours in its signed record, the rescuer phone adds
// what it hears itself. Force layout: a stronger signal pulls two phones closer together.

const SVG_NS = 'http://www.w3.org/2000/svg';

function svg(tag, attrs, text) {
  const e = document.createElementNS(SVG_NS, tag);
  Object.entries(attrs).forEach(([k, v]) => e.setAttribute(k, v));
  if (text !== undefined) e.textContent = text;
  return e;
}

/** Merges both directions of a pair into one undirected edge: best RSSI, newest observation. */
function edges() {
  const pairs = new Map();
  links.forEach((l) => {
    const key = l.from < l.to ? `${l.from}|${l.to}` : `${l.to}|${l.from}`;
    const e = pairs.get(key);
    if (!e) pairs.set(key, { a: l.from, b: l.to, rssi: l.rssi, observedAt: l.observedAt });
    else { e.rssi = Math.max(e.rssi, l.rssi); e.observedAt = Math.max(e.observedAt, l.observedAt); }
  });
  return [...pairs.values()];
}

/** Node kind: a victim known to HQ, a rescuer (reported RESCUER links), or a relay. */
function graphNodes(edgeList) {
  const kinds = new Map();
  links.forEach((l) => {
    if (!kinds.has(l.from) || l.fromMode === 'RESCUER') kinds.set(l.from, l.fromMode === 'RESCUER' ? 'rescuer' : 'relay');
    if (!kinds.has(l.to)) kinds.set(l.to, 'relay');
  });
  edgeList.forEach((e) => { [e.a, e.b].forEach((id) => { if (!kinds.has(id)) kinds.set(id, 'relay'); }); });
  victims.forEach((v, id) => { if (kinds.has(id)) kinds.set(id, 'victim'); });
  return kinds;
}

/** -50 dBm → 90 px apart, -95 dBm → 300 px apart. */
function restLength(rssi) { return Math.max(90, Math.min(300, 90 + (-50 - rssi) * 4.7)); }

function seed(id) {
  let h = 0;
  for (const c of id) h = (h * 31 + c.charCodeAt(0)) >>> 0;
  return { x: (h % 400) - 200, y: ((h >>> 9) % 400) - 200 };
}

function relax(ids, edgeList) {
  ids.forEach((id) => { if (!layout.has(id)) layout.set(id, seed(id)); });
  for (let step = 0; step < 300; step++) {
    const force = new Map(ids.map((id) => [id, { x: 0, y: 0 }]));
    for (let i = 0; i < ids.length; i++) {
      for (let j = i + 1; j < ids.length; j++) {
        const p = layout.get(ids[i]); const q = layout.get(ids[j]);
        const dx = p.x - q.x; const dy = p.y - q.y;
        const d2 = Math.max(dx * dx + dy * dy, 100);
        const f = 20000 / d2; const d = Math.sqrt(d2);
        force.get(ids[i]).x += f * dx / d; force.get(ids[i]).y += f * dy / d;
        force.get(ids[j]).x -= f * dx / d; force.get(ids[j]).y -= f * dy / d;
      }
    }
    edgeList.forEach((e) => {
      const p = layout.get(e.a); const q = layout.get(e.b);
      const dx = q.x - p.x; const dy = q.y - p.y; const d = Math.max(Math.hypot(dx, dy), 1);
      const f = 0.05 * (d - restLength(e.rssi));
      force.get(e.a).x += f * dx / d; force.get(e.a).y += f * dy / d;
      force.get(e.b).x -= f * dx / d; force.get(e.b).y -= f * dy / d;
    });
    ids.forEach((id) => {
      const p = layout.get(id); const f = force.get(id);
      p.x += Math.max(-10, Math.min(10, f.x - 0.01 * p.x));
      p.y += Math.max(-10, Math.min(10, f.y - 0.01 * p.y));
    });
  }
}

function nodeColor(kind, id) {
  if (kind === 'victim') return STATUS_COLOR[victims.get(id).status];
  return kind === 'rescuer' ? '#1e88e5' : '#757575';
}

function renderGraph() {
  if (view !== 'mesh') return;
  const root = document.getElementById('graph');
  const edgeList = edges();
  const kinds = graphNodes(edgeList);
  const ids = [...kinds.keys()].sort();
  document.getElementById('mesh-empty').hidden = ids.length > 0;
  relax(ids, edgeList);

  const now = Date.now() / 1000;
  const children = [];
  edgeList.forEach((e) => {
    const p = layout.get(e.a); const q = layout.get(e.b);
    const stale = now - e.observedAt > STALE_LINK_S;
    const width = Math.max(1.5, Math.min(7, (e.rssi + 100) / 7));
    children.push(svg('line', { class: `edge${stale ? ' stale' : ''}`, x1: p.x, y1: p.y, x2: q.x, y2: q.y, 'stroke-width': width }));
    children.push(svg('text', { class: 'edge-label', x: (p.x + q.x) / 2, y: (p.y + q.y) / 2 - 6 }, `${e.rssi}`));
  });
  ids.forEach((id) => {
    const p = layout.get(id); const kind = kinds.get(id);
    const shape = kind === 'rescuer'
      ? svg('rect', { class: 'node', x: p.x - 20, y: p.y - 20, width: 40, height: 40, rx: 6, fill: nodeColor(kind, id) })
      : svg('circle', { class: 'node', cx: p.x, cy: p.y, r: kind === 'victim' ? 24 : 20, fill: nodeColor(kind, id) });
    const label = kind === 'victim' ? `${kind} · score ${livePriority(victims.get(id))}` : kind;
    shape.append(svg('title', {}, `${shortId(id)} · ${label}`));
    children.push(shape, svg('text', { class: 'node-label', x: p.x, y: p.y }, shortId(id)));
  });
  root.replaceChildren(...children);

  if (ids.length) {
    const xs = ids.map((id) => layout.get(id).x); const ys = ids.map((id) => layout.get(id).y);
    const pad = 60;
    const minX = Math.min(...xs) - pad; const minY = Math.min(...ys) - pad;
    root.setAttribute('viewBox', `${minX} ${minY} ${Math.max(...xs) + pad - minX} ${Math.max(...ys) + pad - minY}`);
  }
}

function showView(next) {
  view = next;
  document.getElementById('view-map').classList.toggle('active', next === 'map');
  document.getElementById('view-mesh').classList.toggle('active', next === 'mesh');
  document.getElementById('map').hidden = next !== 'map';
  document.getElementById('mesh').hidden = next !== 'mesh';
  document.getElementById('map-tools').hidden = next !== 'map';
  if (next === 'map' && map) { map.invalidateSize(); fitOnce(); }
  renderGraph();
}

document.getElementById('view-map').onclick = () => showView('map');
document.getElementById('view-mesh').onclick = () => showView('mesh');

// ---------------------------------------------------------------- start

function start() {
  clearTimeout(startTimer);
  startTimer = null;
  loadAll().then(connectStream).catch((e) => {
    if (e.message === 'unauthorized') return; // the key form is shown again
    setLive('off', 'offline');
    startTimer = setTimeout(start, POLL_MS); // HQ not reachable yet (e.g. still starting): try again
  });
}

initMap();
setShowRescuers(showRescuers);
setInterval(render, 60_000); // keep "min since SOS" and priorities fresh
if (apiKey()) start(); else askForKey();
