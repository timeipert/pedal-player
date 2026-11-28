'use strict';
/*
 * Pedal Player, web version (state 2026-11-28).
 *
 * Plays a fixed list of audio files that were loaded beforehand and is controlled
 * by a Bluetooth pedal that acts as a keyboard, for example the M-VAVE Chocolate
 * in its keyboard modes.
 *
 * Pedal inputs: one pedal, or several pedals pressed together ("chord"). Two layers
 * of assignments exist; layer 2 overrides layer 1 for the inputs it lists and is
 * entered with the actions "layerToggle" or "layerOnce".
 *
 * Structure of this file:
 *   1. Actions, default mapping, settings
 *   2. Storage (localStorage for settings, IndexedDB for the audio files)
 *   3. Audio engine (one "voice" per track: <audio> element -> gain node), self-healing
 *   4. Player actions (play, fade out, next, layer, ...)
 *   5. Pedal input (key events, chords, layers, learn mode, signal log)
 *   6. Rendering, pre-show check, page setup (wake lock, show mode, service worker)
 */

const $ = (sel) => document.querySelector(sel);

// ---------- Language ----------

// 'auto' follows the browser language (German if it starts with "de"); 'de' and 'en' force a language.
// Every visible text is written as tr(english, german). The pedal signal log stays English on purpose:
// it is a technical log.
let langMode = 'auto';
try {
  langMode = localStorage.getItem('pp.lang') || 'auto';
} catch {
  /* storage not available: stay on auto */
}
const isDe = () => langMode === 'de' || (langMode === 'auto' && (navigator.language || '').toLowerCase().startsWith('de'));
const tr = (en, de) => (isDe() ? de : en);

/** Static texts of index.html carry their German version in a data-de attribute. */
function applyStaticLanguage() {
  document.documentElement.lang = isDe() ? 'de' : 'en';
  for (const el of document.querySelectorAll('[data-de]')) {
    if (el.dataset.en === undefined) el.dataset.en = el.innerHTML;
    el.innerHTML = isDe() ? el.dataset.de : el.dataset.en;
  }
}

// ---------- 1. Actions, mapping, settings ----------

const ACTIONS = [
  { id: 'playPause', label: 'Play / Pause', labelDe: 'Play / Pause', short: 'Play / Pause', shortDe: 'Play / Pause', sym: '⏯' },
  { id: 'play', label: 'Play (never pauses)', labelDe: 'Play (pausiert nie)', short: 'Play', shortDe: 'Play', sym: '▶' },
  { id: 'fadeIn', label: 'Play with fade-in', labelDe: 'Play mit Einblenden', short: 'Fade in', shortDe: 'Einblenden', sym: '↗' },
  { id: 'fadeOut', label: 'Fade out (press again: stop at once)', labelDe: 'Ausblenden (nochmal drücken: sofort stoppen)', short: 'Fade out', shortDe: 'Ausblenden', sym: '↘' },
  { id: 'stop', label: 'Stop at once', labelDe: 'Sofort stoppen', short: 'Stop', shortDe: 'Stopp', sym: '■' },
  { id: 'prev', label: 'Previous track', labelDe: 'Vorheriger Titel', short: 'Previous', shortDe: 'Zurück', sym: '⏮' },
  { id: 'next', label: 'Next track', labelDe: 'Nächster Titel', short: 'Next', shortDe: 'Weiter', sym: '⏭' },
  { id: 'restart', label: 'Play current track again from the start', labelDe: 'Aktuellen Titel nochmal von vorn', short: 'Again', shortDe: 'Nochmal', sym: '↺' },
  { id: 'layerToggle', label: 'Switch pedal layer 1 / 2', labelDe: 'Pedal-Ebene 1 / 2 wechseln', short: 'Layer', shortDe: 'Ebene', sym: '⇅' },
  { id: 'layerOnce', label: 'Layer 2 for the next press only', labelDe: 'Ebene 2 nur für den nächsten Tritt', short: 'Layer once', shortDe: 'Ebene einmal', sym: '②' },
];
const aLabel = (a) => tr(a.label, a.labelDe);
const aShort = (a) => tr(a.short, a.shortDe);
const ACTION_BY_ID = Object.fromEntries(ACTIONS.map((a) => [a.id, a]));
const PAD_ORDER = ['playPause', 'stop', 'prev', 'next', 'fadeIn', 'fadeOut', 'restart', 'layerToggle'];

// A binding key is one key code or several codes, sorted and joined with "+".
const DEFAULT_LAYER1 = {
  // M-VAVE Chocolate "Keyboard A" mode: four arrow keys.
  ArrowUp: 'playPause',
  ArrowDown: 'fadeOut',
  ArrowLeft: 'prev',
  ArrowRight: 'next',
  'ArrowLeft+ArrowRight': 'restart',
  'ArrowDown+ArrowUp': 'layerToggle',
  // M-VAVE Chocolate "Keyboard B" mode: Page Up, Page Down, Space, Enter.
  PageUp: 'prev',
  PageDown: 'next',
  Space: 'playPause',
  Enter: 'fadeOut',
  'PageDown+PageUp': 'restart',
  'Enter+Space': 'layerToggle',
  // Pedal modes that send the letters A, B, C, D (one per footswitch, A on the left): same order as "Keyboard B".
  KeyA: 'prev',
  KeyB: 'next',
  KeyC: 'playPause',
  KeyD: 'fadeOut',
  'KeyA+KeyB': 'restart',
  'KeyC+KeyD': 'layerToggle',
};
// Layer 2 lists only what differs; every other input keeps its layer 1 action.
const DEFAULT_LAYER2 = {
  ArrowUp: 'fadeIn',
  ArrowDown: 'stop',
  Space: 'fadeIn',
  Enter: 'stop',
  KeyC: 'fadeIn',
  KeyD: 'stop',
};
// Letter bindings added to the defaults in version 0.6.0 (see addLetterDefaults).
const LETTER_KEYS = ['KeyA', 'KeyB', 'KeyC', 'KeyD', 'KeyA+KeyB', 'KeyC+KeyD'];

const DEFAULT_SETTINGS = {
  fadeSeconds: 3,
  fadeInSeconds: 0,
  chordMs: 80, // two key presses closer than this count as "pressed together"
  debounceMs: 150, // a second identical press within this time is ignored
  layerTimeoutSec: 10, // layer 2 returns to layer 1 after this idle time (0 = never)
  crossfade: 'off', // 'on' | 'off': Next/Previous while playing fades the old track out while the new one fades in
  crossfadeSeconds: 3, // length of that crossfade
  autoAdvance: 'off', // 'on' | 'off': at the end of a track the next one starts by itself (crossfaded if crossfade is on)
  nextWhilePlaying: 'switch', // 'switch' | 'cue'
  afterStop: 'cueNext', // 'cueNext' | 'stay'
};

// ---------- 2. Storage ----------

const prefs = {
  load(key, fallback) {
    try {
      const v = JSON.parse(localStorage.getItem(key));
      return v ?? fallback;
    } catch {
      return fallback;
    }
  },
  save(key, value) {
    try {
      localStorage.setItem(key, JSON.stringify(value));
    } catch (e) {
      reportError(tr('Settings could not be saved', 'Einstellungen konnten nicht gespeichert werden'), e);
    }
  },
};

