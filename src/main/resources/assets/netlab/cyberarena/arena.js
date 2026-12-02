'use strict';

const $ = id => document.getElementById(id);
const hashParams = new URLSearchParams(location.hash.slice(1));
const token = hashParams.get('token') || new URLSearchParams(location.search).get('token') || '';
const canvas = $('map');
const ctx = canvas.getContext('2d');
const texture = document.createElement('canvas');
const textureCtx = texture.getContext('2d');
const emptyTopology = { devices: [], links: [], players: [], stations: [] };
const phases = {
  IDLE: 'Нет матча', LOBBY: 'Лобби', PREPARATION: 'Подготовка', ATTACK: 'Захват флага',
  FINISHED: 'Завершён', RESETTING: 'Восстановление', PAUSED: 'Пауза', DELAYED: 'Ожидание трансляции'
};

let snapshot = {};
let map = {};
let mapTag = '';
let topology = emptyTopology;
let graph = false;
let selected = '';
let traffic = {};
let previousHops = null;
let zoom = 1;
let panX = 0;
let panY = 0;
let points = [];
let drag = null;
let session = { role: 'spectator' };
let refreshing = false;
let refreshTimer;
let setupLoaded = false;
const ruleFields = [
  ['teamSize', 'Игроков в команде', 1, 12], ['preparation', 'Подготовка, мин', 1, 180], ['attack', 'Захват флага, мин', 1, 180],
  ['slaThreshold', 'Порог простоя SLA, сек', 5, 3600], ['slaInterval', 'Интервал SLA, сек', 5, 120],
  ['networkPoints', 'Очки за сеть', 0, 10000], ['servicePoints', 'Очки за службу', 0, 10000],
  ['flagPoints', 'Очки за флаг', 0, 10000], ['outagePoints', 'Штраф за простой', 0, 10000]
];

async function setupPost(payload, resultId = 'setup-result') {
  $(resultId).textContent = 'Сохраняю…';
  try {
    const result = await json('admin/config', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(payload) });
    $(resultId).textContent = result.message || 'Изменения сохранены';
    if (resultId === 'setup-result') await loadSetup();
    await refresh();
    return true;
  } catch (error) { $(resultId).textContent = 'Ошибка: ' + error.message; return false; }
}

async function loadSetup() {
  try { renderSetup(await json('admin/config')); setupLoaded = true; }
  catch (error) { $('setup-result').textContent = 'Не удалось загрузить настройки: ' + error.message; }
}

function renderSetup(config) {
  const arena = $('setup-arena');
  arena.replaceChildren(option('Выбери сохранённую арену', ''), ...(config.arenas || []).map(key => option(key, key)));
  arena.firstElementChild.disabled = true;
  arena.value = config.arena || '';
  $('team-list').replaceChildren(...(config.teams || []).map(team => {
    const block = document.createElement('div'); block.className = 'team-setup';
    const title = document.createElement('strong'); title.textContent = team.name; block.append(title);
    const members = document.createElement('ul');
    for (const player of team.members || []) {
      const row = document.createElement('li'); row.append(document.createTextNode(player.name + ' '));
      const remove = document.createElement('button'); remove.type = 'button'; remove.textContent = 'Убрать';
      remove.onclick = () => setupPost({ action: 'team-remove', player: player.id }); row.append(remove); members.append(row);
    }
    block.append(members); return block;
  }));
  const unassigned = (config.players || []).filter(player => !(config.teams || []).some(team => (team.members || []).some(member => member.id === player.id)));
  $('player-list').replaceChildren(...unassigned.map(player => {
    const row = document.createElement('div'); row.className = 'player-setup';
    const label = document.createElement('span'); label.textContent = player.name; row.append(label);
    const team = document.createElement('select'); team.append(option('Команда…', ''), ...(config.teams || []).map(value => option(value.name, value.name)));
    team.onchange = () => { if (team.value) setupPost({ action: 'team-add', team: team.value, player: player.id }); };
    row.append(team); return row;
  }));
  const fields = ruleFields.map(([key, title, min, max]) => {
    const label = document.createElement('label'); label.textContent = title;
    const input = document.createElement('input'); input.type = 'number'; input.min = min; input.max = max; input.required = true; input.step = '1'; input.name = key; input.value = config.rules?.[key] ?? 0; label.append(input); return label;
  });
  const timeout = document.createElement('label'); timeout.textContent = 'При тайм-ауте';
  const select = document.createElement('select'); select.name = 'timeout'; select.append(option('Решить по очкам', 'score'), option('Ничья', 'draw')); select.value = config.rules?.timeout || 'score'; timeout.append(select); fields.push(timeout);
  $('rules-form').replaceChildren(...fields, Object.assign(document.createElement('button'), { type: 'submit', textContent: 'Сохранить правила' }));
  $('equipment-list').replaceChildren(...(config.equipment || []).map(item => {
    const label = document.createElement('label'); const input = document.createElement('input'); input.type = 'checkbox'; input.checked = !(config.denied || []).includes(item);
    input.onchange = () => setupPost({ action: 'equipment', item, allowed: input.checked }); label.append(input, document.createTextNode(item)); return label;
  }));
  for (const id of ['location-team', 'ip-team']) $(id).replaceChildren(option('Центральная точка', ''), ...(config.teams || []).map(team => option(team.name, team.name)));
  const locations = [...(config.spawns || []).map(point => ({ ...point, kind: 'Появление' })), ...(config.stations || []).map(point => ({ ...point, kind: 'Станция ' + point.role }))];
  $('locations-list').replaceChildren(...locations.map(point => { const row = document.createElement('p'); row.className = 'location-line'; row.textContent = [point.kind, point.team, [point.x, point.y, point.z].join(', ')].filter(Boolean).join(' · '); return row; }));
  $('denied-list').replaceChildren(...(config.denied || []).map(item => { const li = document.createElement('li'); li.textContent = item; return li; }));
}

