// RubbleMesh HQ dashboard (SPEC §14). Plain JS, no build step.
// Live updates over SSE; falls back to polling GET /api/victims, /api/links and /api/rescuers every 5 s while SSE is down.
'use strict';

const KEY_STORAGE = 'rm.apiKey';
const POLL_MS = 5000;
const STATUS_COLOR = { DETECTED: '#e53935', TEAM_ASSIGNED: '#f9a825', EXTRACTED: '#43a047' };
const STATUS_LABEL = { DETECTED: 'Detected', TEAM_ASSIGNED: 'Team assigned', EXTRACTED: 'Extracted' };

const STALE_LINK_S = 600; // a node not heard of for 10 min drops out of the live mesh
const RESCUER_LINK_S = 180; // a rescuer phone reports what it heard in the last 2 min, plus sync slack
const RESCUER_COLOR = '#1e88e5';
const STALE_RESCUER_S = 1800; // a fix older than 30 min is drawn faded: the team has probably moved on
const SHOW_RESCUERS_STORAGE = 'rm.showRescuers';
const STATUS_FILTER_STORAGE = 'rm.statusFilter';
const PROFILE_RETRY_MS = 10_000;

const victims = new Map(); // nodeId -> victim
const links = new Map(); // "from>to" -> link (directed, as reported)
const layout = new Map(); // nodeId -> {x, y}: kept between renders so the graph does not jump
let view = 'map';
const markers = new Map(); // nodeId -> Leaflet marker
const rescuers = new Map(); // rescuerId -> {rescuerId, lat, lon, accuracyM, updatedAt}
const rescuerMarkers = new Map(); // rescuerId -> {dot, area}: blue dot plus GPS accuracy circle
let rescuerLayer = null; // Leaflet layer group, on the map only while the toggle is on
let showRescuers = localStorage.getItem(SHOW_RESCUERS_STORAGE) !== 'off';
const profileCache = new Map(); // nodeId -> { version, value, promise }: decrypted profiles, memory only
let shownStatuses = readStatusFilter(); // side list only: the map and the mesh graph always show everyone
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
  const shown = sorted().filter((v) => shownStatuses.has(v.status));
  document.getElementById('list').replaceChildren(...shown.map(card));
  document.getElementById('empty').hidden = victims.size > 0;
  document.getElementById('filtered-out').hidden = victims.size === 0 || shown.length > 0;
  const counts = { DETECTED: 0, TEAM_ASSIGNED: 0, EXTRACTED: 0 };
  victims.forEach((v) => counts[v.status]++);
  document.getElementById('counts').textContent =
    `${counts.DETECTED} detected · ${counts.TEAM_ASSIGNED} team assigned · ${counts.EXTRACTED} extracted`;
  renderStatusFilter(counts);
  renderMap();
  renderRescuers();
  renderGraph();
  renderPeople();
}

// ---------------------------------------------------------------- status filter (side list)

/** Statuses shown in the side list, kept in localStorage; all of them by default. */
function readStatusFilter() {
  try {
    const saved = JSON.parse(localStorage.getItem(STATUS_FILTER_STORAGE));
    if (Array.isArray(saved)) return new Set(saved.filter((s) => s in STATUS_LABEL));
  } catch { /* unreadable: fall back to everything */ }
  return new Set(Object.keys(STATUS_LABEL));
}

function toggleStatus(status) {
  if (shownStatuses.has(status)) shownStatuses.delete(status); else shownStatuses.add(status);
  localStorage.setItem(STATUS_FILTER_STORAGE, JSON.stringify([...shownStatuses]));
  render();
}

function renderStatusFilter(counts) {
  document.querySelectorAll('#status-filter .chip').forEach((chip) => {
    const status = chip.dataset.status;
    chip.textContent = `${STATUS_LABEL[status]} ${counts[status]}`;
    chip.style.setProperty('--chip', STATUS_COLOR[status]);
    chip.setAttribute('aria-pressed', String(shownStatuses.has(status)));
  });
}

document.querySelectorAll('#status-filter .chip').forEach((chip) => {
  chip.onclick = () => toggleStatus(chip.dataset.status);
});
renderStatusFilter({ DETECTED: 0, TEAM_ASSIGNED: 0, EXTRACTED: 0 }); // labels before the first load