let layer1 = prefs.load('pp.bindings', { ...DEFAULT_LAYER1 });
let layer2 = prefs.load('pp.bindings2', { ...DEFAULT_LAYER2 });
let settings = { ...DEFAULT_SETTINGS, ...prefs.load('pp.settings', {}) };

/**
 * Version 0.6.0 added the letters A to D to the default mapping. A mapping saved by an older
 * version gets them once, only where the letter is still free; nothing learned is replaced.
 */
(function addLetterDefaults() {
  if (prefs.load('pp.defaultsRev', 1) >= 2) return;
  if (localStorage.getItem('pp.bindings') !== null) {
    const added = LETTER_KEYS.filter((k) => !(k in layer1));
    for (const k of added) layer1[k] = DEFAULT_LAYER1[k];
    for (const k of added) if (k in DEFAULT_LAYER2 && !(k in layer2)) layer2[k] = DEFAULT_LAYER2[k];
    prefs.save('pp.bindings', layer1);
    prefs.save('pp.bindings2', layer2);
  }
  prefs.save('pp.defaultsRev', 2);
})();

// IndexedDB keeps the audio files on the device, so a page reload or a restart
// of the browser does not lose the setlist.
const DB_NAME = 'pedal-player';
const DB_STORE = 'tracks';
const dbPromise = new Promise((resolve, reject) => {
  const req = indexedDB.open(DB_NAME, 1);
  req.onupgradeneeded = () => req.result.createObjectStore(DB_STORE, { keyPath: 'id' });
  req.onsuccess = () => resolve(req.result);
  req.onerror = () => reject(req.error);
});

function dbRun(mode, fn) {
  return dbPromise.then(
    (db) =>
      new Promise((resolve, reject) => {
        const t = db.transaction(DB_STORE, mode);
        const req = fn(t.objectStore(DB_STORE));
        let result;
        if (req) req.onsuccess = () => (result = req.result);
        t.oncomplete = () => resolve(result);
        t.onerror = () => reject(t.error);
        t.onabort = () => reject(t.error);
      })
  );
}

// ---------- 3. Audio engine ----------

/** @type {{id:string, name:string, url:string, broken?:boolean}[]} in setlist order */
let tracks = [];
let current = 0; // index of the selected ("cued") track
let ctx = null; // AudioContext
const voices = new Map(); // track id -> voice

function setCurrent(i) {
  current = i;
  // Remembered, so a reload or a restarted browser comes back to the same track.
  prefs.save('pp.current', tracks[i] ? tracks[i].id : null);
}

function ensureCtx() {
  if (!ctx) {
    const AC = window.AudioContext || window.webkitAudioContext;
    ctx = new AC({ latencyHint: 'playback' });
    ctx.onstatechange = () => {
      // The system can suspend or "interrupt" the context (phone call, other app).
      if (ctx.state !== 'running') ctx.resume().catch(() => {});
      renderStatus();
    };
  }
  // Browsers start the context "suspended" until a user gesture; a key press counts.
  if (ctx.state !== 'running') ctx.resume().catch(() => {});
  return ctx;
}

// A voice routes one <audio> element through its own gain node. The gain node
// does the fades on the audio thread, so fades stay smooth even when the page
// is busy, and they also work on iOS, where <audio>.volume cannot be changed.
function voiceFor(track) {
  let v = voices.get(track.id);
  if (v) return v;
  ensureCtx();
  const audio = new Audio();
  audio.preload = 'auto';
  audio.src = track.url;
  const source = ctx.createMediaElementSource(audio);
  const gain = ctx.createGain();
  source.connect(gain);
  gain.connect(ctx.destination);
  v = { track, audio, source, gain, fading: false, token: 0, timer: null, lastTime: 0, stalledSince: 0, stallReported: false, retried: false };
  audio.addEventListener('ended', () => onEnded(v));
  audio.addEventListener('loadedmetadata', render);
  audio.addEventListener('error', () => onVoiceError(v));
  voices.set(track.id, v);
  return v;
}

function dropVoice(trackId) {
  const v = voices.get(trackId);
  if (!v) return;
  v.token++;
  clearTimeout(v.timer);
  v.audio.pause();
  v.audio.removeAttribute('src');
  v.audio.load();
  v.source.disconnect();
  v.gain.disconnect();
  voices.delete(trackId);
}

/**
 * Keep audio elements only for the selected track and the one after it (and for
 * anything that is playing). Many large elements at once can exhaust the memory of
 * a phone browser, and a ready element is all Play needs.
 */
function syncVoices() {
  if (!ctx) return;
  const keep = new Set([tracks[current]?.id, tracks[current + 1]?.id]);
  for (const [id, v] of [...voices]) {
    if (!keep.has(id) && !isPlaying(v) && !v.fading) dropVoice(id);
  }
  for (const id of keep) {
    const t = tracks.find((x) => x.id === id);
    if (t && !t.broken) voiceFor(t);
  }
}

const isPlaying = (v) => !!v && !v.audio.paused && !v.audio.ended;

/**
 * Move the gain of a voice to `target` over `seconds`. `from` sets the start value
 * explicitly; it is needed when the gain was just set in the same moment (a fade-in
 * starts from 0), because the audio thread has not applied that value yet and
 * `gain.value` would still return the old one. With `equalPower` the curve follows a
 * quarter sine or cosine, so that the old and the new track of a crossfade together keep
 * the same loudness (linear ramps would dip by about 3 dB in the middle).
 */
function rampGain(v, target, seconds, from, equalPower) {
  const g = v.gain.gain;
  const now = ctx.currentTime;
  g.cancelScheduledValues(now);
  const start = from ?? g.value;
  g.setValueAtTime(start, now);
  if (seconds <= 0) {
    g.setValueAtTime(target, now);
    return;
  }
  if (!equalPower) {
    g.linearRampToValueAtTime(target, now + seconds);
    return;
  }
  const steps = 32; // many short linear segments approximate the curve and stay cancelable
  for (let i = 1; i <= steps; i++) {
    const t = i / steps;
    const value = target < start ? target + (start - target) * Math.cos((t * Math.PI) / 2) : start + (target - start) * Math.sin((t * Math.PI) / 2);
    g.linearRampToValueAtTime(value, now + seconds * t);
  }
}

function resetPosition(v) {
  try {
    v.audio.currentTime = 0;
  } catch {
    /* metadata not loaded: playback starts at 0 anyway */
  }
}

/**
 * Start or resume a voice; every other voice that plays and does not fade stops.
 * `fadeInOverride` (seconds) forces a fade-in, used by the "Play with fade-in" action and by crossfades
 * (which pass the same length as `crossfadeSeconds`).
 * Without it the "Fade-in" setting applies, and only to a track that starts at 0:00.
 */
