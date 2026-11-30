import { useEffect, useRef, type MutableRefObject } from 'react';
import Media3Player, {
  isNativeMedia3Available,
  type PlayerEventContext,
  type PlayerStateSnapshot,
} from '../../plugins/media3Player';
import type { CdnAuthConfig, PlaybackRate } from '../../types/drama';
import { isAuthOrExpiredMessage, type StreamErrorInfo } from './playerTypes';

export interface UseNativeMedia3PlayerOptions {
  enabled: boolean;
  streamUrl?: string;
  cdn?: CdnAuthConfig;
  dramaId: string;
  episodeNumber: number;
  durationSeconds: number;
  initialTimeSeconds: number;
  isPlaying: boolean;
  playbackRate: PlaybackRate;
  isSpeedBoosting: boolean;
  volume: number;
  isMuted: boolean;
  effectiveFit: 'contain' | 'cover';
  autoAdvance: boolean;
  retryToken: number;
  currentTimeRef: MutableRefObject<number>;
  onBufferingChange: (buffering: boolean) => void;
  onVideoReady: () => void;
  onPlayingChange: (playing: boolean) => void;
  onTimeUpdate: (currentTime: number, duration?: number, bufferedRatio?: number) => void;
  onAspectRatioChange: (ratio: number) => void;
  onEnded: () => void;
  onStreamError: (error: StreamErrorInfo) => void;
  onLifecycleNotice?: (message: string) => void;
  onRecordProgress: (
    dramaId: string,
    episodeNumber: number,
    progressSeconds: number,
    durationSeconds: number,
    immediate?: boolean
  ) => void;
}

// Native playback is a singleton. Serialize setup, commands and teardown,
// including StrictMode's setup/cleanup/setup and rapid episode changes.
let nativeCommands = Promise.resolve();
let sessionSequence = 0;
function enqueueNative(command: () => Promise<void>): Promise<void> {
  const pending = nativeCommands.then(command);
  nativeCommands = pending.catch(() => undefined);
  return pending;
}

const BUFFER_TIMEOUT_MS = 12_000;

