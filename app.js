'use strict';
// Azaan Auto-Player: watches Livemasjid's public Icecast status feed and plays the
// selected masjid's live stream. No framework, one <audio> element, no growing state.

const MASJIDS = {
  noor:   { name: 'Noor',   mount: 'noorstanger' },
  jaamia: { name: 'Jaamia', mount: 'stangermasjid' },
};
const STATUS_URL = 'https://www.livemasjid.com/api/status-json.xsl'; // CORS: *
const POLL_MS = 8000;
const PRE_MIN = 10, POST_MIN = 20;          // adhaan window around each prayer time
const PRAYERS = ['Fajr', 'Dhuhr', 'Asr', 'Maghrib', 'Isha'];
const TIMES_URL = d => 'https://api.aladhan.com/v1/timingsByCity/' + d +
  '?city=Durban&country=South%20Africa&method=3&school=1';

const $ = id => document.getElementById(id);
const audio = $('audio');

// ---------- settings ----------
const DEFAULTS = { masjid: 'noor', mode: 'adhaan', volume: 1, muted: false, maxMin: 10, wake: true };
let cfg = Object.assign({}, DEFAULTS);
try { Object.assign(cfg, JSON.parse(localStorage.getItem('azaan.settings') || '{}')); } catch (e) {}
const save = () => localStorage.setItem('azaan.settings', JSON.stringify(cfg));

// ---------- runtime state (fixed size; nothing accumulates) ----------
const st = {
  started: false,
  live: null,           // {url, start} of the current broadcast, or null
  want: false,          // we intend audio to be playing
  manual: false,        // "Play now" override: ignore adhaan window
  skipThis: false,      // user stopped / time limit hit: wait for next broadcast
  playStart: 0,
  retry: 0, retryPending: false,
  lastPos: -1,
  pollTimer: 0, retryTimer: 0,
  pollFail: 0,
  wakeLock: null,
};

// ---------- UI ----------
function show(kind, text, detail) {
  document.body.className = 's-' + kind;
  $('status').textContent = text;
  $('detail').textContent = detail || '';
}
function renderButtons() {
  document.querySelectorAll('.masjid').forEach(b => b.setAttribute('aria-checked', b.dataset.id === cfg.masjid));
  document.querySelectorAll('.mode').forEach(b => b.setAttribute('aria-checked', b.dataset.mode === cfg.mode));
  $('mute').setAttribute('aria-pressed', cfg.muted);
  $('mute').textContent = cfg.muted ? 'Unmute' : 'Mute';
  $('volume').value = cfg.volume;
  $('maxMin').value = String(cfg.maxMin);
  $('wake').checked = cfg.wake;
  $('lenRow').hidden = cfg.mode !== 'adhaan';
  $('modeHelp').textContent = cfg.mode === 'adhaan'
    ? 'Plays only when the masjid goes live within ' + PRE_MIN + ' min before to ' + POST_MIN + ' min after a prayer time.'
    : 'Plays everything the masjid broadcasts: adhaan, salaah, lectures.';
  renderTimes();
}

// ---------- prayer times (Aladhan, cached per day) ----------
let times = null; // {date:'DD-MM-YYYY', t:{Fajr:'03:14',...}}
let timesFetchAt = 0;
function today() {
  const d = new Date();
  return String(d.getDate()).padStart(2, '0') + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + d.getFullYear();
}
try { times = JSON.parse(localStorage.getItem('azaan.times') || 'null'); } catch (e) {}
async function refreshTimes() {
  const d = today();
  if (times && times.date === d) return;
  if (Date.now() - timesFetchAt < 10 * 60e3) return; // retry at most every 10 min
  timesFetchAt = Date.now();
  try {
    const r = await fetchTimeout(TIMES_URL(d), 10000);
    const j = await r.json();
    const t = {};
    PRAYERS.forEach(p => { t[p] = String(j.data.timings[p]).slice(0, 5); });
    times = { date: d, t };
    localStorage.setItem('azaan.times', JSON.stringify(times));
    renderTimes();
  } catch (e) { /* keep yesterday's times: they move only a minute or so a day */ }
}
function renderTimes() {
  if (!times) { $('times').textContent = 'Prayer times: not loaded yet'; return; }
  $('times').textContent = 'Durban ' + (times.date === today() ? 'today' : times.date) + ': ' +
    PRAYERS.map(p => p + ' ' + times.t[p]).join(' · ');
}
function inAdhaanWindow(now = new Date()) {
  if (!times) return true; // no times at all yet: better to hear the adhaan than miss it
  const mins = now.getHours() * 60 + now.getMinutes();
  return PRAYERS.some(p => {
    const [h, m] = times.t[p].split(':').map(Number);
    const at = h * 60 + m;
    return mins >= at - PRE_MIN && mins <= at + POST_MIN;
  });
}