function startVoice(v, fromStart, fadeInOverride, crossfadeSeconds) {
  // With crossfadeSeconds the other voice fades out over that time instead of stopping at once.
  for (const other of voices.values()) {
    if (other !== v && isPlaying(other) && !other.fading) silenceVoice(other, crossfadeSeconds ?? 0.05, true, undefined, crossfadeSeconds != null);
  }
  clearTimeout(v.timer);
  v.token++;
  v.fading = false;
  if (fromStart) resetPosition(v);
  const fadeIn = fadeInOverride ?? settings.fadeInSeconds;
  const fades = fadeInOverride != null ? fadeIn > 0 : fadeIn > 0 && v.audio.currentTime < 0.05;
  if (fades) rampGain(v, 1, fadeIn, 0, crossfadeSeconds != null);
  else rampGain(v, 1, 0.02);
  const p = v.audio.play();
  if (p) p.catch((err) => reportError(tr(`Playback of "${v.track.name}" was blocked. Tap the screen or press a pedal`, `Wiedergabe von „${v.track.name}“ wurde blockiert. Bildschirm antippen oder Pedal drücken`), err));
  updateMediaSession();
}

/**
 * Bring the gain of a voice to 0 over `seconds`, then pause it.
 * `reset` moves it back to the start. The token makes sure that a later start
 * of the same voice is not paused by this (older) timer.
 */
function silenceVoice(v, seconds, reset, onDone, equalPower) {
  clearTimeout(v.timer);
  const token = ++v.token;
  const dur = Math.max(seconds, 0.03);
  v.fading = seconds > 0.1;
  rampGain(v, 0, dur, undefined, equalPower);
  v.timer = setTimeout(() => {
    if (v.token !== token) return;
    v.audio.pause();
    if (reset) resetPosition(v);
    v.fading = false;
    // The gain stays at 0 here on purpose. Setting it back to 1 right after pause() would let the
    // tail of audio that is still in the output buffer play at full volume: an audible plop.
    // startVoice() raises it again with a short ramp.
    if (onDone) onDone();
    render();
  }, dur * 1000 + 30);
}

function onEnded(v) {
  v.fading = false;
  resetPosition(v);
  // Natural end of the selected track with "next track automatically" on (and no crossfade that
  // already did it): start the next track at once.
  if (settings.autoAdvance === 'on' && v.track === tracks[current] && ![...voices.values()].some(isPlaying) && current < tracks.length - 1) {
    advance(undefined);
    render();
    return;
  }
  afterStop(v);
  render();
}

/** Selects the next track and starts it; with `crossfadeSeconds` the playing track fades out meanwhile. */
function advance(crossfadeSeconds) {
  setCurrent(current + 1);
  syncVoices();
  const v = currentVoice();
  if (!v) return;
  logKey(`automatic next track: ${escapeHtml(v.track.name)}${crossfadeSeconds ? ` with a crossfade of ${crossfadeSeconds} s` : ''}`);
  startVoice(v, true, crossfadeSeconds, crossfadeSeconds);
  flash(`⏭ ${tr('Next track (automatic)', 'Nächster Titel (automatisch)')}`);
}

/**
 * Every 100 ms: with automatic next track and crossfade both on, start the next track one crossfade
 * length before the end of the playing one (at most half of a short track).
 */
function autoAdvanceTick() {
  if (settings.autoAdvance !== 'on' || settings.crossfade !== 'on') return;
  const v = activeVoice();
  if (!v || v.track !== tracks[current] || current >= tracks.length - 1) return;
  const duration = v.audio.duration;
  if (!isFinite(duration) || duration <= 0) return;
  const crossfade = Math.min(settings.crossfadeSeconds, duration / 2);
  const remaining = duration - v.audio.currentTime;
  if (remaining > 0 && remaining <= crossfade) advance(crossfade);
}

/** After a track ended or was faded out: optionally select the next one. */
function afterStop(v) {
  if (settings.afterStop !== 'cueNext') return;
  if (tracks[current] !== v.track) return;
  if ([...voices.values()].some(isPlaying)) return;
  if (current < tracks.length - 1) setCurrent(current + 1);
  syncVoices();
}

/** One silent retry after a playback error; after that the track is marked as broken. */
function onVoiceError(v) {
  const pos = v.audio.currentTime || 0;
  const wasPlaying = !v.audio.paused;
  if (!v.retried) {
    v.retried = true;
    logKey(`retrying "${escapeHtml(v.track.name)}" after an audio error`);
    v.audio.src = v.track.url;
    v.audio.load();
    v.audio.addEventListener(
      'loadedmetadata',
      () => {
        try {
          v.audio.currentTime = pos;
        } catch {
          /* ignore */
        }
        if (wasPlaying) v.audio.play().catch(() => {});
      },
      { once: true }
    );
    return;
  }
  v.track.broken = true;
  reportError(tr(`Cannot play "${v.track.name}"`, `„${v.track.name}“ lässt sich nicht abspielen`), v.audio.error, true);
  render();
}

/**
 * Watchdog, once per second. A track that should be playing but whose position does
 * not move is poked (resume the audio engine, call play again); after 4 s a visible
 * warning appears, so a silent failure never goes unnoticed on stage.
 */
function watchdog() {
  const playing = [...voices.values()].filter(isPlaying);
  if (playing.length && ctx && ctx.state !== 'running') {
    ctx.resume().catch(() => {});
    reportError(tr('AUDIO ENGINE PAUSED. Tap the screen or press a pedal', 'AUDIO ANGEHALTEN. Bildschirm antippen oder Pedal drücken'), null, true);
  }
  for (const v of playing) {
    const t = v.audio.currentTime;
    if (t !== v.lastTime) {
      v.lastTime = t;
      v.stalledSince = 0;
      v.stallReported = false;
      continue;
    }
    if (!v.stalledSince) v.stalledSince = Date.now();
    const stalled = Date.now() - v.stalledSince;
    if (stalled > 1500 && !v.audio.seeking) {
      if (ctx && ctx.state !== 'running') ctx.resume().catch(() => {});
      v.audio.play().catch(() => {});
    }
    if (stalled > 4000 && !v.stallReported) {
      v.stallReported = true;
      reportError(tr(`Audio stalled: "${v.track.name}"`, `Ton hängt: „${v.track.name}“`), null, true);
    }
  }
  for (const v of voices.values()) if (!isPlaying(v)) v.stalledSince = 0;
}

// ---------- 4. Player actions ----------

const currentVoice = () => (tracks[current] && !tracks[current].broken ? voiceFor(tracks[current]) : null);
const activeVoice = () => [...voices.values()].find((v) => isPlaying(v) && !v.fading) || null;
const fadingVoice = () => [...voices.values()].find((v) => isPlaying(v) && v.fading) || null;

function move(delta) {
  if (!tracks.length) return tr('no tracks', 'keine Titel');
  const target = Math.min(tracks.length - 1, Math.max(0, current + delta));
  if (target === current) return delta > 0 ? tr('last track', 'letzter Titel') : tr('first track', 'erster Titel');
  const old = voices.get(tracks[current].id);
  const wasPlaying = isPlaying(old) && !old.fading;
  if (old && !isPlaying(old)) resetPosition(old); // a paused track starts fresh next time
  setCurrent(target);
  syncVoices();
  if (settings.nextWhilePlaying === 'switch' && wasPlaying) {
    const v = currentVoice();
    const cf = settings.crossfade === 'on' ? settings.crossfadeSeconds : undefined;
    if (v) startVoice(v, true, cf, cf);
  }
}

