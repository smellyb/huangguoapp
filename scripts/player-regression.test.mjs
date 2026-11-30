// Run with: node --test scripts/player-regression.test.mjs
// Exercise the production hook against a Capacitor-like bridge and virtual clock.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { resolve } from 'node:path';
import { test } from 'node:test';
import vm from 'node:vm';
import ts from 'typescript';

const require = createRequire(import.meta.url);
const source = readFileSync(resolve('src/components/player/useNativeMedia3Player.ts'), 'utf8');
const compiled = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
}).outputText;
const types = ts.transpileModule(
  readFileSync(resolve('src/components/player/playerTypes.ts'), 'utf8'),
  { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 } }
).outputText;

async function settle() {
  for (let i = 0; i < 80; i++) await Promise.resolve();
}

function harness(config = {}) {
  let now = 0;
  let timerId = 0;
  const timers = new Map();
  const clock = {
    setTimeout(fn, delay) {
      const id = ++timerId;
      timers.set(id, { fn, at: now + delay });
      return id;
    },
    clearTimeout(id) { timers.delete(id); },
    setInterval(fn, delay) {
      const id = ++timerId;
      timers.set(id, { fn, at: now + delay, interval: delay });
      return id;
    },
    clearInterval(id) { timers.delete(id); },
  };
  const refs = [];
  const effects = [];
  let refIndex = 0;
  let effectIndex = 0;
  let setups = [];
  const react = {
    useRef(value) {
      const index = refIndex++;
      return refs[index] ??= { current: value };
    },
    useEffect(setup, deps) {
      const index = effectIndex++;
      const previous = effects[index];
      if (previous && deps.every((d, i) => Object.is(d, previous.deps[i]))) return;
      setups.push(() => {
        previous?.cleanup?.();
        effects[index] = { deps, cleanup: setup() };
      });
    },
  };
  const listeners = new Map();
  const calls = [];
  const errors = [];
  const buffering = [];
  const playing = [];
  const progress = [];
  let videoReady = 0;
  let state = {
    initialized: true, state: 'buffering', isPlaying: false, playWhenReady: true,
    firstFrameRendered: false, currentTime: 0, duration: 120, bufferedPosition: 0,
    width: 0, height: 0, activeSlot: 0,
  };
  const emit = (event, payload = {}) => {
    for (const fn of listeners.get(event) ?? []) fn({ sessionId: state.sessionId, ...payload });
  };
  const media = {
    async addListener(event, fn) {
      const entries = listeners.get(event) ?? new Set();
      entries.add(fn);
      listeners.set(event, entries);
      return { remove: async () => entries.delete(fn) };
    },
    async initPlayer(options) {
      assert.ok(listeners.get('playerError')?.size, 'errors must be subscribed before init');
      assert.ok(listeners.get('playbackStateChanged')?.size, 'state must be subscribed before init');
      calls.push(['init', options]);
      state = { ...state, sessionId: options.sessionId, playWhenReady: options.autoPlay };
      config.onInit?.({ state, emit });
    },
    async getPlayerState() { return { ...state }; },
    async setSpeed(options) { calls.push(['speed', options]); },
    async setVolume(options) { calls.push(['volume', options]); },
    async setResizeMode(options) { calls.push(['fit', options]); },
    async play() {
      calls.push(['play']);
      state.playWhenReady = true;
      // Media3 reports false while it is preparing or rebuffering.
      emit('isPlayingChanged', { isPlaying: false, playWhenReady: true });
    },
    async pause() {
      calls.push(['pause']);
      state.playWhenReady = false;
    },
    async destroy() { calls.push(['destroy']); },
  };
  const typeExports = { exports: {} };
  vm.runInNewContext(types, { exports: typeExports.exports, require });
  const exports = {};
  vm.runInNewContext(compiled, {
    exports,
    window: clock,
    console,
    require(name) {
      if (name === 'react') return react;
      if (name.endsWith('media3Player')) return { default: media, isNativeMedia3Available: () => true };
      if (name.endsWith('playerTypes')) return typeExports.exports;
      throw new Error('Unexpected dependency: ' + name);
    },
  });
  let options = {
    enabled: true, streamUrl: 'https://media.example/test.m3u8', dramaId: '1',
    episodeNumber: 1, durationSeconds: 120, initialTimeSeconds: 0, isPlaying: true,
    playbackRate: 1, isSpeedBoosting: false, volume: 1, isMuted: false,
    effectiveFit: 'contain', autoAdvance: false, retryToken: 0,
    currentTimeRef: { current: 0 },
    onBufferingChange: (value) => buffering.push(value),
    onVideoReady: () => videoReady++,
    onPlayingChange: (value) => playing.push(value),
    onTimeUpdate() {},
    onAspectRatioChange() {},
    onEnded() {},
    onStreamError: (error) => errors.push(error),
    onRecordProgress: (...entry) => progress.push(entry),
  };
  const render = async (patch = {}) => {
    options = { ...options, ...patch };
    refIndex = effectIndex = 0;
    setups = [];
    exports.useNativeMedia3Player(options);
    for (const setup of setups) setup();
    await settle();
  };
  const advance = async (milliseconds) => {
    const end = now + milliseconds;
    for (;;) {
      const next = [...timers.entries()].filter(([, t]) => t.at <= end)
        .sort((a, b) => a[1].at - b[1].at)[0];
      if (!next) break;
      const [id, timer] = next;
      now = timer.at;
      if (timer.interval) timers.set(id, { ...timer, at: now + timer.interval });
      else timers.delete(id);
      timer.fn();
      await settle();
    }
    now = end;
    await settle();
  };
  return {
    render, advance, emit, calls, errors, buffering, playing, progress,
    get state() { return state; },
    get videoReady() { return videoReady; },
    async unmount() { effects.forEach((effect) => effect.cleanup?.()); await settle(); },
  };
}