// ---------- live detection ----------
function fetchTimeout(url, ms) {
  const c = new AbortController();
  const t = setTimeout(() => c.abort(), ms);
  return fetch(url, { cache: 'no-store', signal: c.signal }).finally(() => clearTimeout(t));
}
// Returns {url, start} or null. Prefers the .mp3 mount (plays everywhere).
function findLive(icestats, mount) {
  let src = icestats && icestats.source;
  if (!src) return null;
  if (!Array.isArray(src)) src = [src];
  let best = null;
  for (const s of src) {
    if (!s.listenurl || s.stream_start == null) continue;
    const file = s.listenurl.split('/').pop();
    if (file.replace(/\.[a-z0-9]+$/i, '') !== mount) continue;
    const isMp3 = /mpeg/i.test(s.server_type || '');
    if (!best || isMp3) best = { file, start: s.stream_start };
  }
  if (!best) return null;
  // Like livemasjid.com itself: for the first minute the relay may not have it yet.
  const started = Date.parse(best.start.replace(':', ' '));
  const fresh = !isNaN(started) && Date.now() - started < 60e3;
  return { url: 'https://' + (fresh ? 'livemasjid.com' : 'relay.livemasjid.com') + ':8443/' + best.file,
           fallback: 'https://' + (fresh ? 'relay.livemasjid.com' : 'livemasjid.com') + ':8443/' + best.file,
           start: best.start };
}

async function poll() {
  clearTimeout(st.pollTimer);
  const m = MASJIDS[cfg.masjid];
  try {
    const r = await fetchTimeout(STATUS_URL, 7000);
    const j = await r.json();
    st.pollFail = 0;
    decide(findLive(j.icestats, m.mount));
  } catch (e) {
    st.pollFail++;
    if (!st.want) show('offline', 'Reconnecting', 'Cannot reach Livemasjid. Check Wi-Fi. Retrying…');
  }
  refreshTimes();
  st.pollTimer = setTimeout(poll, POLL_MS);
}

function decide(live) {
  const m = MASJIDS[cfg.masjid];
  const wasLive = st.live;
  st.live = live;
  if (!live) {
    const manual = st.manual && !wasLive; // "Play now" before the broadcast: keep waiting for it
    if (st.want) stopAudio();
    st.skipThis = false; st.manual = manual;
    show('waiting', 'Waiting', m.name + ' is not broadcasting');
    return;
  }
  if (wasLive && wasLive.start !== live.start) st.skipThis = false; // a new broadcast
  if (st.want) {
    watchdog();
    if (cfg.mode === 'adhaan' && !st.manual && cfg.maxMin > 0 &&
        Date.now() - st.playStart > cfg.maxMin * 60e3) {
      stopAudio(); st.skipThis = true;
      show('live', 'Live', 'Stopped after ' + cfg.maxMin + ' min. Plays again at the next adhaan.');
    }
    return;
  }
  if (st.skipThis) { show('live', 'Live', m.name + ' is live (stopped)'); return; }
  if (st.manual || cfg.mode === 'all' || inAdhaanWindow()) { startAudio(); return; }
  show('live', 'Live', m.name + ' is live, but it is not adhaan time');
}

// ---------- playback ----------
function startAudio(useFallback) {
  if (!st.live) return;
  clearTimeout(st.retryTimer);
  if (!st.want) { st.playStart = Date.now(); st.retry = 0; }
  st.want = true;
  st.lastPos = -1;
  if (st.retry === 0) show('live', 'Live', 'Connecting…');
  audio.src = (useFallback ? st.live.fallback : st.live.url) + '?t=' + Date.now();
  audio.volume = cfg.volume;
  audio.muted = cfg.muted;
  setMediaSession();
  audio.play().catch(e => {
    if (e && e.name === 'NotAllowedError') {
      st.want = false; releaseAudio(); st.started = false;
      $('start').hidden = false;
      show('live', 'Live', 'Tap Start listening to allow sound');
    } else drop();
  });
}
function releaseAudio() {
  audio.pause();
  audio.removeAttribute('src');
  audio.load(); // frees the network connection and buffers
}
function stopAudio() {
  st.want = false; st.manual = false;
  clearTimeout(st.retryTimer); st.retryPending = false;
  releaseAudio();
  if ('mediaSession' in navigator) navigator.mediaSession.playbackState = 'none';
}
function drop() {
  if (!st.want || st.retryPending) return; // one drop can fire several events
  st.retryPending = true;
  releaseAudio();
  st.retry++;
  const wait = Math.min(30, 2 ** Math.min(st.retry, 5));
  show('reconnecting', 'Reconnecting', 'Stream dropped. Trying again in ' + wait + ' s…');
  clearTimeout(st.retryTimer);
  st.retryTimer = setTimeout(() => { st.retryPending = false; if (st.want && st.live) startAudio(st.retry % 2 === 0); }, wait * 1000);
}
// Catches silent stalls: if playback position has not moved since the last poll, reconnect.
function watchdog() {
  if (!st.want || audio.paused) return;
  const pos = audio.currentTime;
  if (st.lastPos >= 0 && pos === st.lastPos) drop();
  st.lastPos = pos;
}
audio.addEventListener('playing', () => {
  st.retry = 0;
  show('playing', 'Playing', MASJIDS[cfg.masjid].name + ' live' + (st.manual ? ' (Play now)' : ''));
  if ('mediaSession' in navigator) navigator.mediaSession.playbackState = 'playing';
});
audio.addEventListener('error', () => { if (st.want && audio.getAttribute('src')) drop(); });
audio.addEventListener('ended', () => drop());