// ----- Pedal layers -----
let layer = 1; // 1 or 2, set by "layerToggle"
let layerOnce = false; // set by "layerOnce"; ends with the next pedal press
let layerTimer = null;
const effectiveLayer = () => (layerOnce || layer === 2 ? 2 : 1);

function armLayerTimer() {
  clearTimeout(layerTimer);
  if ((layer === 2 || layerOnce) && settings.layerTimeoutSec > 0) {
    layerTimer = setTimeout(() => {
      layer = 1;
      layerOnce = false;
      flash(tr('Back to layer 1', 'Zurück zu Ebene 1'));
      renderStatus();
    }, settings.layerTimeoutSec * 1000);
  }
}

const actions = {
  play() {
    const v = currentVoice();
    if (!v) return tracks.length ? tr('track not playable', 'Titel nicht abspielbar') : tr('no tracks', 'keine Titel');
    if (isPlaying(v) && !v.fading) return tr('already playing', 'spielt schon');
    startVoice(v, false); // during a fade: cancels the fade
  },
  fadeIn() {
    const v = currentVoice();
    if (!v) return tracks.length ? tr('track not playable', 'Titel nicht abspielbar') : tr('no tracks', 'keine Titel');
    if (isPlaying(v) && !v.fading) return tr('already playing', 'spielt schon');
    // Duration: the fade-in setting, or the fade-out duration when the fade-in setting is 0.
    startVoice(v, false, settings.fadeInSeconds > 0 ? settings.fadeInSeconds : settings.fadeSeconds);
  },
  playPause() {
    const v = currentVoice();
    if (!v) return tracks.length ? tr('track not playable', 'Titel nicht abspielbar') : tr('no tracks', 'keine Titel');
    if (isPlaying(v) && !v.fading) {
      silenceVoice(v, 0.03, false);
      return tr('paused', 'pausiert');
    }
    startVoice(v, false);
  },
  fadeOut() {
    const v = activeVoice();
    if (v) {
      silenceVoice(v, settings.fadeSeconds, true, () => afterStop(v));
      return;
    }
    const f = fadingVoice(); // second press during a fade: stop at once
    if (f) {
      silenceVoice(f, 0.03, true, () => afterStop(f));
      return tr('stopped', 'gestoppt');
    }
    return tr('nothing playing', 'nichts spielt');
  },
  stop() {
    for (const v of voices.values()) if (isPlaying(v)) silenceVoice(v, 0.03, true);
  },
  next: () => move(+1),
  prev: () => move(-1),
  restart() {
    const v = currentVoice();
    if (!v) return tracks.length ? tr('track not playable', 'Titel nicht abspielbar') : tr('no tracks', 'keine Titel');
    startVoice(v, true);
  },
  layerToggle() {
    layerOnce = false;
    layer = layer === 1 ? 2 : 1;
    armLayerTimer();
    return tr(`layer ${layer}`, `Ebene ${layer}`);
  },
  layerOnce() {
    layerOnce = true;
    armLayerTimer();
    return tr('next press: layer 2', 'nächster Tritt: Ebene 2');
  },
};

const lastFired = new Map(); // combination -> time, for the repeat filter

function runAction(actionId, source, note2) {
  const action = ACTION_BY_ID[actionId];
  if (!action) return;
  let note;
  try {
    ensureCtx();
    note = actions[actionId]();
  } catch (e) {
    reportError(tr(`Action "${action.short}" failed`, `Aktion „${action.shortDe}“ fehlgeschlagen`), e);
  }
  flash(`${action.sym} ${aShort(action)}${note ? ` (${note})` : ''}`);
  logKey(`→ ${action.label}${note ? ` (${note})` : ''}${note2 || ''}`, source);
  render();
}

// ---------- 5. Pedal input ----------

const keyId = (e) => e.code || e.key;
const comboId = (keys) => [...keys].sort().join('+');
const allCombos = () => [...Object.keys(layer1), ...Object.keys(layer2)];
const hasCombo = (id) => id in layer1 || id in layer2;
let chordStarters = new Set(); // keys that are part of a multi-pedal binding in any layer
let knownKeys = new Set(); // keys that appear in any binding

function rebuildKeySets() {
  const combos = allCombos();
  knownKeys = new Set(combos.flatMap((b) => b.split('+')));
  chordStarters = new Set(combos.filter((b) => b.includes('+')).flatMap((b) => b.split('+')));
}

/** Layer 2 overrides layer 1; inputs that layer 2 does not list keep their layer 1 action. */
function resolveAction(combo) {
  if (effectiveLayer() === 2 && layer2[combo]) return layer2[combo];
  return layer1[combo];
}

let pending = null; // {keys:Set, timer} while waiting for a possible second pedal
let learning = null; // {actionId, layerNo, keys:Set, timer} while a pedal is learned
let editLayer = 1; // layer shown and edited in the mapping table
let lastSignal = 0;

function isEditable(el) {
  return el && (el.tagName === 'INPUT' || el.tagName === 'SELECT' || el.tagName === 'TEXTAREA');
}

function fireBinding(id) {
  const now = performance.now();
  if (now - (lastFired.get(id) || 0) < settings.debounceMs) {
    logKey(`(ignored repeat of ${id})`);
    return;
  }
  lastFired.set(id, now);
  const used = effectiveLayer();
  const actionId = resolveAction(id);
  // "Layer 2 for the next press" ends with any press, mapped or not.
  if (layerOnce && actionId !== 'layerOnce') layerOnce = false;
  if (!actionId) {
    flash(tr(`Unmapped: ${id}`, `Nicht belegt: ${id}`));
    logKey(`(no action mapped to ${id})`);
    renderStatus();
    return;
  }
  runAction(actionId, 'pedal', used === 2 ? ' [layer 2]' : '');
  armLayerTimer();
}

function resolvePending() {
  const p = pending;
  pending = null;
  if (!p) return;
  const id = comboId(p.keys);
  if (p.keys.size === 1 || hasCombo(id)) fireBinding(id);
  else logKey(`(no action mapped to ${id})`);
}

function onKeyDown(e) {
  // Typing into a setting (setup only). In show mode a field that still has the focus must never
  // take a pedal key: an arrow key would change a setting instead of the track.
  if (isEditable(e.target) && !learning) {
    if (!document.body.classList.contains('show')) return;
    e.target.blur();
  }
  const k = keyId(e);
  lastSignal = Date.now();
  logKey(`down <b>${escapeHtml(k)}</b>${e.repeat ? ' (auto-repeat)' : ''}`);
  if (ctx && ctx.state !== 'running') ctx.resume().catch(() => {}); // a key press counts as a user gesture
  renderStatus();

  if (learning) {
    e.preventDefault();
    if (k === 'Escape') return stopLearn(false);
    if (e.repeat) return;
    learning.keys.add(k);
    $('#learn-keys').textContent = comboId(learning.keys);
    clearTimeout(learning.timer);
    learning.timer = setTimeout(() => stopLearn(true), Math.max(300, settings.chordMs * 3));
    return;
  }

  if (!knownKeys.has(k)) {
    // In show mode every other key is swallowed too, so nothing can navigate away.
    if (document.body.classList.contains('show')) e.preventDefault();
    return;
  }
  e.preventDefault(); // no scrolling, no click on a focused button
  if (e.repeat) return;

  if (pending) {
    pending.keys.add(k);
    if (hasCombo(comboId(pending.keys))) {
      clearTimeout(pending.timer);
      resolvePending();
    }
    return;
  }
  if (!chordStarters.has(k)) {
    fireBinding(k); // not part of any multi-pedal binding: act without delay
    return;
  }
  pending = { keys: new Set([k]), timer: setTimeout(resolvePending, settings.chordMs) };
}