$('setup-arena').onchange = event => { if (snapshot.phase === 'LOBBY' && event.target.value) setupPost({ action: 'arena', key: event.target.value }); };
$('create-arena').onsubmit = event => { event.preventDefault(); const name = $('new-arena').value.trim(); if (name) setupPost({ action: 'create', name, arena: $('setup-arena').value }).then(saved => { if (saved) $('new-arena').value = ''; }); };
$('create-team').onsubmit = event => { event.preventDefault(); const name = $('new-team').value.trim(); if (name) setupPost({ action: 'team-create', name }).then(saved => { if (saved) $('new-team').value = ''; }); };
$('rules-form').onsubmit = event => { event.preventDefault(); const values = Object.fromEntries(new FormData(event.currentTarget)); for (const key of Object.keys(values)) if (key !== 'timeout') values[key] = Number(values[key]); setupPost({ action: 'rules', ...values }); };
$('location-form').onsubmit = event => {
  event.preventDefault(); const values = Object.fromEntries(new FormData(event.currentTarget)); const kind = values.kind; delete values.kind;
  for (const key of ['x', 'y', 'z']) values[key] = Number(values[key]);
  if (kind === 'station' && values.role === 'central') delete values.team;
  setupPost({ action: kind, ...values });
};
$('forfeit-form').onsubmit = event => {
  event.preventDefault();
  const team = $('forfeit-team').value;
  if (team && window.confirm('Назначить техническое поражение команде ' + team + '?')) {
    setupPost({ action: 'forfeit', team }, 'admin-result');
  }
};
$('central-ip-form').onsubmit = event => { event.preventDefault(); setupPost({ action: 'central-ip', ...Object.fromEntries(new FormData(event.currentTarget)) }); };

function authHeaders(extra = {}) {
  return token ? { ...extra, Authorization: 'Bearer ' + token } : extra;
}

async function json(path, options = {}) {
  const response = await fetch('/api/' + path, { ...options, headers: authHeaders(options.headers || {}) });
  const body = await response.json();
  if (!response.ok) throw new Error(body.message || body.error || String(response.status));
  return body;
}

async function updateMap() {
  const headers = mapTag ? { 'If-None-Match': mapTag } : {};
  const response = await fetch('/api/map', { headers: authHeaders(headers) });
  if (response.status === 304) return;
  if (!response.ok) throw new Error(String(response.status));
  map = await response.json();
  mapTag = response.headers.get('ETag') || '';
  updateTexture(map);
}

function option(label, value) {
  const entry = document.createElement('option');
  entry.textContent = label;
  entry.value = value;
  return entry;
}

function refreshOptions() {
  const floor = $('level').value;
  const levels = [...new Set([...topology.devices, ...topology.players, ...topology.stations]
    .map(node => Math.floor(node.y)))].sort((a, b) => a - b);
  $('level').replaceChildren(option('Все', ''), ...levels.map(y => option(String(y), String(y))));
  if (floor && levels.includes(Number(floor))) $('level').value = floor;
  $('device').replaceChildren(option('Выбери устройство', ''), ...topology.devices
    .map(node => option((node.hostname || node.kind) + ' · ' + node.x + ', ' + node.y + ', ' + node.z, node.id)));
  if (!topology.devices.some(node => node.id === selected)) selected = '';
  chooseDevice(selected);
}

function chooseDevice(id) {
  selected = id;
  $('device').value = id;
  const node = topology.devices.find(device => device.id === id);
  $('ports').hidden = !node;
  if (!node) {
    $('details').textContent = 'Выбери устройство на карте или в списке.';
    return;
  }
  $('details').textContent = (node.hostname || node.kind) + ' · ' + node.kind + ' · ' + [node.x, node.y, node.z].join(', ');
  const rows = node.interfaces.map(port => {
    const row = document.createElement('tr');
    const address = port.ip ? port.ip + (port.mask ? ' / ' + port.mask : '') : '—';
    for (const value of [port.name, address, port.vlan || '—', port.up ? 'Поднят' : 'Опущен']) {
      const cell = document.createElement('td');
      cell.textContent = value;
      row.append(cell);
    }
    return row;
  });
  $('ports').tBodies[0].replaceChildren(...rows);
}

function renderStatus() {
  $('match').textContent = [snapshot.match, snapshot.arena].filter(Boolean).join(' · ');
  $('phase').textContent = phases[snapshot.phase] || snapshot.phase || '—';
  const timed = ['PREPARATION', 'ATTACK', 'PAUSED'].includes(snapshot.phase);
  const seconds = Math.max(0, snapshot.remainingSeconds || 0);
  $('time').textContent = timed ? Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0') : '—';
  const forfeit = $('forfeit-team');
  const currentTeam = forfeit.value;
  const teams = snapshot.teams || [];
  if (forfeit.options.length !== teams.length + 1 || teams.some((team, i) => forfeit.options[i + 1].value !== team)) {
    forfeit.replaceChildren(option('Выбери команду', ''), ...teams.map(team => option(team, team)));
    forfeit.value = teams.includes(currentTeam) ? currentTeam : '';
  }
  $('forfeit-form').hidden = !(timed && session.role === 'administrator');
  const flags = { 'at-central': 'флаг на сервере', recorded: 'флаг записан', submitted: 'флаг сдан' };
  $('scores').replaceChildren(...(snapshot.teams || []).map(team => {
    const line = document.createElement('li');
    const sla = snapshot.availability?.[team];
    line.textContent = team + ' · ' + (snapshot.scores?.[team] ?? 0)
      + (sla ? ' · ' + Number(sla.percent).toFixed(0) + '%' : '')
      + (flags[snapshot.flagStatus?.[team]] ? ' · ' + flags[snapshot.flagStatus[team]] : '')
      + (snapshot.winner === team ? ' · победитель' : '');
    return line;
  }));
}