function setMediaSession() {
  if (!('mediaSession' in navigator)) return;
  navigator.mediaSession.metadata = new MediaMetadata({
    title: MASJIDS[cfg.masjid].name + ' – live', artist: 'Azaan Auto-Player',
    artwork: [{ src: 'icons/icon-512.png', sizes: '512x512', type: 'image/png' }],
  });
}
if ('mediaSession' in navigator) {
  navigator.mediaSession.setActionHandler('play', () => playNow());
  navigator.mediaSession.setActionHandler('pause', () => userStop());
  navigator.mediaSession.setActionHandler('stop', () => userStop());
}

// ---------- wake lock ----------
async function applyWake() {
  if (!('wakeLock' in navigator)) return;
  if (cfg.wake && st.started && document.visibilityState === 'visible') {
    if (st.wakeLock) return;
    try {
      st.wakeLock = await navigator.wakeLock.request('screen');
      st.wakeLock.addEventListener('release', () => { st.wakeLock = null; }, { once: true });
    } catch (e) {}
  } else if (!cfg.wake && st.wakeLock) {
    st.wakeLock.release(); st.wakeLock = null;
  }
}
document.addEventListener('visibilitychange', () => { applyWake(); if (st.started) poll(); });

// ---------- actions ----------
function begin() {
  if (st.started) return;
  st.started = true;
  $('start').hidden = true;
  $('controls').hidden = false;
  // Unlock audio inside the tap: play a tiny silent clip so later auto-play is allowed.
  audio.src = 'data:audio/wav;base64,UklGRiQAAABXQVZFZm10IBAAAAABAAEAQB8AAEAfAAABAAgAZGF0YQAAAAA=';
  audio.play().catch(() => {}).finally(() => { if (!st.want) releaseAudio(); });
  show('waiting', 'Checking…', '');
  applyWake();
  poll();
}
function playNow() {
  st.manual = true; st.skipThis = false;
  if (st.live) { if (!st.want) startAudio(); else show('playing', 'Playing', 'Already playing'); }
  else show('waiting', 'Waiting', 'Not broadcasting yet. Will play as soon as it goes live.');
}
function userStop() {
  const wasPlaying = st.want;
  stopAudio();
  if (st.live) { st.skipThis = true; show('live', 'Live', 'Stopped. Plays again at the next broadcast.'); }
  else if (!wasPlaying) show('waiting', 'Waiting', MASJIDS[cfg.masjid].name + ' is not broadcasting');
}

$('start').onclick = begin;
document.querySelectorAll('.masjid').forEach(b => b.onclick = () => {
  if (cfg.masjid === b.dataset.id) return;
  cfg.masjid = b.dataset.id; save(); renderButtons();
  stopAudio(); st.live = null; st.skipThis = false;
  if (st.started) { show('waiting', 'Checking…', ''); poll(); }
});
document.querySelectorAll('.mode').forEach(b => b.onclick = () => {
  cfg.mode = b.dataset.mode; save(); renderButtons();
  if (st.started) poll();
});
$('playNow').onclick = playNow;
$('stop').onclick = userStop;
$('mute').onclick = () => { cfg.muted = !cfg.muted; audio.muted = cfg.muted; save(); renderButtons(); };
$('volume').oninput = e => { cfg.volume = +e.target.value; audio.volume = cfg.volume; save(); };
$('maxMin').onchange = e => { cfg.maxMin = +e.target.value; save(); };
$('wake').onchange = e => { cfg.wake = e.target.checked; save(); applyWake(); };

renderButtons();
refreshTimes();
// ?autostart=1 (for Fully Kiosk with "Autoplay audio" on): try to start without a tap.
if (/[?&]autostart=1/.test(location.search)) begin();

if ('serviceWorker' in navigator) navigator.serviceWorker.register('sw.js').catch(() => {});