// The handler is wrapped so that an unexpected error can never stop the pedal from working.
window.addEventListener(
  'keydown',
  (e) => {
    try {
      onKeyDown(e);
    } catch (err) {
      reportError(tr('Pedal handler error', 'Fehler bei der Pedal-Verarbeitung'), err);
    }
  },
  true
);

window.addEventListener(
  'keyup',
  (e) => {
    if (isEditable(e.target) && !document.body.classList.contains('show')) return;
    if (knownKeys.has(keyId(e)) || document.body.classList.contains('show')) e.preventDefault();
  },
  true
);

function startLearn(actionId) {
  document.activeElement?.blur();
  learning = { actionId, layerNo: editLayer, keys: new Set(), timer: null };
  $('#learn-title').textContent = tr(`Layer ${editLayer}: press the pedal(s) for “${ACTION_BY_ID[actionId].short}”`, `Ebene ${editLayer}: Pedal(e) drücken für „${ACTION_BY_ID[actionId].shortDe}“`);
  $('#learn-keys').textContent = tr('waiting …', 'warte …');
  $('#learn-overlay').hidden = false;
}

function stopLearn(save) {
  if (!learning) return;
  clearTimeout(learning.timer);
  if (save && learning.keys.size) {
    const id = comboId(learning.keys);
    if (learning.layerNo === 1) {
      layer1[id] = learning.actionId;
      prefs.save('pp.bindings', layer1);
    } else {
      layer2[id] = learning.actionId;
      prefs.save('pp.bindings2', layer2);
    }
    rebuildKeySets();
    flash(tr(`Learned ${id} (layer ${learning.layerNo})`, `Gelernt: ${id} (Ebene ${learning.layerNo})`));
  }
  learning = null;
  $('#learn-overlay').hidden = true;
  renderMapping();
}

const keylog = [];
function logKey(html, source) {
  const t = new Date();
  const stamp = `${t.toLocaleTimeString()}.${String(t.getMilliseconds()).padStart(3, '0')}`;
  keylog.unshift(`${stamp} ${source === 'screen' ? '[screen] ' : ''}${html}`);
  keylog.length = Math.min(keylog.length, 40);
  const el = $('#keylog');
  if (el && el.offsetParent !== null) el.innerHTML = keylog.map((l) => `<li>${l}</li>`).join('');
}

// ---------- 6. Rendering, pre-show check, page setup ----------

const fmt = (s) => {
  if (!isFinite(s) || s < 0) s = 0;
  const m = Math.floor(s / 60);
  return `${m}:${String(Math.floor(s % 60)).padStart(2, '0')}`;
};
const escapeHtml = (s) =>
  String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);

let flashTimer = null;
function flash(text) {
  const el = $('#flash');
  el.textContent = text;
  el.classList.add('on');
  clearTimeout(flashTimer);
  flashTimer = setTimeout(() => el.classList.remove('on'), 1000);
}

function renderNow() {
  const shown = activeVoice() || fadingVoice() || (tracks[current] ? voices.get(tracks[current].id) : null);
  const stateEl = $('#now-state');
  let state = 'stopped';
  if (shown && isPlaying(shown)) state = shown.fading ? 'fading' : 'playing';
  else if (shown && shown.audio.currentTime > 0.05) state = 'paused';
  stateEl.className = `state state-${state}`;
  stateEl.textContent = { fading: tr('FADING OUT', 'BLENDET AUS'), playing: tr('PLAYING', 'SPIELT'), paused: tr('PAUSED', 'PAUSE'), stopped: tr('STOPPED', 'GESTOPPT') }[state];

  const playingOther = shown && tracks[current] && shown.track !== tracks[current];
  const title = shown ? shown.track.name : tracks[current]?.name || tr('No tracks loaded', 'Keine Titel geladen');
  if ($('#now-title').textContent !== title) $('#now-title').textContent = title;
  const a = shown?.audio;
  const dur = a && isFinite(a.duration) ? a.duration : 0;
  const pos = a ? a.currentTime : 0;
  $('#now-elapsed').textContent = fmt(pos);
  $('#now-remaining').textContent = `-${fmt(dur - pos)}`;
  $('#now-progress-bar').style.width = dur ? `${(100 * pos) / dur}%` : '0';
  $('#now-progress-bar').style.background = `var(--${state === 'fading' ? 'fade' : state === 'paused' ? 'pause' : 'play'})`;
  const nextTrack = playingOther ? tracks[current] : tracks[current + 1];
  $('#now-next').textContent = `${playingOther ? tr('Selected', 'Gewählt') : tr('Next', 'Weiter')}: ${nextTrack ? nextTrack.name : '–'}`;
  $('#now-position').textContent = tracks.length ? tr(`Track ${current + 1} of ${tracks.length}`, `Titel ${current + 1} von ${tracks.length}`) : '';

  const eff = effectiveLayer();
  document.body.classList.toggle('layer2', eff === 2);
  const badge = $('#now-layer');
  badge.hidden = eff !== 2;
  badge.textContent = layerOnce ? tr('LAYER 2 · next press', 'EBENE 2 · nächster Tritt') : tr('LAYER 2', 'EBENE 2');
}

function renderQueue() {
  $('#queue').innerHTML = tracks
    .slice(current, current + 3)
    .map((t, i) => `<li class="${i === 0 ? 'cur' : ''}">${current + i + 1}. ${escapeHtml(t.name)}${t.broken ? ' ⚠' : ''}</li>`)
    .join('');
}

function renderPlaylist() {
  const el = $('#playlist');
  if (!tracks.length) {
    el.innerHTML = `<li class="empty">${tr('No tracks yet. Use "Add audio files".', 'Noch keine Titel. „Audiodateien hinzufügen“ benutzen.')}</li>`;
    return;
  }
  el.innerHTML = tracks
    .map((t, i) => {
      const v = voices.get(t.id);
      const d = v && isFinite(v.audio.duration) ? fmt(v.audio.duration) : '';
      const cls = [i === current ? 'current' : '', isPlaying(v) ? 'playing' : '', t.broken ? 'broken' : ''].join(' ');
      return `<li class="${cls}" data-i="${i}">
        <span class="num">${i + 1}</span><span class="name">${escapeHtml(t.name)}${t.broken ? tr(' ⚠ not playable', ' ⚠ nicht abspielbar') : ''}</span><span class="dur">${d}</span>
        <span class="edit setup-only"><button class="small" data-op="up">↑</button><button class="small" data-op="down">↓</button>
        <button class="small" data-op="del">✕</button></span></li>`;
    })
    .join('');
}