function card(v) {
  const li = el('li', `victim ${v.status}`);
  const top = el('div', 'top');
  top.append(el('span', 'id', shortId(v.nodeId)), el('span', 'score', `score ${livePriority(v)}`),
    el('span', 'status', STATUS_LABEL[v.status]));
  top.querySelector('.status').style.color = STATUS_COLOR[v.status];

  const tags = el('div', 'tags');
  v.tags.forEach((t) => tags.append(el('span', 'tag', t.replace('_', ' '))));

  li.append(top, tags, el('div', 'meta', describe(v)), cardActions(v, true));
  li.onclick = (e) => { if (e.target.tagName !== 'BUTTON') focusOnMap(v.nodeId); };
  return li;
}

/** Show on map, (Profile,) Assign team, Extracted: shared by the side list and the People tab. */
function cardActions(v, withProfile) {
  const actions = el('div', 'actions');
  const show = el('button', 'show', 'Show on map');
  show.disabled = !map || v.lat === null || v.lon === null;
  show.title = show.disabled ? 'No position: the victim phone or the rescuer phone had no location fix' : '';
  show.onclick = () => focusOnMap(v.nodeId);
  actions.append(show);
  if (withProfile) {
    const profile = el('button', 'profile', 'Profile');
    profile.title = 'Decrypt the profile in this browser with the rescuer key';
    profile.onclick = () => showProfile(v.nodeId);
    actions.append(profile);
  }
  const assign = el('button', 'assign', 'Assign team');
  assign.disabled = v.status !== 'DETECTED';
  assign.onclick = () => setStatus(v.nodeId, 'TEAM_ASSIGNED');
  const extract = el('button', 'extract', 'Extracted');
  extract.disabled = v.status === 'EXTRACTED';
  extract.onclick = () => setStatus(v.nodeId, 'EXTRACTED');
  actions.append(assign, extract);
  return actions;
}

// ---------------------------------------------------------------- victim profile (SPEC §14)
// HQ serves only the HPKE ciphertext; profile.js opens it here with the rescuer key held in this tab's memory.

function chooseKeyFile() {
  if (!RmProfile.hasKey()) { document.getElementById('key-file').click(); return; }
  if (!confirm('Forget the rescuer key? Profiles will be hidden until it is loaded again.')) return;
  RmProfile.forget();
  keyChanged();
}

async function loadKeyFile(file) {
  try {
    await RmProfile.loadBundle(await file.text());
  } catch (e) {
    alert(`Not a usable rescuer key bundle: ${e.message}`);
  }
  keyChanged();
}

/** A new or forgotten key: decrypted profiles no longer apply. */
function keyChanged() {
  profileCache.clear();
  const button = document.getElementById('key-load');
  button.classList.toggle('loaded', RmProfile.hasKey());
  button.textContent = RmProfile.hasKey() ? 'Rescuer key loaded' : 'Load rescuer key';
  button.title = RmProfile.hasKey()
    ? 'Click to forget the key'
    : "Open keys/private/rescuer_bundle.json to read victim profiles. The key stays in this tab's memory and is never uploaded.";
  renderPeople();
}

/** Fetches and decrypts one profile: `{ profile }`, or `{ message }` (with `retry` when it may work later). */
async function fetchProfile(nodeId) {
  try {
    const res = await fetch(`/api/victims/${nodeId}/profile`, { headers: { 'X-Api-Key': apiKey() } });
    if (res.status === 404) return { message: 'No profile uploaded yet (empty profile, or an older rescuer app).', retry: true };
    if (!res.ok) throw new Error(`http ${res.status}`);
    return { profile: await RmProfile.decrypt(nodeId, (await res.json()).ciphertext) };
  } catch (e) {
    if (e.name === 'OperationError') return { message: 'This key cannot open the profile (another key bundle?).' };
    return { message: `Error: ${e.message}`, retry: true };
  }
}

/**
 * One fetch per record version: renders run on every live update, so they read `value` synchronously and only a new
 * version goes to HQ again. A missing profile or an error is asked again at most every PROFILE_RETRY_MS. In memory
 * only; cleared when the key changes.
 */