test('buffering does not feed back into a pause command', async () => {
  const h = harness();
  await h.render();
  h.emit('isPlayingChanged', { isPlaying: false, playWhenReady: true });
  await settle();
  assert.deepEqual(h.playing, []);
  assert.equal(h.calls.filter(([name]) => name === 'pause').length, 0);
  h.state.state = 'ready';
  h.state.firstFrameRendered = true;
  h.emit('firstFrameRendered');
  assert.equal(h.buffering.at(-1), false);
  assert.equal(h.videoReady, 1);
  await h.unmount();
});

test('state query recovers a missed first-frame event', async () => {
  const h = harness({ onInit({ state }) {
    state.state = 'ready';
    state.firstFrameRendered = true;
  } });
  await h.render();
  assert.equal(h.buffering.at(-1), false);
  assert.equal(h.videoReady, 1);
  assert.equal(h.errors.length, 0);
  await h.unmount();
});

test('initial buffering and later rebuffering both have a 12 second deadline', async () => {
  const initial = harness();
  await initial.render();
  await initial.advance(11_999);
  assert.equal(initial.errors.length, 0);
  await initial.advance(1);
  assert.equal(initial.errors.length, 1);
  assert.equal(initial.buffering.at(-1), false);
  await initial.unmount();

  const later = harness({ onInit({ state }) {
    state.state = 'ready';
    state.firstFrameRendered = true;
  } });
  await later.render();
  later.state.state = 'buffering';
  later.emit('playbackStateChanged', { state: 'buffering' });
  await later.advance(12_000);
  assert.equal(later.errors.length, 1);
  await later.unmount();
});

test('changing fit or playback rate does not reinitialize or rewind', async () => {
  const h = harness();
  await h.render({ initialTimeSeconds: 42 });
  await h.render({ effectiveFit: 'cover', playbackRate: 2 });
  assert.equal(h.calls.filter(([name]) => name === 'init').length, 1);
  assert.equal(h.calls.find(([name]) => name === 'init')[1].startSeconds, 42);
  await h.unmount();
});

test('old episode events cannot overwrite the current episode', async () => {
  const h = harness();
  await h.render();
  const previous = h.state.sessionId;
  await h.render({ episodeNumber: 2, streamUrl: 'https://media.example/ep2.m3u8' });
  h.emit('playerError', { sessionId: previous, message: 'old error', httpStatus: 403 });
  h.emit('timeUpdate', { sessionId: previous, currentTime: 90, duration: 120, bufferedPosition: 110 });
  assert.equal(h.errors.length, 0);
  assert.equal(h.progress.filter((entry) => entry[1] === 2 && entry[2] === 90).length, 0);
  h.emit('timeUpdate', { currentTime: 3, duration: 120, bufferedPosition: 10 });
  assert.equal(h.progress.at(-1)[1], 2);
  assert.equal(h.progress.at(-1)[2], 3);
  await h.unmount();
});

test('errors during init are reported and retry can reload the same URL with new credentials', async () => {
  const h = harness({ onInit({ emit }) {
    emit('playerError', { message: 'HTTP 403', httpStatus: 403 });
  } });
  await h.render();
  assert.equal(h.errors.length, 1);
  assert.equal(h.errors[0].isAuthOrExpired, true);
  await h.render({
    retryToken: 1, initialTimeSeconds: 37,
    cdn: { authKey: 'x-cdn-auth', authValue: 'refreshed' },
  });
  const calls = h.calls.filter(([name]) => name === 'init');
  assert.equal(calls.length, 2);
  assert.equal(calls[1][1].startSeconds, 37);
  assert.equal(calls[1][1].headers['x-cdn-auth'], 'refreshed');
  assert.equal(calls[1][1].forceReload, true);
  await h.unmount();
});

test('cleanup prevents delayed playback and removes timers', async () => {
  const h = harness();
  await h.render();
  await h.unmount();
  const count = h.calls.length;
  await h.advance(30_000);
  assert.equal(h.errors.length, 0);
  assert.equal(h.calls.length, count);
});