function renderPads() {
  $('#pads').innerHTML = PAD_ORDER.map((id) => {
    const a = ACTION_BY_ID[id];
    return `<button data-action="${id}"><span class="sym">${a.sym}</span>${aShort(a)}</button>`;
  }).join('');
}

function renderMapping() {
  const map = editLayer === 1 ? layer1 : layer2;
  const rows = ACTIONS.map((a) => {
    const keys = Object.entries(map)
      .filter(([, act]) => act === a.id)
      .map(([k]) => `<span class="key">${escapeHtml(k)}<button data-unbind="${escapeHtml(k)}" title="${tr('Remove', 'Entfernen')}">✕</button></span>`)
      .join('');
    return `<tr><td>${a.sym} ${aLabel(a)}</td><td>${keys || `<span class="hint">${tr('none', 'keine')}</span>`}
      <button class="small" data-learn="${a.id}">${tr('Learn', 'Lernen')}</button></td></tr>`;
  });
  $('#mapping').innerHTML = `<div class="tabs">
      <button data-edit-layer="1" class="${editLayer === 1 ? 'on' : ''}">${tr('Layer 1', 'Ebene 1')}</button>
      <button data-edit-layer="2" class="${editLayer === 2 ? 'on' : ''}">${tr('Layer 2', 'Ebene 2')}</button></div>
    <table>${rows.join('')}</table>`;
}

function setChip(id, text, cls) {
  const el = $(id);
  el.textContent = text;
  el.className = `chip ${cls || ''}`;
}

/** The audio context state in words. */
const ctxStateText = () =>
  ({ running: tr('running', 'läuft'), suspended: tr('suspended', 'angehalten'), interrupted: tr('interrupted', 'unterbrochen'), closed: tr('closed', 'geschlossen') })[ctx.state] || ctx.state;

let wakeLock = null;
let battery = null;
let storagePersisted = null;

function renderStatus() {
  if (!ctx) setChip('#chip-audio', tr('Audio: not started', 'Audio: noch nicht gestartet'), 'warn');
  else if (ctx.state === 'running') setChip('#chip-audio', tr('Audio: ready', 'Audio: bereit'), 'ok');
  else setChip('#chip-audio', tr(`Audio: ${ctxStateText()}. Tap or press a pedal`, `Audio: ${ctxStateText()}. Antippen oder Pedal drücken`), 'bad');

  const show = document.body.classList.contains('show');
  if (!('wakeLock' in navigator)) setChip('#chip-wake', tr('Screen: no wake lock, switch auto-lock off', 'Bildschirm: keine Dauer-an-Funktion, Auto-Sperre ausschalten'), 'warn');
  else if (wakeLock) setChip('#chip-wake', tr('Screen stays on', 'Bildschirm bleibt an'), 'ok');
  else setChip('#chip-wake', show ? tr('Screen may turn off!', 'Bildschirm kann ausgehen!') : tr('Screen: free', 'Bildschirm: frei'), show ? 'bad' : '');

  if (!lastSignal) setChip('#chip-pedal', tr('Pedal: no signal', 'Pedal: kein Signal'), 'warn');
  else {
    const ago = Math.round((Date.now() - lastSignal) / 1000);
    setChip('#chip-pedal', tr(`Pedal: ${ago < 2 ? 'signal just now' : `last signal ${ago}s ago`}`, `Pedal: ${ago < 2 ? 'Signal gerade eben' : `letztes Signal vor ${ago} s`}`), 'ok');
  }

  const eff = effectiveLayer();
  setChip('#chip-layer', eff === 2 ? (layerOnce ? tr('LAYER 2 · next press', 'EBENE 2 · nächster Tritt') : tr('LAYER 2', 'EBENE 2')) : tr('Layer 1', 'Ebene 1'), eff === 2 ? 'layer2' : '');

  const bat = $('#chip-battery');
  if (battery && !battery.charging && battery.level < 0.3) {
    bat.hidden = false;
    setChip('#chip-battery', tr(`Battery ${Math.round(battery.level * 100)}%`, `Akku ${Math.round(battery.level * 100)} %`), battery.level < 0.15 ? 'bad' : 'warn');
  } else {
    bat.hidden = true;
  }
}

/** Pre-show check: every entry is true (ok), 'warn' (look at it) or false (can stop the show). */
function preflightItems() {
  const items = [];
  const add = (state, text, detail) => items.push({ state, text, detail });
  add(ctx ? (ctx.state === 'running' ? true : false) : 'warn', tr('Audio engine', 'Audio-Wiedergabe'), ctx ? ctxStateText() : tr('starts with the first tap or key; press a pedal to test', 'startet beim ersten Tippen oder Tastendruck; zum Testen ein Pedal drücken'));
  const broken = tracks.filter((t) => t.broken).length;
  add(tracks.length ? (broken ? false : true) : false, tr(`Tracks loaded: ${tracks.length}`, `Titel geladen: ${tracks.length}`), broken ? tr(`${broken} not playable`, `${broken} nicht abspielbar`) : tracks.length ? '' : tr('add audio files', 'Audiodateien hinzufügen'));
  add(storagePersisted === true ? true : 'warn', tr('Tracks stored persistently', 'Titel dauerhaft gespeichert'), storagePersisted === true ? '' : tr('the browser may delete the files when space is low; installing the app helps', 'der Browser kann die Dateien bei wenig Speicher löschen; Installation als App hilft'));
  add(navigator.serviceWorker?.controller ? true : 'warn', tr('App available offline', 'App auch offline verfügbar'), navigator.serviceWorker?.controller ? '' : tr('open the page once with a network, then reload', 'Seite einmal mit Netz öffnen, dann neu laden'));
  add(lastSignal ? true : 'warn', tr('Pedal signal received', 'Pedal-Signal empfangen'), lastSignal ? '' : tr('press a pedal and watch this entry', 'Pedal drücken und diesen Eintrag beobachten'));
  add(wakeLock ? true : 'warn', tr('Screen kept on', 'Bildschirm bleibt an'), wakeLock ? '' : tr('starts with show mode; otherwise switch auto-lock off', 'startet mit dem Show-Modus; sonst Auto-Sperre ausschalten'));
  const standalone = window.matchMedia?.('(display-mode: standalone)').matches || window.matchMedia?.('(display-mode: fullscreen)').matches || navigator.standalone;
  add(standalone ? true : 'warn', tr('Opened as an installed app', 'Als installierte App geöffnet'), standalone ? '' : tr('add the page to the home screen for full screen', 'Seite zum Startbildschirm hinzufügen für Vollbild'));
  if (battery) add(battery.charging || battery.level >= 0.5 ? true : battery.level < 0.2 ? false : 'warn', tr(`Battery ${Math.round(battery.level * 100)}%${battery.charging ? ' (charging)' : ''}`, `Akku ${Math.round(battery.level * 100)} %${battery.charging ? ' (lädt)' : ''}`), '');
  return items;
}