function cachedProfile(v) {
  const hit = profileCache.get(v.nodeId);
  if (hit && hit.version === v.recordVersion && !(hit.retryAt && Date.now() >= hit.retryAt)) return hit;
  const entry = { version: v.recordVersion, value: hit && hit.version === v.recordVersion ? hit.value : null };
  entry.promise = fetchProfile(v.nodeId).then((result) => {
    if (profileCache.get(v.nodeId) !== entry) return result; // key changed meanwhile
    entry.value = result;
    if (result.retry) entry.retryAt = Date.now() + PROFILE_RETRY_MS;
    renderPeople();
    return result;
  });
  profileCache.set(v.nodeId, entry);
  return entry;
}

function resultRows(result) { return result.profile ? profileRows(result.profile) : [['', result.message]]; }

async function showProfile(nodeId) {
  if (!RmProfile.hasKey()) { document.getElementById('key-file').click(); return; }
  const v = victims.get(nodeId);
  openProfileDialog(nodeId, resultRows(v ? await cachedProfile(v).promise : await fetchProfile(nodeId)));
}

function profileRows(p) {
  const rows = [['Name', p.displayName || '—']];
  if (p.birthYear) rows.push(['Born', `${p.birthYear} (age ~${new Date().getFullYear() - p.birthYear})`]);
  rows.push(['Household', `${p.adults} adult(s), ${p.children} child(ren)`]);
  if (p.medical.length) rows.push(['Medical', p.medical.join(', ')]);
  if (p.medicalNotes) rows.push(['Notes', p.medicalNotes]);
  if (p.homeFloor !== null) rows.push(['Home floor', `${p.homeFloor}`]);
  if (p.home) rows.push(['Home', `${p.home.lat.toFixed(5)}, ${p.home.lon.toFixed(5)}`]);
  if (p.emergencyContact) rows.push(['Contact', p.emergencyContact]);
  return rows;
}

function factList(rows) {
  const dl = el('dl', 'facts');
  dl.append(...rows.flatMap(([k, v]) => [el('dt', '', k), el('dd', '', v)]));
  return dl;
}

// ---------------------------------------------------------------- people tab
// Every victim as a card with the decrypted profile inline (when the key is loaded). Same status filter as the list.

function renderPeople() {
  if (view !== 'people') return;
  const shown = sorted().filter((v) => shownStatuses.has(v.status));
  document.getElementById('people-hint').hidden = RmProfile.hasKey();
  document.getElementById('people-empty').hidden = shown.length > 0;
  document.getElementById('people-list').replaceChildren(...shown.map(personCard));
}

/** Text nodes only: profile fields are free text typed by the owner. */
function personCard(v) {
  const li = el('li', `person ${v.status}`);
  const top = el('div', 'top');
  const name = el('span', 'name', '');
  const status = el('span', 'status', STATUS_LABEL[v.status]);
  status.style.color = STATUS_COLOR[v.status];
  top.append(el('span', 'id', shortId(v.nodeId)), name, el('span', 'score', `score ${livePriority(v)}`), status);
  const tags = el('div', 'tags');
  v.tags.forEach((t) => tags.append(el('span', 'tag', t.replace('_', ' '))));
  li.append(top, tags);
  if (RmProfile.hasKey()) {
    const result = cachedProfile(v).value;
    if (!result) li.append(el('p', 'person-note', 'Decrypting…'));
    else if (!result.profile) li.append(el('p', 'person-note', result.message));
    else {
      name.textContent = result.profile.displayName;
      li.append(factList(profileRows(result.profile).slice(1))); // the name is already in the header
    }
  }
  li.append(el('div', 'meta', describe(v)), cardActions(v, false));
  return li;
}

/** Text nodes only: profile fields are free text typed by the owner. */
function openProfileDialog(nodeId, rows) {
  document.getElementById('profile-title').textContent = `${shortId(nodeId)} · profile`;
  document.getElementById('profile-body').replaceChildren(...factList(rows).childNodes);
  document.getElementById('profile-dialog').showModal();
}

document.getElementById('key-load').onclick = chooseKeyFile;
document.getElementById('key-file').onchange = (e) => {
  const file = e.target.files[0];
  e.target.value = '';
  if (file) loadKeyFile(file);
};
document.getElementById('profile-close').onclick = () => document.getElementById('profile-dialog').close();
// Plaintext lives in the DOM only while the dialog is open.
document.getElementById('profile-dialog').onclose = () => document.getElementById('profile-body').replaceChildren();