function renderEvents(events) {
  const finish = {flag: 'Флаг сдан', score: 'Победа по очкам', draw: 'Ничья', stopped: 'Матч остановлен', forfeit: 'Победа после технического поражения соперника'};
  const rows = events.slice(-10).reverse().map(event => {
    const row = document.createElement('li');
    let message;
    switch (event.type) {
      case 'phase': message = phases[event.value] || event.value; break;
      case 'recorded': message = 'Записан флаг'; break;
      case 'service': message = 'Доступ к службе соперника'; break;
      case 'sla': message = event.value === 'available' ? 'Сеть доступна' : 'Сеть недоступна'; break;
      case 'finish': message = finish[event.value] || event.value; break;
      default: message = event.type;
    }
    row.textContent = [new Date(event.time).toLocaleTimeString('ru-RU'), event.team, message].filter(Boolean).join(' · ');
    return row;
  });
  if (!rows.length) {
    const row = document.createElement('li');
    row.textContent = 'Событий пока нет';
    rows.push(row);
  }
  $('events').replaceChildren(...rows);
}

function updateTexture(nextMap) {
  if (!nextMap.width || !nextMap.depth) return;
  texture.width = nextMap.width;
  texture.height = nextMap.depth;
  const image = textureCtx.createImageData(texture.width, texture.height);
  for (let i = 0; i < nextMap.colors.length; i++) {
    const color = nextMap.colors[i];
    for (let channel = 0; channel < 3; channel++)
      image.data[4 * i + channel] = color ? (color >> (16 - channel * 8)) & 255 : 18 + channel * 5;
    image.data[4 * i + 3] = 255;
  }
  textureCtx.putImageData(image, 0, 0);
}

function floorVisible(node) {
  return !graph && $('level').value !== '' ? Math.floor(node.y) === Number($('level').value) : true;
}

function stroke(a, b, color, width, dashed = false) {
  ctx.strokeStyle = color;
  ctx.lineWidth = width;
  ctx.setLineDash(dashed ? [5, 5] : []);
  ctx.beginPath();
  ctx.moveTo(a.x, a.y);
  ctx.lineTo(b.x, b.y);
  ctx.stroke();
  ctx.setLineDash([]);
}

function arrow(a, b, color, width) {
  const x = (a.x + b.x) / 2;
  const y = (a.y + b.y) / 2;
  const angle = Math.atan2(b.y - a.y, b.x - a.x);
  const tip = { x: x + Math.cos(angle) * 5, y: y + Math.sin(angle) * 5 };
  for (const offset of [-0.5, 0.5]) {
    const tail = { x: tip.x - Math.cos(angle + offset) * 10, y: tip.y - Math.sin(angle + offset) * 10 };
    stroke(tail, tip, color, width);
  }
}

function drawTraffic(a, b, from, to) {
  const count = traffic[from + '>' + to];
  if (!count) return;
  const filter = $('traffic-kind').value;
  const encrypted = filter !== 'cleartext' ? count.encrypted : 0;
  const cleartext = filter !== 'encrypted' ? count.cleartext : 0;
  const total = encrypted + cleartext;
  if (total) arrow(a, b, encrypted ? '#e5aaff' : '#f7d96b', Math.min(4, 1 + Math.log2(total + 1)));
}

function label(text, point, color) {
  ctx.font = '12px system-ui';
  ctx.lineWidth = 3;
  ctx.strokeStyle = '#0c1411';
  ctx.strokeText(text, point.x + 8, point.y - 6, 148);
  ctx.fillStyle = color;
  ctx.fillText(text, point.x + 8, point.y - 6, 148);
}

