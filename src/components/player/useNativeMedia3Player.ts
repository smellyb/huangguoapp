import { useEffect, useRef, type MutableRefObject } from 'react';
import Media3Player, { isNativeMedia3Available } from '../../plugins/media3Player';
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
  onTimeUpdate: (
    currentTime: number,
    duration?: number,
    bufferedRatio?: number
  ) => void;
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

/**
 * Manages the Android Media3 (ExoPlayer) Dual-Player Pool lifecycle,
 * audio focus / background lifecycle sync, resize mode, speed, and volume.
 */
export function useNativeMedia3Player({
  enabled,
  streamUrl,
  cdn,
  dramaId,
  episodeNumber,
  durationSeconds,
  initialTimeSeconds,
  isPlaying,
  playbackRate,
  isSpeedBoosting,
  volume,
  isMuted,
  effectiveFit,
  autoAdvance,
  retryToken,
  currentTimeRef,
  onBufferingChange,
  onVideoReady,
  onPlayingChange,
  onTimeUpdate,
  onAspectRatioChange,
  onEnded,
  onStreamError,
  onLifecycleNotice,
  onRecordProgress,
}: UseNativeMedia3PlayerOptions): void {
  const isPlayingRef = useRef(isPlaying);
  isPlayingRef.current = isPlaying;

  const durationRef = useRef(durationSeconds);
  durationRef.current = durationSeconds;

  const autoAdvanceRef = useRef(autoAdvance);
  autoAdvanceRef.current = autoAdvance;

  const callbacksRef = useRef({
    onBufferingChange,
    onVideoReady,
    onPlayingChange,
    onTimeUpdate,
    onAspectRatioChange,
    onEnded,
    onStreamError,
    onLifecycleNotice,
    onRecordProgress,
  });
  callbacksRef.current = {
    onBufferingChange,
    onVideoReady,
    onPlayingChange,
    onTimeUpdate,
    onAspectRatioChange,
    onEnded,
    onStreamError,
    onLifecycleNotice,
    onRecordProgress,
  };

  // Initialize active stream & attach native Media3 listeners
  useEffect(() => {
    if (!enabled || !streamUrl) return;

    const headers: Record<string, string> = {};
    if (cdn?.authKey && cdn.authValue) {
      headers[cdn.authKey] = cdn.authValue;
    }
    if (cdn?.app) {
      headers['x-cdn-app'] = cdn.app;
    }

    let active = true;

    Media3Player.initPlayer({
      streamUrl,
      autoPlay: isPlayingRef.current,
      startSeconds: initialTimeSeconds > 0 ? initialTimeSeconds : 0,
      headers: Object.keys(headers).length > 0 ? headers : undefined,
      resizeMode: effectiveFit === 'cover' ? 'zoom' : 'fit',
    }).catch((err) => {
      if (active) {
        console.warn('[useNativeMedia3Player] Media3 init failed:', err);
        const msg = err instanceof Error ? err.message : '原生播放器初始化失败';
        callbacksRef.current.onBufferingChange(false);
        callbacksRef.current.onStreamError({
          message: msg,
          isAuthOrExpired: isAuthOrExpiredMessage(msg),
        });
      }
    });

    const subState = Media3Player.addListener('playbackStateChanged', (ev) => {
      if (!active) return;
      if (ev.state === 'buffering') {
        callbacksRef.current.onBufferingChange(true);
      } else if (ev.state === 'ready') {
        callbacksRef.current.onBufferingChange(false);
        callbacksRef.current.onVideoReady();
      } else if (ev.state === 'ended') {
        callbacksRef.current.onPlayingChange(false);
        if (autoAdvanceRef.current) {
          callbacksRef.current.onEnded();
        }
      }
    });

    const subPlay = Media3Player.addListener('isPlayingChanged', (ev) => {
      if (!active) return;
      callbacksRef.current.onPlayingChange(ev.isPlaying);
    });

    const subTime = Media3Player.addListener('timeUpdate', (ev) => {
      if (!active) return;
      currentTimeRef.current = ev.currentTime;
      const bufferedRatio =
        ev.duration > 0 ? ev.bufferedPosition / ev.duration : undefined;
      callbacksRef.current.onTimeUpdate(
        ev.currentTime,
        ev.duration > 0 ? ev.duration : undefined,
        bufferedRatio
      );
      callbacksRef.current.onRecordProgress(
        dramaId,
        episodeNumber,
        ev.currentTime,
        ev.duration || durationRef.current,
        false
      );
    });

    const subSize = Media3Player.addListener('videoSizeChanged', (ev) => {
      if (!active) return;
      if (ev.width > 0 && ev.height > 0) {
        callbacksRef.current.onAspectRatioChange(ev.width / ev.height);
      }
    });

    const subErr = Media3Player.addListener('playerError', (ev) => {
      if (!active) return;
      callbacksRef.current.onBufferingChange(false);
      const isAuthOrExpired = Boolean(
        ev.isAuthOrExpired || isAuthOrExpiredMessage(ev.message, ev.httpStatus)
      );
      callbacksRef.current.onStreamError({
        message: ev.message || '原生播放异常',
        isAuthOrExpired,
        httpStatus: ev.httpStatus,
      });
    });

    const subLifecycle = Media3Player.addListener('lifecycle', (ev) => {
      if (!active) return;
      if (
        ev.state === 'paused' ||
        ev.state === 'stopped' ||
        ev.state === 'audioFocusLoss' ||
        ev.state === 'audioFocusLossTransient'
      ) {
        callbacksRef.current.onPlayingChange(false);
        callbacksRef.current.onRecordProgress(
          dramaId,
          episodeNumber,
          currentTimeRef.current,
          durationRef.current,
          true
        );
      } else if (ev.state === 'resumed') {
        if (ev.pausedByLifecycle) {
          callbacksRef.current.onPlayingChange(false);
          callbacksRef.current.onLifecycleNotice?.('应用已回到前台，点击继续播放');
        }
      } else if (ev.state === 'audioFocusGain' && ev.resumed) {
        callbacksRef.current.onPlayingChange(true);
      }
    });

    return () => {
      active = false;
      subState.then((h) => h.remove());
      subPlay.then((h) => h.remove());
      subTime.then((h) => h.remove());
      subSize.then((h) => h.remove());
      subErr.then((h) => h.remove());
      subLifecycle.then((h) => h.remove());
    };
  }, [
    enabled,
    streamUrl,
    cdn,
    dramaId,
    episodeNumber,
    initialTimeSeconds,
    retryToken,
    currentTimeRef,
    effectiveFit,
  ]);

  // Cleanup native player & reset orientation when TheaterPlayer unmounts
  useEffect(() => {
    return () => {
      if (isNativeMedia3Available()) {
        Media3Player.setOrientation({ orientation: 'portrait' }).catch(() => null);
        Media3Player.destroy().catch(() => null);
      }
    };
  }, []);

  // Sync play/pause & speed
  useEffect(() => {
    if (!enabled) return;
    if (isPlaying) {
      Media3Player.play().catch(() => callbacksRef.current.onPlayingChange(false));
    } else {
      Media3Player.pause().catch(() => null);
    }
    Media3Player.setSpeed({ speed: isSpeedBoosting ? 2.0 : playbackRate }).catch(
      () => null
    );
  }, [enabled, isPlaying, playbackRate, isSpeedBoosting]);

  // Sync volume & mute
  useEffect(() => {
    if (!enabled) return;
    Media3Player.setVolume({ volume: isMuted ? 0 : volume }).catch(() => null);
  }, [enabled, volume, isMuted]);

  // Sync resize mode
  useEffect(() => {
    if (!isNativeMedia3Available()) return;
    Media3Player.setResizeMode({
      mode: effectiveFit === 'cover' ? 'zoom' : 'fit',
    }).catch(() => null);
  }, [effectiveFit]);
}