function renderPreflight() {
  $('#preflight').innerHTML = preflightItems()
    .map((i) => {
      const cls = i.state === true ? 'ok' : i.state === 'warn' ? 'warn' : 'bad';
      const ico = i.state === true ? '✓' : i.state === 'warn' ? '!' : '✕';
      return `<li class="${cls}"><span class="ico">${ico}</span><span>${escapeHtml(i.text)}${i.detail ? `<span class="detail">${escapeHtml(i.detail)}</span>` : ''}</span></li>`;
    })
    .join('');
}

let renderQueued = false;
function render() {
  if (renderQueued) return;
  renderQueued = true;
  requestAnimationFrame(() => {
    renderQueued = false;
    renderNow();
    renderQueue();
    renderPlaylist();
    renderStatus();
  });
}

async function requestWakeLock() {
  if (!('wakeLock' in navigator) || wakeLock) return;
  try {
    wakeLock = await navigator.wakeLock.request('screen');
    wakeLock.addEventListener('release', () => {
      wakeLock = null;
      renderStatus();
      // Take it again as soon as the system allows (it is released when the page is hidden).
      if (document.body.classList.contains('show') && document.visibilityState === 'visible') setTimeout(requestWakeLock, 500);
    });
  } catch (e) {
    reportError(tr('The screen could not be kept on', 'Der Bildschirm konnte nicht dauerhaft eingeschaltet bleiben'), e);
  }
  renderStatus();
}

const modeButtonText = () =>
  document.body.classList.contains('show') ? tr('Hold to leave show mode', 'Gedrückt halten zum Beenden') : tr('Start show mode', 'Show-Modus starten');

function setShowMode(on) {
  if (on) {
    const bad = preflightItems().filter((i) => i.state === false);
    if (bad.length && !confirm(tr(`Pre-show check found problems:\n\n${bad.map((i) => `• ${i.text}${i.detail ? ` (${i.detail})` : ''}`).join('\n')}\n\nStart show mode anyway?`, `Der Vorab-Check hat Probleme gefunden:\n\n${bad.map((i) => `• ${i.text}${i.detail ? ` (${i.detail})` : ''}`).join('\n')}\n\nShow-Modus trotzdem starten?`))) return;
  }
  document.body.classList.toggle('show', on);
  $('#btn-mode').textContent = modeButtonText();
  if (on) {
    ensureCtx();
    requestWakeLock();
    document.documentElement.requestFullscreen?.().catch(() => {});
    syncVoices();
  } else {
    wakeLock?.release();
    wakeLock = null;
    if (document.fullscreenElement) document.exitFullscreen?.().catch(() => {});
    renderPreflight();
  }
  document.activeElement?.blur();
  prefs.save('pp.show', on);
  render();
}

let errorTimer = null;
function reportError(message, err, sticky) {
  console.error(message, err);
  const el = $('#error-banner');
  el.textContent = `${message}${err?.message ? `: ${err.message}` : ''}`;
  el.hidden = false;
  clearTimeout(errorTimer);
  errorTimer = setTimeout(() => (el.hidden = true), sticky ? 15000 : 8000);
}

function updateMediaSession() {
  if (!('mediaSession' in navigator)) return;
  const t = tracks[current];
  if (t && window.MediaMetadata) navigator.mediaSession.metadata = new MediaMetadata({ title: t.name, artist: 'Pedal Player' });
}

function setupMediaSession() {
  if (!('mediaSession' in navigator)) return;
  // Media keys (headsets, lock screen, pedals in a media-key mode) also work.
  const handlers = { play: 'play', pause: 'playPause', nexttrack: 'next', previoustrack: 'prev', stop: 'stop' };
  for (const [evt, act] of Object.entries(handlers)) {
    try {
      navigator.mediaSession.setActionHandler(evt, () => runAction(act, 'media key'));
    } catch {
      /* this media action is not supported by the browser */
    }
  }
}

// --- Setlist editing ---

function saveOrder() {
  prefs.save('pp.order', tracks.map((t) => t.id));
}

/** Loads the first bytes of a file in a throw-away audio element: can this browser play it? */
function probePlayable(file) {
  return new Promise((resolve) => {
    const a = new Audio();
    const url = URL.createObjectURL(file);
    const done = (ok) => {
      clearTimeout(timer);
      a.removeAttribute('src');
      a.load();
      URL.revokeObjectURL(url);
      resolve(ok);
    };
    const timer = setTimeout(() => done(false), 10000);
    a.preload = 'metadata';
    a.onloadedmetadata = () => done(isFinite(a.duration) && a.duration > 0);
    a.onerror = () => done(false);
    a.src = url;
  });
}

async function addFiles(fileList) {
  const files = [...fileList].filter((f) => f.type.startsWith('audio/') || /\.(mp3|m4a|aac|wav|ogg|opus|flac)$/i.test(f.name));
  for (const f of files) {
    if (!(await probePlayable(f))) {
      reportError(tr(`"${f.name}" cannot be played by this browser and was not added`, `„${f.name}“ kann dieser Browser nicht abspielen; die Datei wurde nicht hinzugefügt`), null, true);
      continue;
    }
    const id = `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
    const name = f.name.replace(/\.[^.]+$/, '');
    try {
      await dbRun('readwrite', (s) => s.put({ id, name, blob: f }));
      tracks.push({ id, name, url: URL.createObjectURL(f) });
    } catch (e) {
      reportError(tr(`"${f.name}" could not be stored (storage full?)`, `„${f.name}“ konnte nicht gespeichert werden (Speicher voll?)`), e);
    }
  }
  saveOrder();
  await requestPersistence();
  syncVoices();
  render();
  renderPreflight();
}

async function requestPersistence() {
  try {
    if (navigator.storage?.persist) await navigator.storage.persist();
    if (navigator.storage?.persisted) storagePersisted = await navigator.storage.persisted();
  } catch {
    /* not supported */
  }
}

async function playlistOp(i, op) {
  const t = tracks[i];
  if (!t) return;
  const selectedId = tracks[current]?.id;
  if (op === 'up' && i > 0) [tracks[i - 1], tracks[i]] = [tracks[i], tracks[i - 1]];
  if (op === 'down' && i < tracks.length - 1) [tracks[i + 1], tracks[i]] = [tracks[i], tracks[i + 1]];
  if (op === 'del') {
    if (!confirm(tr(`Remove "${t.name}" from the setlist?`, `„${t.name}“ aus der Setlist entfernen?`))) return;
    dropVoice(t.id);
    URL.revokeObjectURL(t.url);
    tracks.splice(i, 1);
    await dbRun('readwrite', (s) => s.delete(t.id)).catch((e) => reportError(tr('Could not delete', 'Löschen fehlgeschlagen'), e));
  }
  const idx = tracks.findIndex((x) => x.id === selectedId);
  setCurrent(idx >= 0 ? idx : Math.min(current, Math.max(0, tracks.length - 1)));
  saveOrder();
  syncVoices();
  render();
}

async function loadTracks() {
  try {
    const rows = (await dbRun('readonly', (s) => s.getAll())) || [];
    const order = prefs.load('pp.order', []);
    rows.sort((a, b) => {
      const ia = order.indexOf(a.id), ib = order.indexOf(b.id);
      return (ia < 0 ? 1e9 : ia) - (ib < 0 ? 1e9 : ib);
    });
    tracks = rows.map((r) => ({ id: r.id, name: r.name, url: URL.createObjectURL(r.blob) }));
    const saved = prefs.load('pp.current', null);
    const idx = tracks.findIndex((t) => t.id === saved);
    current = idx >= 0 ? idx : 0;
  } catch (e) {
    reportError(tr('Stored tracks could not be loaded', 'Gespeicherte Titel konnten nicht geladen werden'), e);
  }
  render();
  renderPreflight();
}

// --- Settings form ---

function setupSettings() {
  for (const key of Object.keys(DEFAULT_SETTINGS)) {
    const el = $(`#set-${key}`);
    if (!el) continue;
    el.value = settings[key];
    el.addEventListener('change', () => {
      const num = typeof DEFAULT_SETTINGS[key] === 'number';
      const val = num ? parseFloat(el.value) : el.value;
      if (num && !isFinite(val)) return (el.value = settings[key]);
      settings[key] = val;
      prefs.save('pp.settings', settings);
      rebuildKeySets();
      el.blur(); // give the pedal keys back to the player
    });
  }
}

