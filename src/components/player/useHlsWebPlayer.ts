import { useEffect, useRef, type MutableRefObject } from 'react';
import { App as CapApp } from '@capacitor/app';
import { Capacitor } from '@capacitor/core';
import type Hls from 'hls.js';
import type { CdnAuthConfig, PlaybackRate, QualityPreference } from '../../types/drama';
import { isAuthOrExpiredMessage, type StreamErrorInfo } from './playerTypes';

export interface UseHlsWebPlayerOptions {
  enabled: boolean;
  videoRef: MutableRefObject<HTMLVideoElement | null>;
  hlsUrl?: string;
  mp4Url?: string;
  cdn?: CdnAuthConfig;
  initialTimeSeconds: number;
  preferredQuality: QualityPreference;
  isPlaying: boolean;
  playbackRate: PlaybackRate;
  isSpeedBoosting: boolean;
  isMuted: boolean;
  volume: number;
  retryToken: number;
  onBufferingChange: (buffering: boolean) => void;
  onPlayingChange: (playing: boolean) => void;
  onStreamError: (error: StreamErrorInfo) => void;
  onNotify: (message: string) => void;
}

/**
 * Manages HTML5 <video> and lazy-loaded `hls.js` playback for web/fallback platforms.
 * `hls.js` is dynamically imported only when an HLS stream needs MSE playback.
 */