// ---------------------------------------------------------------- AI analysis (SPEC §14)
// HQ sends Claude only what it already stores (score, tags, floor, position, battery, timing): never a profile.
// Advisory: the score-ordered list stays the source of priority.

let lastAi = null; // last result, kept while the page is open

async function loadAiInput() {
  try {
    const input = await (await api('/api/ai/input')).json();
    document.getElementById('ai-ready').textContent =
      `Data prepared: ${input.victims} victims, ${input.detected} waiting for a team · ${input.model} · ` +
      'HQ fields only, no profiles' + (input.apiKeyConfigured ? '' : ' · ANTHROPIC_API_KEY is not set on HQ');
    document.getElementById('ai-prompt').textContent = input.prompt;
    document.getElementById('ai-run').disabled = input.victims === 0;
  } catch (e) {
    document.getElementById('ai-ready').textContent = `HQ not reachable: ${e.message}`;
  }
  renderAi();
}

async function runAi() {
  const button = document.getElementById('ai-run');
  button.disabled = true;
  button.textContent = 'Analyzing…';
  setAiStatus('Claude is reading the situation… up to a minute.');
  try {
    const res = await fetch('/api/ai/analyze', { method: 'POST', headers: { 'X-Api-Key': apiKey() } });
    const body = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(body.error || `http ${res.status}`);
    lastAi = { ...body, at: Date.now() };
    setAiStatus(null);
  } catch (e) {
    setAiStatus(`Analysis failed: ${e.message}`);
  }
  button.disabled = false;
  button.textContent = lastAi ? 'Analyze again' : 'Analyze';
  renderAi();
}

function setAiStatus(text) {
  const status = document.getElementById('ai-status');
  status.hidden = !text;
  status.textContent = text || '';
}

/** A clickable short id with the victim's current status colour; opens it on the map. */
function victimChip(nodeId) {
  const v = victims.get(nodeId);
  const chip = el('button', 'vchip', shortId(nodeId));
  chip.type = 'button';
  if (v) chip.style.borderColor = STATUS_COLOR[v.status];
  chip.title = v ? `${STATUS_LABEL[v.status]} · score ${livePriority(v)} · show on map` : 'no longer at HQ';
  chip.onclick = () => focusOnMap(nodeId);
  return chip;
}

/** Model text may still carry full 12-hex ids: show them as the short ids used everywhere else. */
function shortIdsIn(text) {
  return (text || '').replace(/\b[0-9a-f]{12}\b/g, (id) => shortId(id));
}

const TAG_WORDS = /(CHILD|ELDERLY|CRITICAL_MEDICATION|PREGNANT|REDUCED_MOBILITY|HEARING_IMPAIRED)/g;

/** Model text as a paragraph, with profile tags shown as the same pills as on the victim cards. Text nodes only. */
function aiText(text, cls = '') {
  const p = el('p', cls);
  const source = shortIdsIn(text);
  let at = 0;
  for (const match of source.matchAll(TAG_WORDS)) {
    p.append(source.slice(at, match.index), el('span', 'tag inline', match[1].replace('_', ' ')));
    at = match.index + match[1].length;
  }
  p.append(source.slice(at));
  return p;
}

function aiCard(title, cls, items, empty) {
  const card = el('section', `ai-card ${cls}`);
  const head = el('h3', '', title);
  if (items.length) head.append(el('span', 'count', String(items.length)));
  card.append(head);
  if (!items.length) card.append(el('p', 'ai-none', empty));
  else { const list = el('ol', ''); list.append(...items); card.append(list); }
  return card;
}

function nextItem(n, i) {
  const li = el('li', 'ai-item');
  const body = el('div', 'body');
  body.append(victimChip(n.nodeId), aiText(n.reason));
  li.append(el('span', 'rank', String(i + 1)), body);
  return li;
}

function clusterItem(c) {
  const li = el('li', 'ai-item');
  const body = el('div', 'body');
  const chips = el('div', 'chips');
  chips.append(...c.nodeIds.map(victimChip));
  body.append(el('b', '', shortIdsIn(c.title)), chips, aiText(c.suggestion));
  li.append(body);
  return li;
}