function draw() {
  const width = canvas.clientWidth;
  const height = canvas.clientHeight;
  const pixelRatio = window.devicePixelRatio || 1;
  if (canvas.width !== Math.round(width * pixelRatio) || canvas.height !== Math.round(height * pixelRatio)) {
    canvas.width = Math.round(width * pixelRatio);
    canvas.height = Math.round(height * pixelRatio);
  }
  ctx.setTransform(pixelRatio, 0, 0, pixelRatio, 0, 0);
  ctx.clearRect(0, 0, width, height);
  points = [];
  if ((!graph && !map.width) || (graph && !topology.devices.length)) {
    ctx.fillStyle = '#a7b8ae';
    ctx.font = '14px system-ui';
    ctx.fillText(graph ? 'Устройства пока отсутствуют' : 'Карта пока недоступна', 16, 29);
    return;
  }

  const graphNodes = graph ? [...topology.devices].sort((a, b) => a.id.localeCompare(b.id)) : [];
  const columns = Math.max(1, Math.ceil(Math.sqrt(graphNodes.length * 1.7)));
  const sceneWidth = graph ? columns * 130 : map.width;
  const sceneHeight = graph ? Math.ceil(graphNodes.length / columns) * 75 : map.depth;
  const scale = Math.min((width - 30) / sceneWidth, (height - 30) / sceneHeight) * zoom;
  const x = (width - sceneWidth * scale) / 2 + panX;
  const y = (height - sceneHeight * scale) / 2 + panY;
  const project = (worldX, worldZ) => ({
    x: x + (worldX - map.originX) / map.step * scale,
    y: y + (worldZ - map.originZ) / map.step * scale
  });

  if (!graph) {
    ctx.imageSmoothingEnabled = false;
    ctx.drawImage(texture, x, y, sceneWidth * scale, sceneHeight * scale);
    const split = map.split / map.step * scale;
    const w = sceneWidth * scale;
    const h = sceneHeight * scale;
    const alongX = map.axis === 'X';
    ctx.fillStyle = '#ff696329';
    ctx.fillRect(x, y, alongX ? split : w, alongX ? h : split);
    ctx.fillStyle = '#53b5ff29';
    ctx.fillRect(x + (alongX ? split : 0), y + (alongX ? 0 : split), alongX ? w - split : w, alongX ? h : h - split);
    const wall = snapshot.wall ?? snapshot.phase === 'PREPARATION';
    const a = {x: x + (alongX ? split : 0), y: y + (alongX ? 0 : split)};
    const b = {x: alongX ? a.x : x + w, y: alongX ? y + h : a.y};
    stroke(a, b, wall ? '#fff0ad' : '#d8e6e16b', wall ? 3 : 1, !wall);
  }

  const locations = new Map((graph ? graphNodes : topology.devices).filter(floorVisible).map((node, i) => [
    node.id, graph
      ? { x: x + (i % columns + 0.37) * 130 * scale, y: y + (Math.floor(i / columns) + 0.5) * 75 * scale }
      : project(node.x + 0.5, node.z + 0.5)
  ]));

  for (const link of topology.links) {
    const a = locations.get(link.a.device);
    const b = locations.get(link.b.device);
    const wireless = link.type === 'wifi';
    if (!a || !b || !(wireless ? $('wireless').checked : $('links').checked)) continue;
    stroke(a, b, link.up ? wireless ? '#88c8ef' : '#c6e7c8' : '#a9987c', link.up ? 1.5 : 1, wireless || !link.up);
    if ($('traffic').checked) {
      drawTraffic(a, b, link.a.device, link.b.device);
      drawTraffic(b, a, link.b.device, link.a.device);
    }
  }

  if ($('devices').checked) for (const node of topology.devices) {
    const point = locations.get(node.id);
    if (!point) continue;
    ctx.fillStyle = node.id === selected ? '#f6d573' : '#dff4e3';
    ctx.fillRect(point.x - 4, point.y - 4, 8, 8);
    points.push({ ...point, id: node.id });
    if (graph || zoom > 1.45 || node.id === selected) label(node.hostname || node.kind, point, '#fff');
  }

  if (!graph) for (const station of topology.stations.filter(floorVisible)) {
    const point = project(station.x + 0.5, station.z + 0.5);
    ctx.strokeStyle = '#f6d573';
    ctx.lineWidth = 1.5;
    ctx.strokeRect(point.x - 5, point.y - 5, 10, 10);
    if (zoom > 1.45) label(station.role, point, '#f6d573');
  }

  if (!graph && $('players').checked) for (const player of topology.players.filter(floorVisible)) {
    const point = project(player.x, player.z);
    const color = snapshot.teams?.indexOf(player.team) === 0 ? '#ffa09b' : '#9ad9ff';
    const yaw = player.yaw * Math.PI / 180;
    ctx.fillStyle = color;
    ctx.beginPath();
    ctx.arc(point.x, point.y, 3.5, 0, 2 * Math.PI);
    ctx.fill();
    stroke(point, {x: point.x - Math.sin(yaw) * 9, y: point.y + Math.cos(yaw) * 9}, color, 1.7);
    label(player.name, point, color);
  }
}

function applyZoom(factor, pointX = canvas.clientWidth / 2, pointY = canvas.clientHeight / 2) {
  const next = Math.min(20, Math.max(0.65, zoom * factor));
  const ratio = next / zoom;
  const x = pointX - canvas.clientWidth / 2;
  const y = pointY - canvas.clientHeight / 2;
  panX = x - (x - panX) * ratio;
  panY = y - (y - panY) * ratio;
  zoom = next;
  draw();
}

function fit() {
  zoom = 1;
  panX = 0;
  panY = 0;
  draw();
}