// --- Wiring ---

function setupModeButton() {
  const btn = $('#btn-mode');
  let holdTimer = null;
  const cancel = () => {
    clearTimeout(holdTimer);
    btn.classList.remove('holding');
    btn.textContent = modeButtonText();
  };
  btn.addEventListener('click', () => {
    if (!document.body.classList.contains('show')) setShowMode(true);
  });
  // In show mode the exit needs a 0.8 s hold, so a brushing touch cannot end the show setup.
  btn.addEventListener('pointerdown', () => {
    if (!document.body.classList.contains('show')) return;
    btn.classList.add('holding');
    btn.textContent = tr('Keep holding …', 'Weiter halten …');
    holdTimer = setTimeout(() => {
      cancel();
      setShowMode(false);
    }, 800);
  });
  for (const ev of ['pointerup', 'pointerleave', 'pointercancel']) btn.addEventListener(ev, cancel);
}

/** Language selector in the settings; switching redraws everything that holds text. */
function setupLanguage() {
  const sel = $('#set-lang');
  sel.value = langMode;
  sel.addEventListener('change', () => {
    langMode = sel.value;
    try {
      localStorage.setItem('pp.lang', langMode);
    } catch {
      /* not saved; applies until the page is closed */
    }
    applyLanguage();
    sel.blur();
  });
}

/** Redraws all texts in the current language. */
function applyLanguage() {
  applyStaticLanguage();
  $('#btn-mode').textContent = modeButtonText();
  renderPads();
  renderMapping();
  renderPreflight();
  render();
}

function init() {
  applyStaticLanguage();
  $('#btn-mode').textContent = modeButtonText();
  setupLanguage();
  renderPads();
  renderMapping();
  setupSettings();
  setupMediaSession();
  setupModeButton();
  rebuildKeySets();

  $('#pads').addEventListener('click', (e) => {
    const b = e.target.closest('button[data-action]');
    if (!b) return;
    b.blur();
    runAction(b.dataset.action, 'screen');
  });
  $('#playlist').addEventListener('click', (e) => {
    const b = e.target.closest('button[data-op]');
    const li = e.target.closest('li[data-i]');
    if (!li) return;
    if (b) return playlistOp(+li.dataset.i, b.dataset.op);
    // Tapping a track selects it (never in show mode, to avoid accidents).
    if (document.body.classList.contains('show')) return;
    setCurrent(+li.dataset.i);
    syncVoices();
    render();
  });
  $('#mapping').addEventListener('click', (e) => {
    const learn = e.target.closest('[data-learn]');
    const unbind = e.target.closest('[data-unbind]');
    const tab = e.target.closest('[data-edit-layer]');
    if (tab) {
      editLayer = +tab.dataset.editLayer;
      renderMapping();
    }
    if (learn) startLearn(learn.dataset.learn);
    if (unbind) {
      if (editLayer === 1) {
        delete layer1[unbind.dataset.unbind];
        prefs.save('pp.bindings', layer1);
      } else {
        delete layer2[unbind.dataset.unbind];
        prefs.save('pp.bindings2', layer2);
      }
      rebuildKeySets();
      renderMapping();
    }
  });
  $('#learn-cancel').addEventListener('click', () => stopLearn(false));
  $('#btn-reset-mapping').addEventListener('click', () => {
    if (!confirm(tr('Replace the pedal mapping of both layers with the defaults?', 'Pedal-Belegung beider Ebenen auf die Standardwerte zurücksetzen?'))) return;
    layer1 = { ...DEFAULT_LAYER1 };
    layer2 = { ...DEFAULT_LAYER2 };
    prefs.save('pp.bindings', layer1);
    prefs.save('pp.bindings2', layer2);
    rebuildKeySets();
    renderMapping();
  });
  $('#file-input').addEventListener('change', (e) => {
    addFiles(e.target.files);
    e.target.value = '';
  });
  // Any tap wakes the audio engine, also after the system suspended it.
  document.addEventListener('pointerdown', () => ctx && ctx.state !== 'running' && ensureCtx());
  // The signal log is only drawn while visible; refresh it when a section is opened.
  document.addEventListener('toggle', (e) => {
    if (e.target.tagName !== 'DETAILS') return;
    $('#keylog').innerHTML = keylog.map((l) => `<li>${l}</li>`).join('');
    renderPreflight();
  }, true);
  // No long-press menu (copy, share, save image) while performing.
  document.addEventListener('contextmenu', (e) => document.body.classList.contains('show') && e.preventDefault());

  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible') {
      if (document.body.classList.contains('show')) requestWakeLock();
      if (ctx && ctx.state !== 'running') ctx.resume().catch(() => {});
    }
  });
  window.addEventListener('beforeunload', (e) => {
    if (document.body.classList.contains('show') || activeVoice()) {
      e.preventDefault();
      e.returnValue = '';
    }
  });
  window.addEventListener('error', (e) => reportError(tr('Unexpected error', 'Unerwarteter Fehler'), e.error || e));
  window.addEventListener('unhandledrejection', (e) => reportError(tr('Unexpected error', 'Unerwarteter Fehler'), e.reason));

  setInterval(() => {
    renderNow();
    renderStatus();
  }, 250);
  setInterval(watchdog, 1000);
  setInterval(() => {
    try {
      autoAdvanceTick();
    } catch (e) {
      reportError(tr('Unexpected error', 'Unerwarteter Fehler'), e);
    }
  }, 100);
  setInterval(() => $('#setup').offsetParent !== null && renderPreflight(), 2000);

  navigator.getBattery?.().then((b) => {
    battery = b;
    b.addEventListener('levelchange', renderStatus);
    b.addEventListener('chargingchange', renderStatus);
  }).catch(() => {});
  requestPersistence();

  if ('serviceWorker' in navigator && (location.protocol === 'https:' || location.hostname === 'localhost')) {
    navigator.serviceWorker.register('sw.js').catch(() => {});
  }
  loadTracks();
}

init();