const SEVERITY_ORDER = { high: 0, medium: 1, low: 2 };

function alertItem(al) {
  const severity = al.severity in SEVERITY_ORDER ? al.severity : 'low';
  const li = el('li', `ai-item alert ${severity}`);
  const body = el('div', 'body');
  if (al.nodeId) body.append(victimChip(al.nodeId));
  body.append(aiText(al.message));
  li.append(el('span', 'severity', severity.toUpperCase()), body);
  return li;
}

/** Text nodes only: the answer is model output. */
function renderAi() {
  const root = document.getElementById('ai-result');
  if (!lastAi) { root.replaceChildren(); return; }
  const a = lastAi.analysis;
  const alerts = [...a.alerts].sort((x, y) => (SEVERITY_ORDER[x.severity] ?? 3) - (SEVERITY_ORDER[y.severity] ?? 3));
  const summary = el('div', 'ai-summary');
  summary.append(el('span', 'label', 'Situation'), aiText(a.summary));
  const grid = el('div', 'ai-grid');
  grid.append(
    aiCard('Send a team next', 'next', a.nextRescues.map(nextItem), 'No victim waiting.'),
    aiCard('One team, several people', 'clusters', a.clusters.map(clusterItem), 'No groups found.'),
    aiCard('Check', 'alerts', alerts.map(alertItem), 'Nothing to check.'));
  root.replaceChildren(summary, grid);
}

document.getElementById('ai-run').onclick = runAi;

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

/** Newest record version (s) each node reported its neighbours in, and that record's mode. */
function latestReports() {
  const latest = new Map();
  links.forEach((l) => {
    const r = latest.get(l.from);
    if (!r || l.observedAt > r.at) latest.set(l.from, { at: l.observedAt, mode: l.fromMode });
  });
  return latest;
}

/**
 * HQ never deletes links, and a record link's observedAt is the record version, which changes only when the
 * neighbours do. So a record link is current while it is in its node's newest record; a rescuer's own sighting is
 * current for a few minutes.
 */
function isCurrent(l, latest, now) {
  if (l.fromMode === 'RESCUER') return now - l.observedAt <= RESCUER_LINK_S;
  return l.observedAt >= latest.get(l.from).at;
}

/** Merges both directions of a pair into one undirected edge: best RSSI, newest observation, current if either is. */
function edges(latest, now) {
  const pairs = new Map();
  links.forEach((l) => {
    const key = l.from < l.to ? `${l.from}|${l.to}` : `${l.to}|${l.from}`;
    const current = isCurrent(l, latest, now);
    const e = pairs.get(key);
    if (!e) pairs.set(key, { a: l.from, b: l.to, rssi: l.rssi, observedAt: l.observedAt, current });
    else {
      e.rssi = Math.max(e.rssi, l.rssi);
      e.observedAt = Math.max(e.observedAt, l.observedAt);
      e.current = e.current || current;
    }
  });
  return [...pairs.values()];
}

/** Last time HQ had news of a node: a current link touching it, a beacon sighting, or a rescuer GPS fix. */
function lastHeard(id, edgeList) {
  let at = Math.max(victims.get(id)?.observedAt ?? 0, rescuers.get(id)?.updatedAt ?? 0);
  edgeList.forEach((e) => { if (e.current && (e.a === id || e.b === id)) at = Math.max(at, e.observedAt); });
  return at;
}

/**
 * Live nodes: heard of in the last 10 min and still taking part. A BEACON_ONLY victim stays live: it no longer
 * gossips, but it is still waiting for rescue and still beaconing. Faded: IDLE (SOS cancelled, relay stopped) and
 * victims marked Extracted.
 */