$('zoom-in').onclick = () => applyZoom(1.3);
$('zoom-out').onclick = () => applyZoom(1 / 1.3);
$('reset').onclick = fit;
$('view-switch').onclick = () => {
  graph = !graph;
  $('view-title').textContent = graph ? 'Логическая топология' : 'Карта арены';
  $('view-switch').textContent = graph ? 'Карта' : 'Топология';
  fit();
};
for (const control of ['level', 'devices', 'players', 'links', 'wireless', 'traffic', 'traffic-kind']) $(control).onchange = draw;
$('device').onchange = () => { chooseDevice($('device').value); draw(); };
$('report').onclick = async event => {
  event.preventDefault();
  try {
    const response = await fetch('/api/report', { headers: authHeaders() });
    if (!response.ok) throw new Error(String(response.status));
    const url = URL.createObjectURL(await response.blob());
    const link = document.createElement('a');
    link.href = url;
    link.download = 'cyber-arena-report.json';
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  } catch (error) {
    $('report-result').textContent = 'Не удалось скачать отчёт · ' + error.message;
  }
};
canvas.addEventListener('wheel', event => {
  event.preventDefault();
  applyZoom(event.deltaY < 0 ? 1.15 : 1 / 1.15, event.offsetX, event.offsetY);
}, { passive: false });
canvas.addEventListener('pointerdown', event => {
  if (event.button !== 0) return;
  drag = { startX: event.clientX, startY: event.clientY, panX, panY };
  canvas.setPointerCapture(event.pointerId);
});
canvas.addEventListener('pointermove', event => {
  if (!drag) return;
  panX = drag.panX + event.clientX - drag.startX;
  panY = drag.panY + event.clientY - drag.startY;
  draw();
});
canvas.addEventListener('pointerup', event => {
  if (drag && Math.hypot(event.clientX - drag.startX, event.clientY - drag.startY) < 5) {
    const rect = canvas.getBoundingClientRect();
    const point = points.findLast(node =>
      Math.hypot(node.x - event.clientX + rect.left, node.y - event.clientY + rect.top) < 10);
    if (point) { chooseDevice(point.id); draw(); }
  }
  drag = null;
});
canvas.addEventListener('pointercancel', () => { drag = null; });
new ResizeObserver(draw).observe(canvas);
$('fullscreen').onclick = () => {
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
  else document.documentElement.requestFullscreen().catch(() => {});
};

async function refresh() {
  if (refreshing) return;
  refreshing = true;
  clearTimeout(refreshTimer);
  try {
    const hadLiveView = ['administrator', 'judge'].includes(session.role);
    session = await json('session');
    videoState.sessionReady = true;
    const privileged = ['administrator', 'judge'].includes(session.role);
    $('admin-controls').hidden = session.role !== 'administrator';
    if (hadLiveView && !privileged) {
      topology = emptyTopology;
      traffic = {};
      map = {};
      mapTag = '';
      graph = false;
      $('view-title').textContent = 'Карта арены';
      $('view-switch').textContent = 'Топология';
      for (const id of ['layers', 'view-switch', 'device-panel', 'telemetry-panel', 'event-panel']) $(id).hidden = true;
      refreshOptions();
      draw();
    }
    const details = privileged ? await json('topology') : null;
    const [state, stats, events] = await Promise.all([
      json('snapshot'), details ? json('telemetry') : null,
      details ? json('events') : [], updateMap()
    ]);
    snapshot = state;
    $('setup').hidden = !(session.role === 'administrator' && ['IDLE', 'LOBBY'].includes(state.phase));
    $('create-arena').hidden = state.phase !== 'IDLE';
    $('setup-lobby').hidden = state.phase !== 'LOBBY';
    if (!$('setup').hidden && !setupLoaded) await loadSetup();
    if ($('setup').hidden) setupLoaded = false;
    topology = details || emptyTopology;
    for (const id of ['layers', 'view-switch', 'device-panel', 'telemetry-panel', 'event-panel']) $(id).hidden = !details;
    if (!details && graph) {
      graph = false;
      $('view-title').textContent = 'Карта арены';
      $('view-switch').textContent = 'Топология';
    }
    const roleNames = { administrator: 'Администратор', judge: 'Судья', participant: 'Участник', spectator: 'Зритель' };
    $('access').textContent = roleNames[session.role] || 'Зритель';
    $('team').textContent = session.role === 'participant' && session.team ? 'Ваша команда: ' + session.team : '';
    if (stats) {
      $('report').hidden = false;
      $('telemetry').textContent = ['Переходы ' + stats.packets, 'Байты ' + stats.bytes,
        'Зашифрованные переходы ' + stats.encryptedPackets].join(' · ');
      const totals = stats.totals || stats;
      $('telemetry-totals').textContent = totals.delivered != null || totals.failed != null
        ? 'Доставлено ' + (totals.delivered ?? 0) + ' · Ошибок ' + (totals.failed ?? 0) : '';
      $('failures').replaceChildren(...(stats.recentFailures || []).slice(-10).reverse().map(failure => {
        const row = document.createElement('li');
        const from = topology.devices.find(device => device.id === failure.from);
        const to = topology.devices.find(device => device.id === failure.to);
        row.textContent = [new Date(failure.time).toLocaleTimeString('ru-RU'),
          (from?.hostname || failure.from) + ' → ' + (to?.hostname || failure.to),
          failure.reason, failure.encrypted ? 'зашифровано' : ''].filter(Boolean).join(' · ');
        return row;
      }));
      const hops = stats.hopEncryption || {};
      if (!$('traffic-pause').checked) {
        traffic = {};
        if (previousHops) for (const [id, count] of Object.entries(hops)) {
          const previous = previousHops[id];
          const encrypted = Math.max(0, count.encrypted - (previous?.encrypted || 0));
          const cleartext = Math.max(0, count.cleartext - (previous?.cleartext || 0));
          if (encrypted || cleartext) traffic[id] = { encrypted, cleartext };
        }
      }
      previousHops = hops;
    } else {
      $('report').hidden = true;
      $('telemetry-totals').textContent = ''; $('failures').replaceChildren();
      previousHops = null;
      traffic = {};
    }
    renderStatus();
    renderEvents(events);
    refreshOptions();
    draw();
  } catch {
    $('access').textContent = 'Связь с панелью потеряна. Повторяем подключение…';
  } finally {
    refreshing = false;
    refreshTimer = setTimeout(refresh, 2000);
  }
}