export function useNativeMedia3Player(options: UseNativeMedia3PlayerOptions): void {
  const latest = useRef(options);
  latest.current = options;
  const control = useRef<{ sync: () => void } | null>(null);
  const { enabled, streamUrl, dramaId, episodeNumber, retryToken } = options;
  const authKey = options.cdn?.authKey;
  const authValue = options.cdn?.authValue;
  const cdnApp = options.cdn?.app;

  useEffect(() => {
    if (!enabled || !streamUrl) return;

    const sessionId = dramaId + ':' + episodeNumber + ':' + (++sessionSequence);
    let active = true;
    let initialized = false;
    let failed = false;
    let background = false;
    let ended = false;
    let firstFrame = false;
    let bufferTimer: number | undefined;
    let pollTimer: number | undefined;
    let polling = false;
    let lastPosition: number | undefined;
    const initialSeconds = latest.current.initialTimeSeconds;
    const headers: Record<string, string> = {};
    if (authKey && authValue) headers[authKey] = authValue;
    if (cdnApp) headers['x-cdn-app'] = cdnApp;

    const isCurrent = (event: PlayerEventContext) => active && event.sessionId === sessionId;
    const clearBufferTimer = () => {
      window.clearTimeout(bufferTimer);
      bufferTimer = undefined;
    };
    const reportError = (error: StreamErrorInfo) => {
      if (!active || failed) return;
      failed = true;
      clearBufferTimer();
      latest.current.onBufferingChange(false);
      latest.current.onStreamError(error);
      void enqueueNative(async () => {
        if (active && initialized) await Media3Player.pause();
      }).catch(() => undefined);
    };
    const showBuffering = () => {
      if (!active || failed || background) return;
      if (initialized && !latest.current.isPlaying) {
        clearBufferTimer();
        latest.current.onBufferingChange(false);
        return;
      }
      latest.current.onBufferingChange(true);
      if (bufferTimer !== undefined) return;
      bufferTimer = window.setTimeout(() => reportError({
        message: '视频加载超时，请重试或切换线路。',
        isAuthOrExpired: false,
      }), BUFFER_TIMEOUT_MS);
    };
    const ready = () => {
      clearBufferTimer();
      latest.current.onBufferingChange(false);
    };
    const rendered = () => {
      if (failed) return;
      firstFrame = true;
      ready();
      latest.current.onVideoReady();
    };
    const recordPosition = (seconds: number, duration: number, buffered: number) => {
      latest.current.currentTimeRef.current = seconds;
      latest.current.onTimeUpdate(
        seconds,
        duration > 0 ? duration : undefined,
        duration > 0 ? buffered / duration : undefined
      );
      latest.current.onRecordProgress(
        dramaId, episodeNumber, seconds, duration || latest.current.durationSeconds, false
      );
      lastPosition = seconds;
    };
    const handleEnded = () => {
      if (ended || failed) return;
      ended = true;
      ready();
      latest.current.onPlayingChange(false);
      if (latest.current.autoAdvance) latest.current.onEnded();
    };
    const applySnapshot = (snapshot: PlayerStateSnapshot) => {
      if (!isCurrent(snapshot) || failed) return;
      if (snapshot.error) {
        reportError(snapshot.error);
        return;
      }
      if (snapshot.width > 0 && snapshot.height > 0) {
        latest.current.onAspectRatioChange(snapshot.width / snapshot.height);
      }
      if (snapshot.firstFrameRendered && !firstFrame) rendered();
      if (snapshot.state === 'buffering') showBuffering();
      else if (snapshot.state === 'ready') {
        if (snapshot.playWhenReady && !firstFrame) showBuffering();
        else ready();
      } else if (snapshot.state === 'ended') handleEnded();
      if (snapshot.currentTime !== lastPosition && snapshot.state !== 'idle') {
        recordPosition(snapshot.currentTime, snapshot.duration, snapshot.bufferedPosition);
      }
    };

    const sync = () => {
      void enqueueNative(async () => {
        if (!active || !initialized || failed) return;
        const desired = latest.current;
        await Media3Player.setSpeed({ speed: desired.isSpeedBoosting ? 2 : desired.playbackRate });
        await Media3Player.setVolume({ volume: desired.isMuted ? 0 : desired.volume });
        await Media3Player.setResizeMode({ mode: desired.effectiveFit === 'cover' ? 'zoom' : 'fit' });
        if (!active) return;
        if (latest.current.isPlaying && !background) await Media3Player.play();
        else {
          await Media3Player.pause();
          ready();
        }
      }).catch((error: unknown) => reportError({
        message: error instanceof Error ? error.message : '播放器控制失败，请重试。',
      }));
    };
    control.current = { sync };
    showBuffering();

    const subscriptions = [
      Media3Player.addListener('playbackStateChanged', (event) => {
        if (!isCurrent(event) || failed) return;
        if (event.state === 'buffering') showBuffering();
        else if (event.state === 'ready') {
          if (firstFrame || !latest.current.isPlaying) ready();
        } else if (event.state === 'ended') handleEnded();
      }),
      Media3Player.addListener('firstFrameRendered', (event) => {
        if (isCurrent(event)) rendered();
      }),
      Media3Player.addListener('isPlayingChanged', (event) => {
        if (!isCurrent(event) || failed) return;
        // isPlaying=false also means buffering. It must never become a pause command.
        if (event.isPlaying && firstFrame) ready();
      }),
      Media3Player.addListener('timeUpdate', (event) => {
        if (!isCurrent(event) || failed) return;
        recordPosition(event.currentTime, event.duration, event.bufferedPosition);
      }),
      Media3Player.addListener('videoSizeChanged', (event) => {
        if (isCurrent(event) && event.width > 0 && event.height > 0) {
          latest.current.onAspectRatioChange(event.width / event.height);
        }
      }),
      Media3Player.addListener('playerError', (event) => {
        if (isCurrent(event)) reportError({
          message: event.message || '视频暂时无法播放，请重试。',
          isAuthOrExpired: event.isAuthOrExpired || isAuthOrExpiredMessage(event.message, event.httpStatus),
          httpStatus: event.httpStatus,
        });
      }),
      Media3Player.addListener('lifecycle', (event) => {
        if (!isCurrent(event) || failed) return;
        if (['paused', 'stopped', 'audioFocusLoss', 'audioFocusLossTransient'].includes(event.state)) {
          background = event.state === 'paused' || event.state === 'stopped';
          ready();
          latest.current.onPlayingChange(false);
          latest.current.onRecordProgress(
            dramaId, episodeNumber, latest.current.currentTimeRef.current,
            latest.current.durationSeconds, true
          );
        } else if (event.state === 'resumed') {
          background = false;
          if (event.pausedByLifecycle) {
            latest.current.onLifecycleNotice?.('应用已回到前台，点击继续播放');
          }
        }
      }),
    ];

    void Promise.all(subscriptions).then(() => enqueueNative(async () => {
      if (!active || failed) return;
      await Media3Player.initPlayer({
        sessionId, streamUrl, autoPlay: latest.current.isPlaying,
        forceReload: true,
        startSeconds: Math.max(0, initialSeconds),
        headers: Object.keys(headers).length ? headers : undefined,
        resizeMode: latest.current.effectiveFit === 'cover' ? 'zoom' : 'fit',
      });
      if (!active) return;
      initialized = true;
      applySnapshot(await Media3Player.getPlayerState());
      sync();
      pollTimer = window.setInterval(() => {
        if (!active || failed || background || polling) return;
        polling = true;
        void Media3Player.getPlayerState().then(applySnapshot).catch(() => undefined)
          .finally(() => { polling = false; });
      }, 1000);
    })).catch((error: unknown) => reportError({
      message: error instanceof Error ? error.message : '播放器初始化失败，请重试。',
    }));

    return () => {
      active = false;
      control.current = null;
      clearBufferTimer();
      window.clearInterval(pollTimer);
      void enqueueNative(async () => {
        if (initialized) await Media3Player.pause();
      }).catch(() => undefined);
      for (const subscription of subscriptions) {
        void subscription.then((handle) => handle.remove()).catch(() => undefined);
      }
    };
  }, [enabled, streamUrl, authKey, authValue, cdnApp, dramaId, episodeNumber, retryToken]);

  useEffect(() => {
    control.current?.sync();
  }, [options.isPlaying, options.playbackRate, options.isSpeedBoosting,
    options.isMuted, options.volume, options.effectiveFit]);

  useEffect(() => () => {
    if (isNativeMedia3Available()) {
      void enqueueNative(async () => { await Media3Player.destroy(); }).catch(() => undefined);
    }
  }, []);
}