function liveNodes(ids, edgeList, latest, now) {
  return new Set(ids.filter((id) => {
    const victim = victims.get(id);
    if (victim?.status === 'EXTRACTED') return false;
    const mode = victim?.mode ?? latest.get(id)?.mode ?? 'RELAY';
    return mode !== 'IDLE' && now - lastHeard(id, edgeList) <= STALE_LINK_S;
  }));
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

function edgeGroup(e, live) {
  const p = layout.get(e.a); const q = layout.get(e.b);
  const width = Math.max(1.5, Math.min(7, (e.rssi + 100) / 7));
  const g = svg('g', { class: live ? 'edge-group live' : 'edge-group faded' });
  g.append(
    svg('line', { class: 'edge', x1: p.x, y1: p.y, x2: q.x, y2: q.y, 'stroke-width': width }),
    svg('text', { class: 'edge-label', x: (p.x + q.x) / 2, y: (p.y + q.y) / 2 - 6 }, `${e.rssi}`));
  return g;
}

function nodeShape(kind, p, cls, fill) {
  return kind === 'rescuer'
    ? svg('rect', { class: cls, x: p.x - 20, y: p.y - 20, width: 40, height: 40, rx: 6, fill })
    : svg('circle', { class: cls, cx: p.x, cy: p.y, r: kind === 'victim' ? 24 : 20, fill });
}

function nodeGroup(id, kind, live) {
  const p = layout.get(id);
  const shape = nodeShape(kind, p, 'node', nodeColor(kind, id));
  const label = kind === 'victim' ? `${kind} · score ${livePriority(victims.get(id))}` : kind;
  shape.append(svg('title', {}, `${shortId(id)} · ${label}${live ? '' : ' · not in the live mesh'}`));
  const g = svg('g', { class: live ? 'node-group live' : 'node-group faded' });
  // Opaque backing: a faded node must hide the edges behind it, not let them show through.
  g.append(nodeShape(kind, p, 'node-bg', '#111'), shape, svg('text', { class: 'node-label', x: p.x, y: p.y }, shortId(id)));
  return g;
}

function renderGraph() {
  if (view !== 'mesh') return;
  const root = document.getElementById('graph');
  const now = Date.now() / 1000;
  const latest = latestReports();
  const edgeList = edges(latest, now);
  const kinds = graphNodes(edgeList);
  const ids = [...kinds.keys()].sort();
  document.getElementById('mesh-empty').hidden = ids.length > 0;
  relax(ids, edgeList);

  const live = liveNodes(ids, edgeList, latest, now);
  const isLiveEdge = (e) => e.current && live.has(e.a) && live.has(e.b);
  // Faded parts first, so the live mesh is drawn on top of them.
  const edgeOrder = [...edgeList].sort((x, y) => isLiveEdge(x) - isLiveEdge(y));
  const nodeOrder = [...ids].sort((x, y) => live.has(x) - live.has(y));
  root.replaceChildren(
    ...edgeOrder.map((e) => edgeGroup(e, isLiveEdge(e))),
    ...nodeOrder.map((id) => nodeGroup(id, kinds.get(id), live.has(id))));

  if (ids.length) {
    const xs = ids.map((id) => layout.get(id).x); const ys = ids.map((id) => layout.get(id).y);
    const pad = 60;
    const minX = Math.min(...xs) - pad; const minY = Math.min(...ys) - pad;
    root.setAttribute('viewBox', `${minX} ${minY} ${Math.max(...xs) + pad - minX} ${Math.max(...ys) + pad - minY}`);
  }
}

function showView(next) {
  view = next;
  ['map', 'mesh', 'people', 'ai'].forEach((name) => {
    document.getElementById(`view-${name}`).classList.toggle('active', next === name);
    document.getElementById(name).hidden = next !== name;
  });
  document.getElementById('map-tools').hidden = next !== 'map';
  // People shows the same victims as the side list, so the list gives way and its status filter moves along.
  document.querySelector('aside').hidden = next === 'people' || next === 'ai';
  const filter = document.getElementById('status-filter');
  if (next === 'people') document.getElementById('people').prepend(filter);
  else document.getElementById('list').before(filter);
  // Plaintext stays in the page only while the People tab is open.
  if (next !== 'people') document.getElementById('people-list').replaceChildren();
  if (next === 'map' && map) { map.invalidateSize(); fitOnce(); }
  renderGraph();
  renderPeople();
  if (next === 'ai') loadAiInput();
}

document.getElementById('view-map').onclick = () => showView('map');
document.getElementById('view-mesh').onclick = () => showView('mesh');
document.getElementById('view-people').onclick = () => showView('people');
document.getElementById('view-ai').onclick = () => showView('ai');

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