export function useHlsWebPlayer({
  enabled,
  videoRef,
  hlsUrl,
  mp4Url,
  cdn,
  initialTimeSeconds,
  preferredQuality,
  isPlaying,
  playbackRate,
  isSpeedBoosting,
  isMuted,
  volume,
  retryToken,
  onBufferingChange,
  onPlayingChange,
  onStreamError,
  onNotify,
}: UseHlsWebPlayerOptions): void {
  const hlsRef = useRef<Hls | null>(null);
  const stallAttemptsRef = useRef(0);

  const stateRef = useRef({
    initialTimeSeconds,
    isPlaying,
    playbackRate,
    isSpeedBoosting,
    isMuted,
    volume,
    cdn,
  });
  stateRef.current = {
    initialTimeSeconds,
    isPlaying,
    playbackRate,
    isSpeedBoosting,
    isMuted,
    volume,
    cdn,
  };

  const callbacksRef = useRef({
    onBufferingChange,
    onPlayingChange,
    onStreamError,
    onNotify,
  });
  callbacksRef.current = {
    onBufferingChange,
    onPlayingChange,
    onStreamError,
    onNotify,
  };

  useEffect(() => {
    if (!enabled) return;
    const video = videoRef.current;
    if (!video) return;

    let cancelled = false;
    stallAttemptsRef.current = 0;

    const applyInitialSeek = () => {
      const snap = stateRef.current;
      if (
        snap.initialTimeSeconds > 0 &&
        video.duration &&
        snap.initialTimeSeconds < video.duration - 2
      ) {
        video.currentTime = snap.initialTimeSeconds;
      }
      video.playbackRate = snap.isSpeedBoosting ? 2.0 : snap.playbackRate;
      video.muted = snap.isMuted;
      video.volume = snap.volume;
      if (snap.isPlaying) {
        video.play().catch(() => {
          if (!cancelled) {
            callbacksRef.current.onPlayingChange(false);
          }
        });
      }
    };

    const attachFallbackSrc = () => {
      if (hlsUrl && video.canPlayType('application/vnd.apple.mpegurl')) {
        video.src = hlsUrl;
      } else if (mp4Url) {
        video.src = mp4Url;
      } else {
        return false;
      }
      video.addEventListener('loadedmetadata', applyInitialSeek);
      return true;
    };

    let attachedFallback = false;

    if (hlsUrl) {
      void (async () => {
        try {
          const { default: HlsCtor } = await import('hls.js');
          if (cancelled) return;

          if (!HlsCtor.isSupported()) {
            attachedFallback = attachFallbackSrc();
            return;
          }

          const hls = new HlsCtor({
            enableWorker: true,
            lowLatencyMode: false,
            maxBufferLength: 30,
            maxMaxBufferLength: 60,
            backBufferLength: 10,
            startFragPrefetch: true,
            capLevelToPlayerSize: true,
            fragLoadingTimeOut: 10000,
            manifestLoadingTimeOut: 8000,
            xhrSetup: (xhr, url) => {
              const activeCdn = stateRef.current.cdn;
              if (activeCdn?.authKey && activeCdn.authValue) {
                const path = String(url || '').split(/[?#]/)[0];
                const isM3u8 = /\.m3u8$/i.test(path);
                const isOther = /\.(?:ts|m4s|key)$/i.test(path);
                if (
                  (isM3u8 && activeCdn.m3u8Enabled !== false) ||
                  (isOther && activeCdn.otherEnabled)
                ) {
                  try {
                    xhr.setRequestHeader(activeCdn.authKey, activeCdn.authValue);
                    if (activeCdn.app) {
                      xhr.setRequestHeader('x-cdn-app', activeCdn.app);
                    }
                  } catch {
                    // Ignore header restrictions
                  }
                }
              }
            },
          });

          hlsRef.current = hls;
          hls.loadSource(hlsUrl);
          hls.attachMedia(video);

          hls.on(HlsCtor.Events.MANIFEST_PARSED, () => {
            if (!cancelled) applyInitialSeek();
          });

          hls.on(HlsCtor.Events.ERROR, (_event, data) => {
            if (cancelled || !data.fatal) return;

            const responseCode = (
              data.response as { code?: number } | undefined
            )?.code;
            const errReason =
              data.reason ||
              (data.error instanceof Error ? data.error.message : '') ||
              data.details ||
              '';
            const isAuthExpired = isAuthOrExpiredMessage(errReason, responseCode);

            if (isAuthExpired) {
              callbacksRef.current.onBufferingChange(false);
              callbacksRef.current.onStreamError({
                message: responseCode
                  ? `HTTP ${responseCode} 播放链接或鉴权已过期`
                  : '播放链接或鉴权已过期',
                isAuthOrExpired: true,
                httpStatus: responseCode,
              });
              return;
            }

            stallAttemptsRef.current += 1;

            if (
              data.type === HlsCtor.ErrorTypes.NETWORK_ERROR &&
              stallAttemptsRef.current <= 2
            ) {
              callbacksRef.current.onBufferingChange(true);
              hls.startLoad();
              return;
            }

            if (
              data.type === HlsCtor.ErrorTypes.MEDIA_ERROR &&
              stallAttemptsRef.current <= 2
            ) {
              callbacksRef.current.onBufferingChange(true);
              hls.recoverMediaError();
              return;
            }

            if (hls.levels.length > 1 && hls.currentLevel > 0) {
              hls.currentLevel = Math.max(0, hls.currentLevel - 1);
              hls.startLoad();
              callbacksRef.current.onNotify('网络波动，已自动切换流畅画质');
              return;
            }

            callbacksRef.current.onBufferingChange(false);
            callbacksRef.current.onStreamError({
              message: responseCode
                ? `视频流加载受阻（HTTP ${responseCode}），建议重试或切换线路。`
                : '视频流加载受阻，建议重试、切换其他直连线路或使用剧照预览播放。',
              isAuthOrExpired: false,
              httpStatus: responseCode,
            });
          });
        } catch (err) {
          if (cancelled) return;
          if (!attachFallbackSrc()) {
            const msg = err instanceof Error ? err.message : 'HLS 解析模块加载失败';
            callbacksRef.current.onBufferingChange(false);
            callbacksRef.current.onStreamError({
              message: msg,
              isAuthOrExpired: false,
            });
          } else {
            attachedFallback = true;
          }
        }
      })();
    } else if (mp4Url) {
      attachedFallback = attachFallbackSrc();
    }

    return () => {
      cancelled = true;
      if (hlsRef.current) {
        hlsRef.current.destroy();
        hlsRef.current = null;
      }
      if (attachedFallback || !hlsUrl) {
        video.removeEventListener('loadedmetadata', applyInitialSeek);
        video.removeAttribute('src');
        video.load();
      }
    };
  }, [enabled, videoRef, hlsUrl, mp4Url, retryToken]);

  // Quality switching for HLS.js
  useEffect(() => {
    const hls = hlsRef.current;
    if (!hls || hls.levels.length === 0) return;

    if (preferredQuality === 'auto') {
      hls.currentLevel = -1;
      return;
    }

    const targetHeight =
      preferredQuality === '1080p'
        ? 1080
        : preferredQuality === '720p'
          ? 720
          : 480;
    let bestIdx = 0;
    let minDiff = Infinity;
    hls.levels.forEach((lvl, idx) => {
      const diff = Math.abs((lvl.height || 720) - targetHeight);
      if (diff < minDiff) {
        minDiff = diff;
        bestIdx = idx;
      }
    });
    hls.currentLevel = bestIdx;
  }, [preferredQuality]);

  // Sync play/pause, rate, mute, and volume
  useEffect(() => {
    if (!enabled) return;
    const video = videoRef.current;
    if (!video) return;
    video.playbackRate = isSpeedBoosting ? 2.0 : playbackRate;
    video.muted = isMuted;
    video.volume = volume;
    if (isPlaying) {
      video.play().catch(() => callbacksRef.current.onPlayingChange(false));
    } else {
      video.pause();
    }
  }, [enabled, videoRef, isPlaying, playbackRate, isSpeedBoosting, isMuted, volume]);
}

export interface UseWebBackgroundLifecycleOptions {
  enabled: boolean;
  isPlaying: boolean;
  videoRef: MutableRefObject<HTMLVideoElement | null>;
  onPauseForBackground: () => void;
  onForegroundReturn: () => void;
}

/**
 * Pauses web/HLS/storyboard playback when the app or browser tab enters background,
 * and notifies cleanly on foreground return without resuming audio silently.
 */
export function useWebBackgroundLifecycle({
  enabled,
  isPlaying,
  videoRef,
  onPauseForBackground,
  onForegroundReturn,
}: UseWebBackgroundLifecycleOptions): void {
  const isPlayingRef = useRef(isPlaying);
  isPlayingRef.current = isPlaying;

  const pausedByBgRef = useRef(false);
  const callbacksRef = useRef({ onPauseForBackground, onForegroundReturn });
  callbacksRef.current = { onPauseForBackground, onForegroundReturn };

  useEffect(() => {
    if (!enabled) return;

    const handleBackground = () => {
      if (isPlayingRef.current) {
        pausedByBgRef.current = true;
        if (videoRef.current && !videoRef.current.paused) {
          videoRef.current.pause();
        }
        callbacksRef.current.onPauseForBackground();
      }
    };

    const handleForeground = () => {
      if (pausedByBgRef.current) {
        pausedByBgRef.current = false;
        callbacksRef.current.onForegroundReturn();
      }
    };

    const onVisibilityChange = () => {
      if (document.hidden) {
        handleBackground();
      } else {
        handleForeground();
      }
    };

    document.addEventListener('visibilitychange', onVisibilityChange);

    let appStateHandle: { remove: () => Promise<void> } | null = null;
    if (Capacitor.isNativePlatform()) {
      void CapApp.addListener('appStateChange', ({ isActive }) => {
        if (!isActive) {
          handleBackground();
        } else {
          handleForeground();
        }
      }).then((handle) => {
        appStateHandle = handle;
      });
    }

    return () => {
      document.removeEventListener('visibilitychange', onVisibilityChange);
      if (appStateHandle) {
        void appStateHandle.remove();
      }
    };
  }, [enabled, videoRef]);
}