for (const action of ['start', 'pause', 'resume', 'next', 'stop', 'reset', 'export']) {
  const button = $('admin-' + action);
  button.onclick = async () => {
    if (action === 'reset' && !confirm('Сбросить матч и восстановить арену?')) return;
    button.disabled = true;
    try {
      const result = await json('admin/' + action, { method: 'POST' });
      $('admin-result').textContent = result.message || 'Команда выполнена';
    } catch (error) {
      $('admin-result').textContent = 'Ошибка: ' + error.message;
    } finally {
      button.disabled = false;
      refresh();
    }
  };
}

refresh();

// Video has its own bounded poll loops so it cannot change the match/map cadence.
const videoState = { players: [], selected: '', canWatch: false, sessionReady: false, etags: new Map(), urls: new Map(), timers: new Set(), controllers: new Set(), generation: 0, stream: null, captureSession: '', captureGeneration: 0, sending: false, stopped: false, denied: false, uploadWindow: [] };
const videoHeaders = extra => token ? { ...extra, Authorization: 'Bearer ' + token } : extra;
let captureCanvas;
let obsInitialized = false;
function scheduleVideo(fn, delay) {
  const timer = setTimeout(() => { videoState.timers.delete(timer); fn(); }, delay);
  videoState.timers.add(timer);
}
function showVideoView(show = true) {
  $('video-content').hidden = !show;
  $('video-view').textContent = show ? 'Скрыть видео' : 'Открыть видео';
}
function wipeVideo() {
  videoState.generation++;
  for (const timer of videoState.timers) clearTimeout(timer);
  videoState.timers.clear();
  for (const controller of videoState.controllers) controller.abort();
  videoState.controllers.clear();
  for (const [imageId, url] of videoState.urls) { $(imageId).removeAttribute('src'); URL.revokeObjectURL(url); }
  videoState.urls.clear(); videoState.etags.clear();
  $('video-roster').replaceChildren(); $('game-video').hidden = true; $('selected-camera').hidden = true;
  $('game-empty').hidden = false; $('camera-empty').hidden = false;
}
function secureVideoFailure() {
  videoState.denied = true;
  wipeVideo();
  document.body.classList.remove('video-clean');
  $('video-panel').hidden = true; $('camera-controls').hidden = true;
  stopCamera(true);
  $('video-state').textContent = 'Доступ к трансляциям отозван';
  $('camera-message').textContent = 'Доступ отозван. Передача остановлена.';
}
async function pollVideoList() {
  if (videoState.denied) return;
  if (!videoState.sessionReady) { scheduleVideo(pollVideoList, 100); return; }
  const generation = videoState.generation;
  try {
    const response = await fetch('/api/video', { headers: videoHeaders({}) });
    if (generation !== videoState.generation || videoState.denied) return;
    if ([401, 403].includes(response.status)) { secureVideoFailure(); return; }
    if (!response.ok) throw new Error(String(response.status));
    const data = await response.json();
    if (generation !== videoState.generation || videoState.denied) return;
    videoState.canWatch = ['administrator', 'judge'].includes(session.role);
    videoState.players = videoState.canWatch && Array.isArray(data.players) ? data.players : [];
    $('video-panel').hidden = !(videoState.canWatch || data.canCamera);
    $('video-view').hidden = !videoState.canWatch;
    $('obs-view').hidden = !videoState.canWatch;
    if (!videoState.canWatch) {
      document.body.classList.remove('video-clean');
      showVideoView(false);
    } else if (!obsInitialized && hashParams.get('view') === 'obs') {
      showVideoView(true); document.body.classList.add('video-clean'); obsInitialized = true;
    }
    $('camera-controls').hidden = !data.canCamera;
    if (!data.canCamera && (videoState.captureSession || videoState.stream)) stopCamera(true);
    renderVideoRoster();
  } catch { $('video-state').textContent = 'Не удалось получить список участников'; }
  if (!videoState.denied) scheduleVideo(pollVideoList, 5000);
}
function renderVideoRoster() {
  const roster = $('video-roster');
  const old = new Map([...roster.children].map(tile => [tile.dataset.player, tile]));
  const tiles = videoState.players.map(player => {
    let tile = old.get(player.id);
    if (!tile) {
      tile = document.createElement('button'); tile.type = 'button'; tile.className = 'video-tile'; tile.dataset.player = player.id;
      const img = document.createElement('img'); img.alt = 'Камера участника'; img.hidden = true;
      const title = document.createElement('strong'); const status = document.createElement('span'); tile.append(img, title, status);
      tile.onclick = () => selectVideoPlayer(player.id);
    }
    tile.querySelector('strong').textContent = player.name || 'Участник';
    tile.querySelector('span').textContent = [player.team || '', player.game ? 'Экран' : '', player.camera ? 'Камера' : ''].filter(Boolean).join(' · ') || 'Нет трансляции';
    const tileImage = tile.querySelector('img');
    if (!player.camera && tileImage.id) replaceFrame(tileImage.id, null);
    tileImage.hidden = !player.camera || tileImage.hidden;
    tile.setAttribute('aria-pressed', String(videoState.selected === player.id));
    old.delete(player.id); return tile;
  });
  for (const tile of old.values()) { const image = tile.querySelector('img'); if (image.id) replaceFrame(image.id, null); tile.remove(); }
  roster.replaceChildren(...tiles);
  if (!videoState.players.some(player => player.id === videoState.selected)) videoState.selected = videoState.players[0]?.id || '';
  if (videoState.selected) selectVideoPlayer(videoState.selected, false);
}
function selectVideoPlayer(id, repaint = true) {
  if (videoState.selected !== id) {
    replaceFrame('game-video', null); replaceFrame('selected-camera', null);
    for (const key of videoState.etags.keys()) if (key.startsWith('game-video:') || key.startsWith('selected-camera:')) videoState.etags.delete(key);
  }
  videoState.selected = id;
  const player = videoState.players.find(item => item.id === id);
  $('video-player-name').textContent = player ? [player.name, player.team].filter(Boolean).join(' · ') : 'Выбери участника';
  if (repaint) renderVideoRoster();
}
async function fetchFrame(playerId, kind, imageId) {
  const key = imageId + ':' + kind + ':' + playerId, headers = {};
  if (videoState.etags.has(key)) headers['If-None-Match'] = videoState.etags.get(key);
  const generation = videoState.generation, controller = new AbortController();
  const targetIsCurrent = () => {
    if (imageId === 'game-video' || imageId === 'selected-camera') return videoState.selected === playerId;
    const tile = $(imageId);
    return !!tile?.isConnected && videoState.players.some(player => player.id === playerId && player.camera);
  };
  videoState.controllers.add(controller);
  try {
    const response = await fetch('/api/video/' + encodeURIComponent(playerId) + '/' + kind, { headers: videoHeaders(headers), cache: 'no-store', signal: controller.signal });
    if (generation !== videoState.generation || !targetIsCurrent()) return;
    if ([401, 403].includes(response.status)) { secureVideoFailure(); return; }
    if (response.status === 304) return;
    if (response.status === 204) { replaceFrame(imageId, null); return; }
    if (!response.ok) return;
    const blob = await response.blob();
    if (generation !== videoState.generation || !targetIsCurrent()) return;
    if (blob.type !== 'image/jpeg') return;
    const etag = response.headers.get('ETag'); if (etag) videoState.etags.set(key, etag);
    replaceFrame(imageId, URL.createObjectURL(blob));
  } catch { /* a later independent poll retries */ }
  finally { videoState.controllers.delete(controller); }
}
function replaceFrame(id, url) {
  const img = $(id), old = videoState.urls.get(id);
  if (old) URL.revokeObjectURL(old);
  if (url) { videoState.urls.set(id, url); img.src = url; img.hidden = false; }
  else { videoState.urls.delete(id); img.removeAttribute('src'); img.hidden = true; }
  if (id === 'game-video') $('game-empty').hidden = !!url;
  if (id === 'selected-camera') $('camera-empty').hidden = !!url;
}
function startSelectedPolls() {
  const gameCycle = async () => {
    if (videoState.denied) return;
    const id = videoState.selected, p = videoState.players.find(item => item.id === id);
    if (videoState.canWatch && id && p?.game) await fetchFrame(id, 'game', 'game-video'); else replaceFrame('game-video', null);
    $('video-state').textContent = p ? (p.game ? 'Экран обновляется' : 'Экран не передаётся') : 'Участников нет';
    scheduleVideo(gameCycle, p?.game ? 67 : 500);
  };
  const cameraCycle = async () => {
    if (videoState.denied) return;
    const id = videoState.selected, p = videoState.players.find(item => item.id === id);
    if (videoState.canWatch && id && p?.camera) await fetchFrame(id, 'camera', 'selected-camera'); else replaceFrame('selected-camera', null);
    scheduleVideo(cameraCycle, p?.camera ? 100 : 500);
  };
  gameCycle(); cameraCycle();
}
function startMosaicPoll() {
  let cursor = 0;
  const cycle = async () => {
    if (videoState.denied) return;
    const candidates = videoState.canWatch ? videoState.players.filter(p => p.camera && p.id !== videoState.selected) : [];
    if (candidates.length) {
      const p = candidates[cursor++ % candidates.length];
      const tile = [...$('video-roster').children].find(item => item.dataset.player === p.id);
      if (tile) await fetchFrame(p.id, 'camera', tile.querySelector('img').id || (tile.querySelector('img').id = 'mosaic-' + p.id));
    }
    scheduleVideo(cycle, candidates.length ? 500 : 1000);
  };
  cycle();
}
$('video-view').onclick = () => showVideoView($('video-content').hidden);
$('obs-view').onclick = async () => {
  showVideoView(true); const enabled = !document.body.classList.contains('video-clean');
  document.body.classList.toggle('video-clean', enabled);
  if (!enabled && document.fullscreenElement) await document.exitFullscreen().catch(() => {});
  else if (enabled) {
    try { await document.documentElement.requestFullscreen(); }
    catch { document.body.classList.remove('video-clean'); }
  }
};
document.addEventListener('fullscreenchange', () => {
  if (!document.fullscreenElement && document.body.classList.contains('video-clean')) document.body.classList.remove('video-clean');
});
function stopLocalTracks() {
  if (videoState.stream) for (const track of videoState.stream.getTracks()) track.stop();
  videoState.stream = null; $('camera-local').srcObject = null; $('camera-local').hidden = true;
}
async function previewCamera() {
  if (!navigator.mediaDevices?.getUserMedia) { $('camera-message').textContent = 'Камера доступна только через HTTPS или localhost.'; return false; }
  const generation = ++videoState.captureGeneration;
  stopLocalTracks();
  const height = Math.min(480, Number($('camera-quality').value));
  try {
    const stream = await navigator.mediaDevices.getUserMedia({ audio: false, video: { deviceId: $('camera-device').value ? { exact: $('camera-device').value } : undefined, width: { ideal: 854, max: 854 }, height: { ideal: height, max: 480 }, frameRate: { ideal: Math.min(10, Number($('camera-fps').value)), max: 10 } } });
    if (generation !== videoState.captureGeneration || videoState.denied) { for (const track of stream.getTracks()) track.stop(); return false; }
    videoState.stream = stream;
    $('camera-local').srcObject = videoState.stream; $('camera-local').hidden = false;
    $('camera-start').disabled = !$('camera-consent').checked || !!videoState.captureSession;
    const devices = await navigator.mediaDevices.enumerateDevices();
    const current = $('camera-device').value;
    $('camera-device').replaceChildren(new Option('Камера по умолчанию', ''), ...devices.filter(d => d.kind === 'videoinput').map(d => new Option(d.label || 'Камера', d.deviceId)));
    if (current) $('camera-device').value = current;
    $('camera-message').textContent = 'Предпросмотр включён локально. Для передачи отметь согласие и нажми «Начать передачу».';
    return true;
  } catch (error) { if (generation === videoState.captureGeneration) stopLocalTracks(); $('camera-message').textContent = 'Камера недоступна: ' + error.message; return false; }
}
$('camera-consent').onchange = () => {
  if (!$('camera-consent').checked && (videoState.captureSession || videoState.stream)) stopCamera();
  else $('camera-start').disabled = !$('camera-consent').checked || !videoState.stream || !!videoState.captureSession;
};
$('camera-preview').onclick = previewCamera;
$('camera-device').onchange = () => { if (videoState.stream) previewCamera(); };
$('camera-quality').onchange = () => { if (videoState.stream) previewCamera(); };
$('camera-start').onclick = async () => {
  if (!$('camera-consent').checked || !videoState.stream) return;
  const generation = ++videoState.captureGeneration;
  $('camera-start').disabled = true;
  try {
    const response = await fetch('/api/video/camera/start', { method: 'POST', headers: videoHeaders({}) });
    if ([401, 403, 409].includes(response.status)) { secureVideoFailure(); return; }
    if (!response.ok) throw new Error(String(response.status));
    const body = await response.json();
    if (generation !== videoState.captureGeneration || videoState.denied || !$('camera-consent').checked) {
      await fetch('/api/video/camera/stop', { method: 'POST', headers: videoHeaders({ 'X-NetLab-Video-Session': body.session }) }).catch(() => {});
      return;
    }
    videoState.captureSession = body.session; videoState.stopped = false; videoState.uploadWindow = [];
    $('camera-stop').disabled = false; $('camera-message').textContent = 'Передача включена. Только видео, без записи.';
    sendCameraFrame();
  } catch (error) { $('camera-message').textContent = 'Не удалось начать передачу: ' + error.message; $('camera-start').disabled = !$('camera-consent').checked; }
};
async function jpegFrame() {
  const video = $('camera-local'); if (!video.videoWidth || !video.videoHeight) return null;
  const maxHeight = Math.min(480, Number($('camera-quality').value));
  const scale = Math.min(1, 854 / video.videoWidth, maxHeight / video.videoHeight);
  const canvas = captureCanvas || (captureCanvas = document.createElement('canvas'));
  canvas.width = Math.round(video.videoWidth * scale); canvas.height = Math.round(video.videoHeight * scale);
  canvas.getContext('2d').drawImage(video, 0, 0, canvas.width, canvas.height);
  for (let quality = .72; quality >= .3; quality -= .1) {
    const blob = await new Promise(resolve => canvas.toBlob(resolve, 'image/jpeg', quality));
    if (blob && blob.size <= 100 * 1024) return blob;
  }
  return null;
}
async function sendCameraFrame() {
  if (videoState.stopped || videoState.sending || !videoState.captureSession) return;
  videoState.sending = true;
  try {
    const blob = await jpegFrame();
    if (blob && videoState.captureSession) {
      const now = Date.now(); videoState.uploadWindow = videoState.uploadWindow.filter(sample => now - sample.time < 1000);
      if (videoState.uploadWindow.reduce((sum, sample) => sum + sample.size, blob.size) > 350 * 1024) return;
      const response = await fetch('/api/video/camera', { method: 'POST', headers: videoHeaders({ 'Content-Type': 'image/jpeg', 'X-NetLab-Video-Session': videoState.captureSession }), body: blob });
      if ([401, 403, 409].includes(response.status)) { secureVideoFailure(); return; }
      if (response.status !== 429 && response.ok) videoState.uploadWindow.push({ time: now, size: blob.size });
      if (![204, 429].includes(response.status) && !response.ok) $('camera-message').textContent = 'Ошибка передачи: ' + response.status;
    }
  } catch { /* transient transport issue; keep newest-frame upload cadence */ }
  finally { videoState.sending = false; if (!videoState.stopped) setTimeout(sendCameraFrame, Math.max(100, 1000 / Number($('camera-fps').value))); }
}
async function stopCamera(revoked = false, keepalive = false) {
  videoState.captureGeneration++;
  videoState.stopped = true;
  const current = videoState.captureSession; videoState.captureSession = '';
  stopLocalTracks(); $('camera-start').disabled = true; $('camera-stop').disabled = true;
  if (current) {
    try { await fetch('/api/video/camera/stop', { method: 'POST', keepalive, headers: videoHeaders({ 'X-NetLab-Video-Session': current }) }); } catch { /* server session expires with authorization */ }
  }
  if (!revoked) $('camera-message').textContent = 'Передача остановлена.';
}
$('camera-stop').onclick = () => stopCamera();
window.addEventListener('pagehide', () => { if (videoState.captureSession) stopCamera(false, true); });
document.addEventListener('visibilitychange', () => { if (document.hidden && (videoState.captureSession || videoState.stream)) stopCamera(false, true); });
pollVideoList(); startSelectedPolls(); startMosaicPoll();
