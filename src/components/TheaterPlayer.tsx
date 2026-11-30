import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type MutableRefObject,
} from 'react';
import {
  ArrowLeft,
  Bookmark,
  BookmarkCheck,
  ChevronDown,
  ChevronRight,
  ChevronUp,
  Eye,
  EyeOff,
  Heart,
  ListVideo,
  Loader2,
  Maximize,
  Minimize,
  MoreHorizontal,
  Pause,
  Play,
  Share2,
  Smartphone,
  Volume2,
  VolumeX,
} from 'lucide-react';
import { Capacitor } from '@capacitor/core';
import { FloatingHearts } from './player/FloatingHearts';
import {
  SpeedBoostHUD,
  VerticalSliderHUD,
  SeekHUD,
  SwipePeekIndicator,
} from './player/PlayerHUDs';
import { PlayerProgressOverlay } from './player/PlayerProgressOverlay';
import { EpisodeSelectorGrid } from './player/EpisodeSelectorGrid';
import { StreamErrorOverlay } from './player/StreamErrorOverlay';
import { PlayerMoreSheet } from './player/PlayerMoreSheet';
import {
  PLAYBACK_RATES,
  formatLikes,
  isAuthOrExpiredMessage,
  type FitMode,
  type StreamErrorInfo,
} from './player/playerTypes';
import { useNativeMedia3Player } from './player/useNativeMedia3Player';
import {
  useHlsWebPlayer,
  useWebBackgroundLifecycle,
} from './player/useHlsWebPlayer';
import { usePlayerGestures } from './player/usePlayerGestures';
import { episodeLikeKey } from '../hooks/useUserLibrary';
import {
  cleanCoverUrl,
  fetchEpisodePlayback,
  type EpisodePlaybackInfo,
} from '../services/dramaApi';
import { decryptCoverImage, getCachedDecryptedUrl } from '../services/imageDecryptor';
import {
  cancelPendingPreloads,
  isEpisodeWarmed,
  preloadNextEpisode,
} from '../services/preloadManager';
import Media3Player, { isNativeMedia3Available } from '../plugins/media3Player';
import type {
  CdnAuthConfig,
  Drama,
  Episode,
  PlaybackRate,
  QualityPreference,
} from '../types/drama';

interface ResolvedStreamEntry {
  streamUrl: string;
  cdn?: CdnAuthConfig;
  apiBaseUrl?: string;
  fetchedAt: number;
}

interface FetchRequestState {
  key: string;
  forceRefresh: boolean;
  nonce: number;
  manual: boolean;
  failedUrl?: string;
}

type FetchEpisodePlaybackWithOptions = (
  baseUrl: string,
  dramaId: string,
  episodeNumber: number,
  options?: { forceRefresh?: boolean }
) => Promise<EpisodePlaybackInfo | undefined>;

export interface TheaterPlayerProps {
  dramas: Drama[];
  drama: Drama;
  episodeNumber: number;
  initialTimeSeconds?: number;
  followedIds: string[];
  likedEpisodeKeys: string[];
  preferredQuality: QualityPreference;
  apiBaseUrl?: string;
  currentLineLabel?: string;
  onExitTheater?: () => void;
  onPushHistoryLayer?: (layer: string) => void;
  overlayBackHandlerRef?: MutableRefObject<(() => boolean) | null>;
  onChangeQuality: (quality: QualityPreference) => void;
  onSelectDramaEpisode: (
    dramaId: string,
    episodeNumber: number,
    resumeAt?: number
  ) => void;
  onSelectTag?: (tag: string) => void;
  onToggleFollow: (dramaId: string) => void;
  onToggleLike: (dramaId: string, episodeNumber: number) => void;
  onRecordProgress: (
    dramaId: string,
    episodeNumber: number,
    progressSeconds: number,
    durationSeconds: number,
    immediate?: boolean
  ) => void;
  onNotify: (message: string) => void;
  onOpenLineSelector?: () => void;
}

export function TheaterPlayer({
  dramas,
  drama,
  episodeNumber,
  initialTimeSeconds = 0,
  followedIds,
  likedEpisodeKeys,
  preferredQuality,
  apiBaseUrl,
  currentLineLabel,
  onExitTheater,
  onPushHistoryLayer,
  overlayBackHandlerRef,
  onChangeQuality,
  onSelectDramaEpisode,
  onSelectTag,
  onToggleFollow,
  onToggleLike,
  onRecordProgress,
  onNotify,
  onOpenLineSelector,
}: TheaterPlayerProps) {
  const episode: Episode = useMemo(
    () =>
      drama.episodes.find((ep) => ep.number === episodeNumber) ??
      drama.episodes[0],
    [drama, episodeNumber]
  );

  const nextEpisode = useMemo(
    () => drama.episodes.find((ep) => ep.number === episode.number + 1),
    [drama, episode.number]
  );

  const episodeKey = `${drama.id}:${episode.number}`;

  // Fresh fetched URL override map keyed by `${drama.id}:${episode.number}` (never mutates prop `episode.hlsUrl`)
  const [streamOverrides, setStreamOverrides] = useState<
    Record<string, ResolvedStreamEntry>
  >({});
  const invalidatedUrlsRef = useRef<Set<string>>(new Set());
  const autoRefreshCountRef = useRef<Record<string, number>>({});
  const [fetchRequest, setFetchRequest] = useState<FetchRequestState>({
    key: episodeKey,
    forceRefresh: false,
    nonce: 0,
    manual: false,
  });
  const [playerReloadToken, setPlayerReloadToken] = useState(0);
  const [isRetryingStream, setIsRetryingStream] = useState(false);
  const [isResolvingStream, setIsResolvingStream] = useState(false);
  const handledRefreshRef = useRef(0);
  const recoveryPositionRef = useRef<{ key: string; seconds: number } | null>(null);
  const [useFallbackPlayback, setUseFallbackPlayback] = useState(false);

  useEffect(() => {
    setUseFallbackPlayback(false);
    autoRefreshCountRef.current[episodeKey] = 0;
  }, [episodeKey]);

  // Reset overrides if apiBaseUrl changes (user switched line)
  const prevApiBaseUrlRef = useRef(apiBaseUrl);
  useEffect(() => {
    if (prevApiBaseUrlRef.current !== apiBaseUrl) {
      prevApiBaseUrlRef.current = apiBaseUrl;
      setStreamOverrides({});
      invalidatedUrlsRef.current.clear();
      autoRefreshCountRef.current = {};
      setUseFallbackPlayback(false);
      setStreamError(null);
      setFetchRequest((prev) => ({
        key: episodeKey,
        forceRefresh: true,
        nonce: prev.nonce + 1,
        manual: true,
      }));
      setPlayerReloadToken((n) => n + 1);
    }
  }, [apiBaseUrl, episodeKey]);

  const currentOverride = useMemo(() => {
    const entry = streamOverrides[episodeKey];
    if (!entry) return undefined;
    if (entry.apiBaseUrl !== apiBaseUrl) return undefined;
    if (invalidatedUrlsRef.current.has(entry.streamUrl)) return undefined;
    return entry;
  }, [streamOverrides, episodeKey, apiBaseUrl]);

  const propHlsUrl = useMemo(() => {
    if (!episode.hlsUrl) return undefined;
    if (invalidatedUrlsRef.current.has(episode.hlsUrl)) return undefined;
    return episode.hlsUrl;
  }, [episode.hlsUrl, playerReloadToken, fetchRequest.nonce]);

  const activeHlsUrl = useFallbackPlayback
    ? undefined
    : currentOverride?.streamUrl || propHlsUrl;
  const activeCdn = currentOverride?.cdn || episode.cdn;
  const hasExternalStream = Boolean(
    activeHlsUrl || (!useFallbackPlayback && episode.videoUrl)
  );

  const [isPlaying, setIsPlaying] = useState(true);
  const [isMuted, setIsMuted] = useState(false);
  const [playbackRate, setPlaybackRate] = useState<PlaybackRate>(1);
  const [subtitlesEnabled, setSubtitlesEnabled] = useState(true);
  const [currentTime, setCurrentTime] = useState(initialTimeSeconds);
  const [duration, setDuration] = useState(episode.durationSeconds);
  const [bufferedRatio, setBufferedRatio] = useState(hasExternalStream ? 0 : 1);
  const [videoReady, setVideoReady] = useState(!hasExternalStream);
  const [isBuffering, setIsBuffering] = useState(false);
  const [streamError, setStreamError] = useState<string | null>(null);
  const [showEpisodeSheet, setShowEpisodeSheet] = useState(false);
  const [showMoreSheet, setShowMoreSheet] = useState(false);
  const [preloadTriggered, setPreloadTriggered] = useState(false);

  // Resolve remote HLS stream URL (fresh override map + forceRefresh support)
  useEffect(() => {
    let active = true;
    const isExplicitRefreshForCurrent =
      fetchRequest.key === episodeKey &&
      fetchRequest.forceRefresh &&
      fetchRequest.nonce > handledRefreshRef.current;

    if (!isExplicitRefreshForCurrent && (currentOverride?.streamUrl || propHlsUrl)) {
      setStreamError(null);
      setIsRetryingStream(false);
      setIsResolvingStream(false);
      return;
    }

    if (!apiBaseUrl) {
      setIsResolvingStream(false);
      setIsRetryingStream(false);
      if (isExplicitRefreshForCurrent && !episode.videoUrl) {
        setStreamError('当前为离线演示线路，请切换在线线路或使用剧照预览播放。');
      }
      return;
    }

    setIsBuffering(true);
    setIsResolvingStream(true);
    setStreamError(null);
    if (isExplicitRefreshForCurrent) {
      handledRefreshRef.current = fetchRequest.nonce;
      setIsRetryingStream(true);
    }

    const timeout = window.setTimeout(() => {
      active = false;
      setIsResolvingStream(false);
      setIsBuffering(false);
      setIsRetryingStream(false);
      setStreamError('获取播放地址超时，请重试或切换线路。');
    }, 12_000);

    const requestPlayback = fetchEpisodePlayback as FetchEpisodePlaybackWithOptions;
    requestPlayback(
      apiBaseUrl,
      drama.id,
      episode.number,
      isExplicitRefreshForCurrent ? { forceRefresh: true } : undefined
    )
      .then((info) => {
        if (!active) return;
        if (info?.streamUrl) {
          const freshUrl = info.streamUrl;
          // A refreshed credential may be different even when the URL stays the same.
          invalidatedUrlsRef.current.delete(freshUrl);
          setStreamOverrides((prev) => ({
            ...prev,
            [episodeKey]: {
              streamUrl: freshUrl,
              cdn: info.cdn,
              apiBaseUrl,
              fetchedAt: Date.now(),
            },
          }));
          setStreamError(null);
          setPlayerReloadToken((n) => n + 1);
        } else {
          setStreamError('当前线路未能获取到有效视频流，建议重试或切换极速线路。');
        }
      })
      .catch((err) => {
        if (!active) return;
        const msg = err instanceof Error ? err.message : '网络请求失败';
        setStreamError(`视频流解析受阻（${msg}），建议重试或切换极速线路。`);
      })
      .finally(() => {
        window.clearTimeout(timeout);
        if (active) {
          setIsBuffering(false);
          setIsResolvingStream(false);
          setIsRetryingStream(false);
        }
      });

    return () => {
      active = false;
      window.clearTimeout(timeout);
    };
  }, [
    apiBaseUrl,
    currentOverride?.streamUrl,
    drama.id,
    episode.number,
    episode.videoUrl,
    episodeKey,
    fetchRequest,
    propHlsUrl,
  ]);

  const triggerManualRetry = useCallback(() => {
    recoveryPositionRef.current = { key: episodeKey, seconds: currentTimeRef.current };
    const failedUrl = activeHlsUrl || episode.videoUrl;
    if (failedUrl) {
      invalidatedUrlsRef.current.add(failedUrl);
    }
    autoRefreshCountRef.current[episodeKey] = 0;
    setUseFallbackPlayback(false);
    setStreamError(null);
    setIsPlaying(true);

    if (apiBaseUrl) {
      setStreamOverrides((prev) => {
        const next = { ...prev };
        delete next[episodeKey];
        return next;
      });
      setFetchRequest((prev) => ({
        key: episodeKey,
        forceRefresh: true,
        nonce: prev.nonce + 1,
        manual: true,
        failedUrl,
      }));
    } else {
      if (failedUrl) {
        invalidatedUrlsRef.current.delete(failedUrl);
      }
      setPlayerReloadToken((n) => n + 1);
    }
  }, [activeHlsUrl, apiBaseUrl, episode.videoUrl, episodeKey]);

  const handlePlaybackStreamError = useCallback(
    (errInfo: StreamErrorInfo) => {
      const failedUrl = activeHlsUrl || episode.videoUrl;
      const isAuthExpired = Boolean(
        errInfo.isAuthOrExpired ||
          isAuthOrExpiredMessage(errInfo.message, errInfo.httpStatus)
      );
      const refreshCount = autoRefreshCountRef.current[episodeKey] ?? 0;

      if (apiBaseUrl && isAuthExpired && refreshCount < 1) {
        recoveryPositionRef.current = { key: episodeKey, seconds: currentTimeRef.current };
        autoRefreshCountRef.current[episodeKey] = refreshCount + 1;
        if (failedUrl) {
          invalidatedUrlsRef.current.add(failedUrl);
        }
        setStreamOverrides((prev) => {
          const next = { ...prev };
          delete next[episodeKey];
          return next;
        });
        setIsBuffering(true);
        setStreamError(null);
        onNotify('播放链接已过期，正在自动重新获取...');
        setFetchRequest((prev) => ({
          key: episodeKey,
          forceRefresh: true,
          nonce: prev.nonce + 1,
          manual: false,
          failedUrl,
        }));
        return;
      }

      setIsBuffering(false);
      setStreamError(
        errInfo.message || '片源流暂时无法播放，请重试播放或切换其他线路。'
      );
    },
    [activeHlsUrl, apiBaseUrl, episode.videoUrl, episodeKey, onNotify]
  );

  const handleOpenLineSelectorAction = useCallback(() => {
    if (onOpenLineSelector) {
      onOpenLineSelector();
      return;
    }
    window.dispatchEvent(new CustomEvent('huangguo:open-line-selector'));
    onNotify('请前往顶部或设置页切换播放线路');
  }, [onNotify, onOpenLineSelector]);

  // Native Media3 (AndroidX ExoPlayer) Availability Check
  const isCapacitor = useMemo(() => Capacitor.isNativePlatform(), []);
  const useNativeMedia3 = useMemo(() => isNativeMedia3Available(), []);

  // Fullscreen & Landscape Cinema Modes
  const [isFullscreen, setIsFullscreen] = useState(false);
  const [isLandscape, setIsLandscape] = useState(false);
  const [isPortraitMobile, setIsPortraitMobile] = useState(false);
  const [isDeviceLandscape, setIsDeviceLandscape] = useState(false);
  const [fitMode, setFitMode] = useState<FitMode>('auto');
  const [mediaAspectRatio, setMediaAspectRatio] = useState<number | null>(null);
  const [stageSize, setStageSize] = useState<{ w: number; h: number }>({
    w: 0,
    h: 0,
  });
  const [hudVisible, setHudVisible] = useState(true);
  const [isCleanMode, setIsCleanMode] = useState(false);
  const [autoAdvance, setAutoAdvance] = useState(true);

  const stageRef = useRef<HTMLDivElement>(null);
  const videoRef = useRef<HTMLVideoElement>(null);
  const currentTimeRef = useRef(initialTimeSeconds);
  const hudTimerRef = useRef<number | null>(null);
  const landscapeUsedFullscreenRef = useRef(false);

  const isFollowed = followedIds.includes(drama.id);
  const isLiked = likedEpisodeKeys.includes(
    episodeLikeKey(drama.id, episode.number)
  );
  const likeCount = drama.likesBase + (isLiked ? 1 : 0);

  useEffect(() => {
    const updateViewportState = () => {
      const w = window.innerWidth;
      const h = window.innerHeight;
      setIsPortraitMobile(w < 768 && h > w);
      setIsDeviceLandscape(w > h && (isCapacitor || h <= 720));
    };

    updateViewportState();
    window.addEventListener('resize', updateViewportState);
    window.addEventListener('orientationchange', updateViewportState);
    return () => {
      window.removeEventListener('resize', updateViewportState);
      window.removeEventListener('orientationchange', updateViewportState);
    };
  }, [isCapacitor]);

  useEffect(() => {
    const onFsChange = () => {
      const active = Boolean(document.fullscreenElement);
      if (!active) {
        setIsFullscreen(false);
        if (landscapeUsedFullscreenRef.current) {
          landscapeUsedFullscreenRef.current = false;
          setIsLandscape(false);
          try {
            (
              screen.orientation as ScreenOrientation & { unlock?: () => void }
            )?.unlock?.();
          } catch {
            // Ignore
          }
        }
      }
    };
    document.addEventListener('fullscreenchange', onFsChange);
    return () => document.removeEventListener('fullscreenchange', onFsChange);
  }, []);

  useEffect(() => {
    const el = stageRef.current;
    if (!el) return;
    const measure = () => {
      setStageSize({
        w: el.clientWidth || window.innerWidth,
        h: el.clientHeight || window.innerHeight,
      });
    };
    measure();
    if (typeof ResizeObserver !== 'undefined') {
      const ro = new ResizeObserver(measure);
      ro.observe(el);
      return () => ro.disconnect();
    }
    window.addEventListener('resize', measure);
    return () => window.removeEventListener('resize', measure);
  }, [isFullscreen, isLandscape, isPortraitMobile, isDeviceLandscape]);

  const effectiveLandscape = isLandscape || isDeviceLandscape;
  const isRotatedMobileLandscape = !useNativeMedia3 && isLandscape && isPortraitMobile;
  const isImmersiveLandscape =
    effectiveLandscape &&
    (isCapacitor || window.innerWidth <= 1024 || isDeviceLandscape || isFullscreen);
  const isImmersiveOverlay =
    isFullscreen || isImmersiveLandscape || isRotatedMobileLandscape || isDeviceLandscape;

  useEffect(() => {
    if (!useNativeMedia3) return;
    void Media3Player.setImmersive({ enabled: isFullscreen || effectiveLandscape })
      .catch((error) => console.warn('Unable to update player system bars', error));
  }, [useNativeMedia3, isFullscreen, effectiveLandscape]);

  const isLandscapeMedia = mediaAspectRatio !== null && mediaAspectRatio > 1.05;
  const effectiveFit: 'contain' | 'cover' =
    fitMode === 'auto'
      ? isLandscapeMedia || effectiveLandscape
        ? 'contain'
        : 'cover'
      : fitMode;
  const mediaFitClass = effectiveFit === 'contain' ? 'object-contain' : 'object-cover';

  useEffect(() => {
    if (!isImmersiveOverlay && !isPortraitMobile) return;
    const prevOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    return () => {
      document.body.style.overflow = prevOverflow;
    };
  }, [isImmersiveOverlay, isPortraitMobile]);

  const pokeHud = useCallback(() => {
    setHudVisible(true);
    if (hudTimerRef.current) {
      window.clearTimeout(hudTimerRef.current);
      hudTimerRef.current = null;
    }

    if (
      (effectiveLandscape || isFullscreen) &&
      !showEpisodeSheet &&
      !showMoreSheet
    ) {
      hudTimerRef.current = window.setTimeout(() => {
        setHudVisible(false);
      }, 2600);
    }
  }, [
    effectiveLandscape,
    isFullscreen,
    showEpisodeSheet,
    showMoreSheet,
  ]);

  useEffect(() => {
    if (
      (!effectiveLandscape && !isFullscreen) ||
      showEpisodeSheet ||
      showMoreSheet
    ) {
      setHudVisible(true);
      if (hudTimerRef.current) {
        window.clearTimeout(hudTimerRef.current);
        hudTimerRef.current = null;
      }
      return;
    }

    pokeHud();
    return () => {
      if (hudTimerRef.current) {
        window.clearTimeout(hudTimerRef.current);
        hudTimerRef.current = null;
      }
    };
  }, [
    effectiveLandscape,
    isFullscreen,
    pokeHud,
    showEpisodeSheet,
    showMoreSheet,
  ]);

  const toggleFullscreen = useCallback(async () => {
    setShowMoreSheet(false);

    if (isFullscreen) {
      landscapeUsedFullscreenRef.current = false;
      if (isNativeMedia3Available()) {
        setIsLandscape(false);
        await Media3Player.setOrientation({ orientation: 'portrait' }).catch(() => undefined);
        await Media3Player.setImmersive({ enabled: false }).catch(() => undefined);
      }
      if (document.fullscreenElement) {
        await document.exitFullscreen().catch(() => undefined);
      }
      try {
        (
          screen.orientation as ScreenOrientation & { unlock?: () => void }
        )?.unlock?.();
      } catch {
        // Ignore
      }
      setIsFullscreen(false);
      onNotify('已退出全屏');
      return;
    }

    setIsFullscreen(true);
    if (isNativeMedia3Available()) {
      await Media3Player.setImmersive({ enabled: true }).catch(() => undefined);
    }
    onPushHistoryLayer?.('fullscreen');
    if (!useNativeMedia3 && stageRef.current?.requestFullscreen) {
      try {
        await stageRef.current.requestFullscreen();
      } catch {
        // Keep CSS full-viewport fullscreen active
      }
    }
    onNotify('已进入全屏模式');
  }, [isFullscreen, onNotify, onPushHistoryLayer, useNativeMedia3]);

  const toggleLandscape = useCallback(async () => {
    setShowMoreSheet(false);
    const next = !isLandscape;
    setHudVisible(true);

    const orientationApi = screen.orientation as ScreenOrientation & {
      lock?: (orientation: 'landscape' | 'portrait') => Promise<void>;
      unlock?: () => void;
    };

    if (next) {
      setIsLandscape(true);
      if (isNativeMedia3Available()) {
        setIsFullscreen(true);
      }
      onPushHistoryLayer?.('landscape');

      if (isNativeMedia3Available()) {
        try {
          await Media3Player.setOrientation({ orientation: 'landscape' });
          await Media3Player.setImmersive({ enabled: true });
        } catch (e) {
          console.warn('Native landscape/immersive mode failed', e);
        }
      } else if (isPortraitMobile) {
        let enteredNativeFs = false;
        if (stageRef.current?.requestFullscreen && !document.fullscreenElement) {
          try {
            await stageRef.current.requestFullscreen();
            enteredNativeFs = Boolean(document.fullscreenElement);
          } catch {
            enteredNativeFs = false;
          }
        }

        let lockedNativeLandscape = false;
        if (orientationApi?.lock) {
          try {
            await orientationApi.lock('landscape');
            lockedNativeLandscape = true;
          } catch {
            lockedNativeLandscape = false;
          }
        }

        if (lockedNativeLandscape) {
          landscapeUsedFullscreenRef.current = enteredNativeFs;
          if (enteredNativeFs) setIsFullscreen(true);
        } else if (enteredNativeFs && document.fullscreenElement) {
          landscapeUsedFullscreenRef.current = false;
          await document.exitFullscreen().catch(() => undefined);
          setIsFullscreen(false);
        }
      } else if (orientationApi?.lock) {
        try {
          await orientationApi.lock('landscape');
        } catch {
          // Desktop renders widescreen cinema stage
        }
      }

      onNotify('已切换横屏全屏');
    } else {
      landscapeUsedFullscreenRef.current = false;
      setIsLandscape(false);
      setIsFullscreen(false);
      if (isNativeMedia3Available()) {
        try {
          await Media3Player.setOrientation({ orientation: 'portrait' });
          await Media3Player.setImmersive({ enabled: false });
        } catch (e) {
          console.warn('Native portrait/system-bar reset failed', e);
        }
      }
      try {
        orientationApi?.unlock?.();
      } catch {
        // Ignore
      }
      if (document.fullscreenElement) {
        await document.exitFullscreen().catch(() => undefined);
      }
      onNotify('已恢复竖屏刷剧');
    }
  }, [isLandscape, isPortraitMobile, onNotify, onPushHistoryLayer]);

  useEffect(() => {
    if (!overlayBackHandlerRef) return;
    overlayBackHandlerRef.current = () => {
      if (showMoreSheet) {
        setShowMoreSheet(false);
        return true;
      }
      if (showEpisodeSheet) {
        setShowEpisodeSheet(false);
        return true;
      }
      if (isLandscape) {
        void toggleLandscape();
        return true;
      }
      if (isFullscreen) {
        void toggleFullscreen();
        return true;
      }
      return false;
    };
    return () => {
      overlayBackHandlerRef.current = null;
    };
  }, [
    isFullscreen,
    isLandscape,
    overlayBackHandlerRef,
    showEpisodeSheet,
    showMoreSheet,
    toggleFullscreen,
    toggleLandscape,
  ]);

  const openEpisodeSheet = useCallback(() => {
    setShowEpisodeSheet(true);
    onPushHistoryLayer?.('episode-sheet');
  }, [onPushHistoryLayer]);

  const openMoreSheet = useCallback(() => {
    setShowMoreSheet(true);
    onPushHistoryLayer?.('more-sheet');
  }, [onPushHistoryLayer]);

  const cyclePlaybackRate = useCallback(() => {
    const idx = PLAYBACK_RATES.indexOf(playbackRate);
    const nextRate = PLAYBACK_RATES[(idx + 1) % PLAYBACK_RATES.length];
    setPlaybackRate(nextRate);
    if (useNativeMedia3) {
      Media3Player.setSpeed({ speed: nextRate }).catch(() => null);
    }
    onNotify(`播放倍速：${nextRate}x`);
  }, [playbackRate, onNotify, useNativeMedia3]);

  useEffect(() => {
    currentTimeRef.current = currentTime;
  }, [currentTime]);

  useEffect(() => {
    setFitMode('auto');
  }, [drama.id]);

  useEffect(() => {
    const startSec =
      initialTimeSeconds > 0 && initialTimeSeconds < episode.durationSeconds - 3
        ? initialTimeSeconds
        : 0;
    setCurrentTime(startSec);
    currentTimeRef.current = startSec;
    setDuration(episode.durationSeconds);
    setMediaAspectRatio(null);
    setStreamError(null);
    setIsBuffering(false);
    setPreloadTriggered(isEpisodeWarmed(drama.id, episode.number + 1));
    setVideoReady(!hasExternalStream);
    setBufferedRatio(hasExternalStream ? 0 : 1);
    setIsPlaying(true);

    return () => {
      onRecordProgress(
        drama.id,
        episode.number,
        currentTimeRef.current,
        episode.durationSeconds,
        true
      );
    };
  }, [
    drama.id,
    episode.number,
    initialTimeSeconds,
    onRecordProgress,
  ]);

  useEffect(() => {
    if (!nextEpisode || preloadTriggered) return;
    const ratio = duration > 0 ? currentTime / duration : 0;
    const remaining = duration - currentTime;
    if (ratio >= 0.4 || (duration > 15 && remaining <= 20)) {
      preloadNextEpisode(drama.id, nextEpisode, apiBaseUrl);
      setPreloadTriggered(true);
    }
  }, [apiBaseUrl, currentTime, duration, drama.id, nextEpisode, preloadTriggered]);

  useEffect(() => {
    return () => {
      cancelPendingPreloads();
    };
  }, []);

  const handleNextEpisodeOrDrama = useCallback(() => {
    if (nextEpisode) {
      if (useNativeMedia3) {
        Media3Player.vibrate({ type: 'light' }).catch(() => null);
      }
      onSelectDramaEpisode(drama.id, nextEpisode.number, 0);
      onNotify(`第 ${nextEpisode.number} 集`);
      return;
    }

    const currentIdx = dramas.findIndex((item) => item.id === drama.id);
    const nextDrama = dramas[(currentIdx + 1) % dramas.length];
    if (nextDrama && nextDrama.id !== drama.id) {
      if (useNativeMedia3) {
        Media3Player.vibrate({ type: 'medium' }).catch(() => null);
      }
      onSelectDramaEpisode(nextDrama.id, 1, 0);
      onNotify(`切换至《${nextDrama.title}》`);
    }
  }, [
    drama.id,
    dramas,
    nextEpisode,
    onNotify,
    onSelectDramaEpisode,
    useNativeMedia3,
  ]);

  const handlePrevEpisodeOrDrama = useCallback(() => {
    if (episode.number > 1) {
      onSelectDramaEpisode(drama.id, episode.number - 1, 0);
      onNotify(`第 ${episode.number - 1} 集`);
      return;
    }
    const currentIdx = dramas.findIndex((item) => item.id === drama.id);
    const prevDrama = dramas[(currentIdx - 1 + dramas.length) % dramas.length];
    if (prevDrama && prevDrama.id !== drama.id) {
      onSelectDramaEpisode(prevDrama.id, 1, 0);
      onNotify(`切换至《${prevDrama.title}》`);
    }
  }, [drama.id, dramas, episode.number, onNotify, onSelectDramaEpisode]);

  const handleSeek = useCallback(
    (seconds: number) => {
      setCurrentTime(seconds);
      currentTimeRef.current = seconds;
      if (useNativeMedia3) {
        Media3Player.seekTo({ seconds }).catch(() => null);
        Media3Player.vibrate({ type: 'selection' }).catch(() => null);
      } else if (hasExternalStream && videoRef.current) {
        videoRef.current.currentTime = seconds;
      }
      onRecordProgress(drama.id, episode.number, seconds, duration, true);
      pokeHud();
    },
    [
      drama.id,
      duration,
      episode.number,
      hasExternalStream,
      onRecordProgress,
      pokeHud,
      useNativeMedia3,
    ]
  );

  const togglePlayPause = useCallback(() => {
    setIsPlaying((prev) => {
      const next = !prev;
      if (!next) {
        onRecordProgress(
          drama.id,
          episode.number,
          currentTimeRef.current,
          duration,
          true
        );
      }
      return next;
    });
    pokeHud();
  }, [drama.id, duration, episode.number, onRecordProgress, pokeHud, useNativeMedia3]);

  // Gestures & keyboard shortcuts hook
  const gestures = usePlayerGestures({
    stageRef,
    videoRef,
    currentTimeRef,
    useNativeMedia3,
    isRotatedMobileLandscape,
    effectiveLandscape,
    isFullscreen,
    hudVisible,
    isCleanMode,
    showEpisodeSheet,
    showMoreSheet,
    duration,
    playbackRate,
    isMuted,
    isLiked,
    episodeNumber: episode.number,
    totalEpisodes: drama.episodes.length,
    dramasCount: dramas.length,
    dramaId: drama.id,
    onExitCleanMode: () => setIsCleanMode(false),
    onPokeHud: pokeHud,
    onTogglePlayPause: togglePlayPause,
    onSeek: handleSeek,
    onToggleLike,
    onNextEpisodeOrDrama: handleNextEpisodeOrDrama,
    onPrevEpisodeOrDrama: handlePrevEpisodeOrDrama,
    onToggleFullscreen: () => void toggleFullscreen(),
    onToggleLandscape: () => void toggleLandscape(),
    onCloseMoreSheet: () => setShowMoreSheet(false),
    onCloseEpisodeSheet: () => setShowEpisodeSheet(false),
    onExitFullscreenState: () => {
      if (isLandscape) void toggleLandscape();
      else void toggleFullscreen();
    },
    onExitLandscapeState: () => void toggleLandscape(),
    onSetMuted: setIsMuted,
    onNotify,
  });

  // Native Media3 playback & audio focus/lifecycle hook
  useNativeMedia3Player({
    enabled: useNativeMedia3 && hasExternalStream,
    streamUrl: activeHlsUrl || episode.videoUrl,
    cdn: activeCdn,
    dramaId: drama.id,
    episodeNumber: episode.number,
    durationSeconds: episode.durationSeconds,
    initialTimeSeconds: recoveryPositionRef.current?.key === episodeKey
      ? recoveryPositionRef.current.seconds : initialTimeSeconds,
    isPlaying,
    playbackRate,
    isSpeedBoosting: gestures.isSpeedBoosting,
    volume: gestures.volume,
    isMuted,
    effectiveFit,
    autoAdvance,
    retryToken: playerReloadToken,
    currentTimeRef,
    onBufferingChange: setIsBuffering,
    onVideoReady: useCallback(() => {
      setVideoReady(true);
      setStreamError(null);
    }, []),
    onPlayingChange: setIsPlaying,
    onTimeUpdate: useCallback((t: number, d?: number, buf?: number) => {
      setCurrentTime(t);
      if (d !== undefined) setDuration(d);
      if (buf !== undefined) setBufferedRatio(buf);
    }, []),
    onAspectRatioChange: setMediaAspectRatio,
    onEnded: handleNextEpisodeOrDrama,
    onStreamError: handlePlaybackStreamError,
    onLifecycleNotice: onNotify,
    onRecordProgress,
  });

  // Web / lazy hls.js playback hook
  useHlsWebPlayer({
    enabled: !useNativeMedia3 && hasExternalStream,
    videoRef,
    hlsUrl: activeHlsUrl,
    mp4Url: episode.videoUrl,
    cdn: activeCdn,
    initialTimeSeconds: recoveryPositionRef.current?.key === episodeKey
      ? recoveryPositionRef.current.seconds : initialTimeSeconds,
    preferredQuality,
    isPlaying,
    playbackRate,
    isSpeedBoosting: gestures.isSpeedBoosting,
    isMuted,
    volume: gestures.volume,
    retryToken: playerReloadToken,
    onBufferingChange: setIsBuffering,
    onPlayingChange: setIsPlaying,
    onStreamError: handlePlaybackStreamError,
    onNotify,
  });

  // Web & storyboard background pause + foreground resume notification
  useWebBackgroundLifecycle({
    enabled: !useNativeMedia3 || !hasExternalStream,
    isPlaying,
    videoRef,
    onPauseForBackground: useCallback(() => {
      setIsPlaying(false);
      onRecordProgress(
        drama.id,
        episode.number,
        currentTimeRef.current,
        duration,
        true
      );
    }, [drama.id, duration, episode.number, onRecordProgress]),
    onForegroundReturn: useCallback(() => {
      onNotify('应用已回到前台，点击继续播放');
    }, [onNotify]),
  });

  // Built-in GPU storyboard playback clock
  useEffect(() => {
    if (hasExternalStream || !isPlaying || (apiBaseUrl && !useFallbackPlayback)) return;

    const effectiveRate = gestures.isSpeedBoosting ? 2.0 : playbackRate;
    const intervalMs = 250;
    const timer = window.setInterval(() => {
      setCurrentTime((prev) => {
        const next = prev + (intervalMs / 1000) * effectiveRate;
        if (next >= duration) {
          window.clearInterval(timer);
          onRecordProgress(drama.id, episode.number, duration, duration, true);
          if (autoAdvance) {
            window.setTimeout(() => handleNextEpisodeOrDrama(), 200);
          } else {
            setIsPlaying(false);
          }
          return duration;
        }
        onRecordProgress(drama.id, episode.number, next, duration, false);
        return next;
      });
    }, intervalMs);

    return () => window.clearInterval(timer);
  }, [
    autoAdvance,
    drama.id,
    duration,
    episode.number,
    gestures.isSpeedBoosting,
    handleNextEpisodeOrDrama,
    hasExternalStream,
    apiBaseUrl,
    useFallbackPlayback,
    isPlaying,
    onRecordProgress,
    playbackRate,
  ]);

  const handleShare = async () => {
    const shareText = `正在黄果短剧观看《${drama.title}》第 ${episode.number} 集`;
    try {
      await navigator.clipboard.writeText(
        `${shareText} · ${window.location.href}`
      );
      onNotify('剧集链接已复制');
    } catch {
      onNotify(shareText);
    }
  };

  // Poster decryption fallback
  const preferredPoster = useMemo(() => {
    return effectiveLandscape && drama.heroUrl
      ? drama.heroUrl
      : (episode.posterUrl ?? drama.posterUrl);
  }, [drama.heroUrl, drama.posterUrl, effectiveLandscape, episode.posterUrl]);

  const [decryptedPosterUrl, setDecryptedPosterUrl] = useState<string>(
    () => getCachedDecryptedUrl(preferredPoster) || ''
  );
  const [posterStage, setPosterStage] = useState<
    'decrypting' | 'ready' | 'fallback' | 'placeholder'
  >(() => {
    if (!preferredPoster) return 'placeholder';
    if (getCachedDecryptedUrl(preferredPoster)) return 'ready';
    return 'decrypting';
  });

  useEffect(() => {
    let active = true;
    if (!preferredPoster) {
      setPosterStage('placeholder');
      setDecryptedPosterUrl('');
      return;
    }
    const cached = getCachedDecryptedUrl(preferredPoster);
    if (cached) {
      setDecryptedPosterUrl(cached);
      setPosterStage('ready');
      return;
    }
    setPosterStage('decrypting');
    decryptCoverImage(preferredPoster)
      .then((objUrl) => {
        if (!active) return;
        if (objUrl) {
          setDecryptedPosterUrl(objUrl);
          setPosterStage('ready');
        } else {
          setPosterStage('fallback');
        }
      })
      .catch(() => {
        if (active) setPosterStage('fallback');
      });
    return () => {
      active = false;
    };
  }, [preferredPoster]);

  const resolvedPosterUrl = useMemo(() => {
    return posterStage === 'ready' ? decryptedPosterUrl : '';
  }, [posterStage, decryptedPosterUrl]);

  const storyboardFrames = useMemo(() => {
    const base = episode.storyboardImages?.length
      ? episode.storyboardImages
      : [episode.posterUrl ?? drama.posterUrl];
    if (effectiveLandscape && drama.heroUrl && !base.includes(drama.heroUrl)) {
      return [drama.heroUrl, ...base];
    }
    return base;
  }, [
    drama.heroUrl,
    drama.posterUrl,
    effectiveLandscape,
    episode.posterUrl,
    episode.storyboardImages,
  ]);

  const sceneIndex =
    Math.floor((currentTime / Math.max(duration, 1)) * storyboardFrames.length) %
    storyboardFrames.length;

  const [failedFrames, setFailedFrames] = useState<Set<string>>(() => new Set());
  const rawActiveFrameUrl = storyboardFrames[sceneIndex] ?? drama.posterUrl;
  const activeFrameUrl = useMemo(() => {
    if (!failedFrames.has(rawActiveFrameUrl)) {
      return rawActiveFrameUrl;
    }
    const clean = cleanCoverUrl(rawActiveFrameUrl);
    if (!failedFrames.has(clean) && clean !== rawActiveFrameUrl) {
      return clean;
    }
    return '';
  }, [rawActiveFrameUrl, failedFrames]);

  const syncVideoAspectRatio = useCallback((video: HTMLVideoElement) => {
    if (video.videoWidth > 0 && video.videoHeight > 0) {
      setMediaAspectRatio(video.videoWidth / video.videoHeight);
    }
  }, []);

  const stageBg = useNativeMedia3 ? 'bg-transparent' : 'bg-black';
  const stageContainerClass = isRotatedMobileLandscape
    ? `fixed top-1/2 left-1/2 z-50 w-[100dvh] h-[100vw] -translate-x-1/2 -translate-y-1/2 rotate-90 origin-center rounded-none border-0 ${stageBg}`
    : isFullscreen || isImmersiveLandscape
      ? `fixed inset-0 z-50 w-screen h-[100dvh] rounded-none border-0 ${stageBg}`
      : isLandscape
        ? `relative w-full aspect-video max-h-[78dvh] rounded-2xl lg:rounded-3xl ${stageBg} border border-white/[0.1]`
        : `relative w-full h-[100dvh] md:h-[calc(100dvh-96px)] lg:h-[calc(100dvh-116px)] lg:max-h-[820px] lg:w-[430px] xl:w-[460px] lg:rounded-3xl ${stageBg} border-0 lg:border lg:border-white/[0.1] shrink-0`;

  const showSideEpisodeDrawer = isFullscreen || effectiveLandscape;
  const isControlsVisible = !isCleanMode && hudVisible;
  const isCompactPortrait = !effectiveLandscape && !isFullscreen;
  const shouldLiftLandscapeMedia =
    isCompactPortrait && isLandscapeMedia && effectiveFit === 'contain';

  const landscapePromptTop = useMemo(() => {
    const stageW = stageSize.w || 390;
    const stageH = stageSize.h || 780;
    const safeMaxTop = Math.max(stageH * 0.52, stageH - 210);
    if (!shouldLiftLandscapeMedia || !mediaAspectRatio) {
      return Math.min(safeMaxTop, stageH * 0.62);
    }
    const wrapperH = stageH * 0.88;
    const opticalCenterY = stageH * 0.44;
    const renderedVideoH = Math.min(wrapperH, stageW / Math.max(mediaAspectRatio, 1.05));
    const idealTop = opticalCenterY + renderedVideoH / 2 + 16;
    return Math.round(Math.min(safeMaxTop, Math.max(stageH * 0.5, idealTop)));
  }, [mediaAspectRatio, shouldLiftLandscapeMedia, stageSize.h, stageSize.w]);

  return (
    <div
      className={
        isLandscape && !isImmersiveOverlay
          ? 'max-w-7xl mx-auto px-4 sm:px-6 lg:px-8 py-4 lg:py-6 space-y-6'
          : 'lg:max-w-7xl lg:mx-auto lg:px-8 lg:py-6'
      }
    >
      <div
        className={
          isLandscape && !isImmersiveOverlay
            ? 'flex flex-col gap-6'
            : 'flex flex-col lg:flex-row lg:items-stretch lg:justify-center gap-6'
        }
      >
        {/* Main Immersive Theater Stage */}
        <div
          id="theater-stage"
          data-testid="theater-stage"
          ref={stageRef}
          onMouseMove={pokeHud}
          onTouchStart={gestures.handleTouchStart}
          onTouchMove={gestures.handleTouchMove}
          onTouchEnd={gestures.handleTouchEnd}
          onTouchCancel={gestures.handleTouchEnd}
          className={`${stageContainerClass} touch-stage overflow-hidden`}
        >
          {/* Vertical Drag & Peeking Canvas */}
          <div
            className="absolute inset-0 w-full h-full overflow-hidden"
            style={{
              transform:
                gestures.dragDeltaY !== 0
                  ? `translate3d(0, ${gestures.dragDeltaY}px, 0)`
                  : undefined,
              transition: gestures.isDraggingEpisode
                ? 'none'
                : 'transform 240ms cubic-bezier(0.16, 1, 0.3, 1)',
            }}
          >
            {effectiveFit === 'contain' && activeFrameUrl && (
              <img
                src={activeFrameUrl}
                alt=""
                aria-hidden="true"
                referrerPolicy="no-referrer"
                className="absolute inset-0 h-full w-full object-cover scale-110 blur-2xl opacity-20 pointer-events-none"
              />
            )}

            <div
              className={`absolute inset-x-0 top-0 transition-[bottom] duration-200 ${
                shouldLiftLandscapeMedia ? 'bottom-[12%]' : 'bottom-0'
              }`}
            >
              {/* Poster-to-First-Frame Layer */}
              {posterStage !== 'placeholder' && resolvedPosterUrl ? (
                <img
                  src={resolvedPosterUrl}
                  alt={drama.title}
                  referrerPolicy="no-referrer"
                  onError={() => setPosterStage('placeholder')}
                  className={`absolute inset-0 h-full w-full ${mediaFitClass} transition-opacity duration-200 ${
                    hasExternalStream && videoReady ? 'opacity-0' : 'opacity-100'
                  }`}
                />
              ) : (
                <div
                  data-testid="cover-placeholder"
                  className={`cover-placeholder absolute inset-0 h-full w-full flex flex-col items-center justify-center p-6 bg-gradient-to-br from-[#1D202A] via-[#14161D] to-[#0B0C10] ${
                    hasExternalStream && videoReady ? 'opacity-0' : 'opacity-100'
                  }`}
                >
                  <div className="w-12 h-12 rounded-full bg-amber-500/15 border border-amber-500/25 flex items-center justify-center text-amber-400 mb-2">
                    <Play className="w-6 h-6 fill-current ml-0.5" aria-hidden="true" />
                  </div>
                  <span className="text-sm font-semibold text-slate-100 line-clamp-1">
                    {drama.title}
                  </span>
                  <span className="text-xs text-slate-400 mt-1">
                    第 {episode.number} 集
                  </span>
                </div>
              )}

              {/* Mode A: Real HLS / MP4 Video */}
              {hasExternalStream ? (
                <video
                  ref={videoRef}
                  playsInline
                  preload="auto"
                  poster={resolvedPosterUrl || undefined}
                  onLoadedMetadata={(e) => {
                    if (useNativeMedia3) return;
                    const dur = e.currentTarget.duration;
                    if (Number.isFinite(dur) && dur > 0) setDuration(dur);
                    syncVideoAspectRatio(e.currentTarget);
                  }}
                  onResize={(e) => {
                    if (useNativeMedia3) return;
                    syncVideoAspectRatio(e.currentTarget);
                  }}
                  onPlaying={(e) => {
                    if (useNativeMedia3) return;
                    syncVideoAspectRatio(e.currentTarget);
                    setVideoReady(true);
                    setIsBuffering(false);
                    setStreamError(null);
                  }}
                  onWaiting={() => {
                    if (!useNativeMedia3) setIsBuffering(true);
                  }}
                  onStalled={() => {
                    if (!useNativeMedia3) setIsBuffering(true);
                  }}
                  onTimeUpdate={(e) => {
                    if (useNativeMedia3) return;
                    const v = e.currentTarget;
                    setCurrentTime(v.currentTime);
                    if (v.buffered.length > 0 && v.duration > 0) {
                      setBufferedRatio(
                        v.buffered.end(v.buffered.length - 1) / v.duration
                      );
                    }
                    onRecordProgress(
                      drama.id,
                      episode.number,
                      v.currentTime,
                      v.duration || duration,
                      false
                    );
                  }}
                  onEnded={() => {
                    if (useNativeMedia3) return;
                    onRecordProgress(drama.id, episode.number, duration, duration, true);
                    if (autoAdvance) {
                      handleNextEpisodeOrDrama();
                    } else {
                      setIsPlaying(false);
                    }
                  }}
                  onError={(e) => {
                    if (useNativeMedia3) return;
                    const mediaErr = e.currentTarget.error;
                    handlePlaybackStreamError({
                      message:
                        mediaErr?.message ||
                        '片源流暂时无法播放，请重试播放或切换其他极速线路。',
                      isAuthOrExpired: isAuthOrExpiredMessage(mediaErr?.message),
                    });
                  }}
                  className={
                    useNativeMedia3
                      ? 'opacity-0 pointer-events-none w-full h-full'
                      : `absolute inset-0 h-full w-full ${mediaFitClass} transition-opacity duration-200 ${
                          videoReady ? 'opacity-100' : 'opacity-0'
                        }`
                  }
                />
              ) : (
                /* Mode B: Storyboard Preview Engine */
                <div className="absolute inset-0 overflow-hidden">
                  {activeFrameUrl && (
                    <img
                      key={`${drama.id}-${episode.number}-${sceneIndex}-${effectiveFit}`}
                      src={activeFrameUrl}
                      alt={`${drama.title} 第 ${episode.number} 集`}
                      referrerPolicy="no-referrer"
                      onLoad={(e) => {
                        const img = e.currentTarget;
                        if (img.naturalWidth > 0 && img.naturalHeight > 0) {
                          setMediaAspectRatio(img.naturalWidth / img.naturalHeight);
                        }
                      }}
                      onError={() =>
                        setFailedFrames((prev) => new Set(prev).add(rawActiveFrameUrl))
                      }
                      className={`h-full w-full ${mediaFitClass} ${
                        sceneIndex % 2 === 0 ? 'animate-cinema-in' : 'animate-cinema-out'
                      } ${!isPlaying ? 'cinema-paused' : ''}`}
                    />
                  )}
                </div>
              )}
            </div>
          </div>

          {/* Screen Brightness Overlay */}
          <div
            className="absolute inset-0 bg-black pointer-events-none transition-opacity duration-75 z-20"
            style={{ opacity: Math.max(0, 1 - gestures.brightness) }}
            aria-hidden="true"
          />

          {/* Floating Hearts & Gesture HUDs */}
          <FloatingHearts hearts={gestures.hearts} />
          <SpeedBoostHUD visible={gestures.isSpeedBoosting} rate={2.0} />
          <VerticalSliderHUD
            visible={gestures.isAdjustingBrightness}
            type="brightness"
            value={gestures.brightness}
          />
          <VerticalSliderHUD
            visible={gestures.isAdjustingVolume}
            type="volume"
            value={gestures.volume}
            isMuted={isMuted}
          />
          <SeekHUD
            visible={Boolean(gestures.seekHUD?.visible)}
            targetTime={gestures.seekHUD?.targetTime ?? 0}
            duration={duration}
            deltaSeconds={gestures.seekHUD?.deltaSeconds ?? 0}
          />
          <SwipePeekIndicator
            dragDeltaY={gestures.dragDeltaY}
            currentEpisode={episode.number}
            totalEpisodes={drama.episodes.length}
            nextEpisodeTitle={nextEpisode?.title}
            prevEpisodeTitle={
              drama.episodes.find((ep) => ep.number === episode.number - 1)?.title
            }
            hasNextDrama={dramas.length > 1}
          />

          {/* Clean Mode Floating Exit */}
          {isCleanMode && (
            <div
              data-no-gesture="true"
              className={`absolute z-40 ${
                isRotatedMobileLandscape
                  ? 'bottom-4 right-[calc(env(safe-area-inset-bottom,0px)+16px)]'
                  : 'bottom-[calc(env(safe-area-inset-bottom,0px)+20px)] right-[calc(env(safe-area-inset-right,0px)+16px)]'
              }`}
            >
              <button
                type="button"
                onClick={() => {
                  setIsCleanMode(false);
                  pokeHud();
                }}
                aria-label="退出清屏"
                className="min-h-[40px] px-4 rounded-full bg-black/70 hover:bg-black/90 backdrop-blur-md border border-white/20 text-xs text-white font-medium inline-flex items-center gap-1.5 shadow-2xl active:scale-95 transition-transform"
              >
                <Eye className="w-4 h-4 text-amber-400" aria-hidden="true" />
                <span>退出清屏</span>
              </button>
            </div>
          )}

          {/* Cinematic Contrast Scrims */}
          <div
            className={`absolute inset-x-0 top-0 h-28 bg-gradient-to-b from-black/80 via-black/30 to-transparent pointer-events-none transition-opacity duration-200 ${
              isControlsVisible ? 'opacity-100' : 'opacity-0'
            }`}
          />
          <div
            className={`absolute inset-x-0 bottom-0 h-64 bg-gradient-to-t from-black/90 via-black/45 to-transparent pointer-events-none transition-opacity duration-200 ${
              isControlsVisible ? 'opacity-100' : 'opacity-0'
            }`}
          />

          {/* Stage Tap Surface */}
          <div
            role="button"
            tabIndex={0}
            aria-label={isPlaying ? '暂停播放' : '继续播放'}
            onClick={gestures.handleStageMouseClick}
            onDoubleClick={() => {
              if (Date.now() - gestures.lastTouchHandledAtRef.current < 600) return;
              void toggleFullscreen();
            }}
            onKeyDown={(e) => {
              if (e.key === 'Enter' || e.key === ' ') {
                e.preventDefault();
                togglePlayPause();
              }
            }}
            className={`absolute inset-0 z-10 w-full h-full flex items-center justify-center focus:outline-none cursor-pointer ${
              shouldLiftLandscapeMedia ? 'pb-[12%]' : ''
            }`}
          >
            {!isPlaying && !streamError && !isCleanMode && (
              <span className="w-16 h-16 rounded-full bg-black/55 backdrop-blur-md border border-white/20 flex items-center justify-center text-white shadow-xl pointer-events-none">
                <Play className="w-7 h-7 fill-current ml-1" aria-hidden="true" />
              </span>
            )}
          </div>

          {/* One-Tap Fullscreen CTA anchored beneath horizontal videos in portrait */}
          {isCompactPortrait && isLandscapeMedia && !streamError && !isCleanMode && (
            <div
              data-no-gesture="true"
              style={{ top: `${landscapePromptTop}px` }}
              className={`absolute left-1/2 -translate-x-1/2 z-20 transition-opacity duration-200 ${
                isControlsVisible ? 'opacity-100' : 'opacity-0 pointer-events-none'
              }`}
            >
              <button
                type="button"
                onClick={() => void toggleLandscape()}
                aria-label="横屏全屏观看"
                className="min-h-[40px] px-4 rounded-full bg-white/[0.12] hover:bg-white/[0.2] active:scale-95 backdrop-blur-md border border-white/20 text-white text-xs font-semibold inline-flex items-center gap-1.5 shadow-lg transition-all whitespace-nowrap"
              >
                <Maximize className="w-3.5 h-3.5 text-amber-400 shrink-0" aria-hidden="true" />
                <span>全屏观看</span>
              </button>
            </div>
          )}

          {/* Buffering Indicator */}
          {(isBuffering || isResolvingStream) && !streamError && (
            <div
              className={`absolute inset-0 z-20 flex items-center justify-center pointer-events-none ${
                shouldLiftLandscapeMedia ? 'pb-[12%]' : ''
              }`}
            >
              <div className="px-4 py-2.5 rounded-2xl bg-black/75 backdrop-blur-md border border-white/15 flex items-center gap-2 text-xs text-slate-100">
                <Loader2
                  className="w-4 h-4 animate-spin text-amber-400"
                  aria-hidden="true"
                />
                <span>缓冲中...</span>
              </div>
            </div>
          )}

          {/* Stream Error Recovery Overlay */}
          {streamError && (
            <StreamErrorOverlay
              message={streamError}
              currentLineLabel={currentLineLabel}
              isRetrying={isRetryingStream}
              onRetry={triggerManualRetry}
              onSwitchLine={handleOpenLineSelectorAction}
              onUseStoryboardFallback={() => {
                setStreamError(null);
                setUseFallbackPlayback(true);
                onNotify('已切换至剧照预览模式');
              }}
            />
          )}

          {/* Top Bar inside Stage */}
          <div
            data-no-gesture="true"
            className={`absolute top-0 inset-x-0 z-20 transition-opacity duration-200 ${
              isRotatedMobileLandscape
                ? 'pt-2 pl-[calc(env(safe-area-inset-top,0px)+14px)] pr-[calc(env(safe-area-inset-bottom,0px)+14px)]'
                : 'pt-safe pl-[calc(env(safe-area-inset-left,0px)+12px)] pr-[calc(env(safe-area-inset-right,0px)+12px)] sm:px-4'
            } ${
              isControlsVisible ? 'opacity-100' : 'opacity-0 pointer-events-none'
            }`}
          >
            <div className="h-14 flex items-center justify-between gap-2">
              <div className="min-w-0 flex items-center gap-1.5">
                <button
                  type="button"
                  onClick={() => {
                    if (isLandscape) {
                      void toggleLandscape();
                    } else if (isFullscreen) {
                      void toggleFullscreen();
                    } else {
                      onExitTheater?.();
                    }
                  }}
                  aria-label="返回"
                  className="min-h-[44px] min-w-[44px] -ml-1 rounded-full hover:bg-black/40 text-white flex items-center justify-center transition-colors shrink-0 active:scale-95"
                >
                  <ArrowLeft className="w-5 h-5" aria-hidden="true" />
                </button>

                <div className="min-w-0">
                  <p className="text-sm font-semibold text-white truncate leading-tight">
                    {drama.title}
                  </p>
                  <div className="flex items-center gap-1.5 text-xs text-slate-300 font-mono tabular-nums">
                    <span>第 {episode.number} 集</span>
                    {useFallbackPlayback && (
                      <>
                        <span aria-hidden="true">·</span>
                        <button
                          type="button"
                          onClick={triggerManualRetry}
                          className="text-amber-300 underline underline-offset-2"
                        >
                          预览模式(重试)
                        </button>
                      </>
                    )}
                  </div>
                </div>
              </div>

              <div className="flex items-center gap-1 shrink-0">
                <button
                  type="button"
                  onClick={handlePrevEpisodeOrDrama}
                  aria-label="上一集"
                  className="hidden md:flex min-h-[40px] min-w-[40px] rounded-full bg-black/40 hover:bg-black/65 text-white items-center justify-center transition-colors"
                >
                  <ChevronUp className="w-5 h-5" aria-hidden="true" />
                </button>
                <button
                  type="button"
                  onClick={handleNextEpisodeOrDrama}
                  aria-label="下一集"
                  className="hidden md:flex min-h-[40px] min-w-[40px] rounded-full bg-black/40 hover:bg-black/65 text-white items-center justify-center transition-colors"
                >
                  <ChevronDown className="w-5 h-5" aria-hidden="true" />
                </button>

                <button
                  type="button"
                  onClick={() => {
                    setIsCleanMode(true);
                    onNotify('已清屏，点右下角退出');
                  }}
                  aria-label="清屏模式"
                  className="min-h-[44px] min-w-[44px] rounded-full bg-black/35 hover:bg-black/60 backdrop-blur-sm text-white flex items-center justify-center transition-colors active:scale-95"
                >
                  <EyeOff className="w-[18px] h-[18px]" aria-hidden="true" />
                </button>

                <button
                  type="button"
                  onClick={openMoreSheet}
                  aria-label="更多播放设置"
                  className="min-h-[44px] min-w-[44px] rounded-full bg-black/35 hover:bg-black/60 backdrop-blur-sm text-white flex items-center justify-center transition-colors active:scale-95"
                >
                  <MoreHorizontal className="w-5 h-5" aria-hidden="true" />
                </button>
              </div>
            </div>
          </div>

          {/* Right-Edge Ergonomic Thumb Rail (Portrait Only) */}
          {isCompactPortrait && (
            <div
              data-no-gesture="true"
              className={`absolute right-2.5 bottom-[calc(env(safe-area-inset-bottom,0px)+144px)] z-20 flex flex-col items-center gap-3 transition-opacity duration-200 ${
                isControlsVisible ? 'opacity-100' : 'opacity-0 pointer-events-none'
              }`}
            >
              <button
                type="button"
                onClick={() => onToggleLike(drama.id, episode.number)}
                aria-label={isLiked ? '取消点赞' : '点赞本集'}
                className="min-h-[48px] min-w-[48px] flex flex-col items-center justify-center gap-1 text-white active:scale-90 transition-transform"
              >
                <span
                  className={`w-11 h-11 rounded-full flex items-center justify-center backdrop-blur-md transition-colors ${
                    isLiked
                      ? 'bg-amber-500/25 text-amber-400'
                      : 'bg-black/40 text-white'
                  }`}
                >
                  <Heart
                    className={`w-6 h-6 ${isLiked ? 'fill-current' : ''}`}
                    aria-hidden="true"
                  />
                </span>
                <span className="text-[11px] font-mono tabular-nums text-white drop-shadow">
                  {formatLikes(likeCount)}
                </span>
              </button>

              <button
                type="button"
                onClick={() => onToggleFollow(drama.id)}
                aria-label={isFollowed ? '取消追剧' : '加入追剧'}
                className="min-h-[48px] min-w-[48px] flex flex-col items-center justify-center gap-1 text-white active:scale-90 transition-transform"
              >
                <span
                  className={`w-11 h-11 rounded-full flex items-center justify-center backdrop-blur-md transition-colors ${
                    isFollowed
                      ? 'bg-amber-500/25 text-amber-400'
                      : 'bg-black/40 text-white'
                  }`}
                >
                  {isFollowed ? (
                    <BookmarkCheck className="w-6 h-6" aria-hidden="true" />
                  ) : (
                    <Bookmark className="w-6 h-6" aria-hidden="true" />
                  )}
                </span>
                <span className="text-[11px] text-white drop-shadow">
                  {isFollowed ? '已追' : '追剧'}
                </span>
              </button>

              <button
                type="button"
                onClick={openEpisodeSheet}
                aria-label="打开选集"
                className="min-h-[48px] min-w-[48px] flex flex-col items-center justify-center gap-1 text-white active:scale-90 transition-transform"
              >
                <span className="w-11 h-11 rounded-full bg-black/40 backdrop-blur-md flex items-center justify-center">
                  <ListVideo className="w-6 h-6" aria-hidden="true" />
                </span>
                <span className="text-[11px] text-white drop-shadow">选集</span>
              </button>

              <button
                type="button"
                onClick={handleShare}
                aria-label="分享剧集"
                className="min-h-[48px] min-w-[48px] flex flex-col items-center justify-center gap-1 text-white active:scale-90 transition-transform"
              >
                <span className="w-11 h-11 rounded-full bg-black/40 backdrop-blur-md flex items-center justify-center">
                  <Share2 className="w-5 h-5" aria-hidden="true" />
                </span>
                <span className="text-[11px] text-white drop-shadow">分享</span>
              </button>
            </div>
          )}

          {/* Bottom Info + Scrubber + Episode Strip */}
          <div
            data-no-gesture="true"
            className={`absolute bottom-0 inset-x-0 z-20 pt-2 space-y-1.5 ${
              isRotatedMobileLandscape
                ? 'pl-[calc(env(safe-area-inset-top,0px)+14px)] pr-[calc(env(safe-area-inset-bottom,0px)+14px)] pb-3'
                : 'pl-[calc(env(safe-area-inset-left,0px)+14px)] pr-[calc(env(safe-area-inset-right,0px)+14px)] sm:px-4 pb-[calc(env(safe-area-inset-bottom,0px)+10px)]'
            }`}
          >
            {isControlsVisible && isCompactPortrait && (
              <div className="pr-16 space-y-1 pointer-events-none">
                <p className="text-xs sm:text-sm text-white/95 line-clamp-2 leading-snug drop-shadow">
                  {episode.hook || drama.tagline}
                </p>
                <div className="flex flex-wrap items-center gap-1.5 text-[11px] text-slate-300/90 pointer-events-auto drop-shadow pt-0.5">
                  <span className="text-amber-300 font-medium">{drama.category}</span>
                  {drama.genres.slice(0, 3).map((tag) => (
                    <button
                      key={tag}
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation();
                        onSelectTag?.(tag);
                        onExitTheater?.();
                      }}
                      title={`查看 ${tag} 短剧`}
                      className="hg-tag px-1.5 py-0.2 rounded-[3px] text-[10px] font-normal leading-[13px] bg-[#ffd21c]/15 text-[#ffd21c] border border-[#ffd21c]/30 hover:bg-[#ffd21c]/25 hover:border-[#ffd21c]/60 transition-colors"
                    >
                      {tag}
                    </button>
                  ))}
                  {nextEpisode && preloadTriggered && (
                    <span className="text-emerald-400 text-[10px] ml-1">· 下集已就绪</span>
                  )}
                </div>
              </div>
            )}

            <PlayerProgressOverlay
              currentTime={currentTime}
              duration={duration}
              bufferedRatio={bufferedRatio}
              subtitlesEnabled={subtitlesEnabled}
              subtitles={episode.subtitles}
              isPlaying={isPlaying}
              onSeek={handleSeek}
              showControls={isControlsVisible}
              compactPortrait={isCompactPortrait}
              isRotated90={isRotatedMobileLandscape}
            />

            {isCompactPortrait ? (
              <div
                className={`flex items-center gap-2 transition-opacity duration-200 ${
                  isControlsVisible ? 'opacity-100' : 'opacity-0 pointer-events-none'
                }`}
              >
                <button
                  type="button"
                  onClick={openEpisodeSheet}
                  className="flex-1 min-h-[44px] px-3.5 rounded-xl bg-white/[0.12] hover:bg-white/[0.18] backdrop-blur-md text-left flex items-center justify-between gap-2 text-white active:scale-[0.99] transition-all"
                >
                  <div className="flex items-center gap-2 min-w-0">
                    <ListVideo
                      className="w-4 h-4 text-amber-400 shrink-0"
                      aria-hidden="true"
                    />
                    <span className="text-xs sm:text-sm font-medium truncate tabular-nums">
                      选集 · 第 {episode.number} 集 / 共 {drama.episodes.length} 集
                    </span>
                  </div>
                  <ChevronRight
                    className="w-4 h-4 text-slate-300 shrink-0"
                    aria-hidden="true"
                  />
                </button>

                <button
                  type="button"
                  onClick={cyclePlaybackRate}
                  aria-label="快捷切换倍速"
                  className="min-h-[44px] px-3.5 rounded-xl bg-white/[0.12] hover:bg-white/[0.18] backdrop-blur-md text-xs font-mono tabular-nums font-semibold text-amber-300 whitespace-nowrap shrink-0 active:scale-95 transition-transform"
                >
                  {playbackRate}x
                </button>
              </div>
            ) : (
              <div
                className={`flex items-center justify-between gap-2 pt-0.5 transition-opacity duration-200 ${
                  isControlsVisible ? 'opacity-100' : 'opacity-0 pointer-events-none'
                }`}
              >
                <div className="flex items-center gap-1.5">
                  <button
                    type="button"
                    onClick={togglePlayPause}
                    aria-label={isPlaying ? '暂停' : '播放'}
                    className="min-h-[40px] min-w-[40px] rounded-xl bg-white/10 hover:bg-white/15 text-white flex items-center justify-center shrink-0"
                  >
                    {isPlaying ? (
                      <Pause className="w-4 h-4" aria-hidden="true" />
                    ) : (
                      <Play className="w-4 h-4 fill-current ml-0.5" aria-hidden="true" />
                    )}
                  </button>

                  <button
                    type="button"
                    onClick={() => setIsMuted((m) => !m)}
                    aria-label={isMuted ? '取消静音' : '静音'}
                    className="min-h-[40px] min-w-[40px] rounded-xl bg-white/10 hover:bg-white/15 text-white flex items-center justify-center shrink-0"
                  >
                    {isMuted ? (
                      <VolumeX className="w-4 h-4 text-slate-300" aria-hidden="true" />
                    ) : (
                      <Volume2 className="w-4 h-4" aria-hidden="true" />
                    )}
                  </button>

                  <button
                    type="button"
                    onClick={() => onToggleFollow(drama.id)}
                    className={`min-h-[40px] px-3 rounded-xl text-xs font-medium inline-flex items-center gap-1.5 whitespace-nowrap shrink-0 ${
                      isFollowed
                        ? 'bg-amber-500/20 text-amber-300'
                        : 'bg-white/10 text-white hover:bg-white/15'
                    }`}
                  >
                    {isFollowed ? (
                      <BookmarkCheck className="w-3.5 h-3.5" aria-hidden="true" />
                    ) : (
                      <Bookmark className="w-3.5 h-3.5" aria-hidden="true" />
                    )}
                    <span>{isFollowed ? '已追剧' : '追剧'}</span>
                  </button>
                </div>

                <div className="flex items-center gap-1.5">
                  <button
                    type="button"
                    onClick={openEpisodeSheet}
                    className="min-h-[40px] px-3 rounded-xl bg-white/10 hover:bg-white/15 text-xs font-medium text-white inline-flex items-center gap-1.5 whitespace-nowrap shrink-0"
                  >
                    <ListVideo className="w-3.5 h-3.5 text-amber-400" aria-hidden="true" />
                    <span>选集</span>
                  </button>

                  <button
                    type="button"
                    onClick={cyclePlaybackRate}
                    className="min-h-[40px] px-3 rounded-xl bg-white/10 hover:bg-white/15 text-xs font-mono tabular-nums text-white whitespace-nowrap shrink-0"
                  >
                    {playbackRate}x
                  </button>

                  <button
                    type="button"
                    onClick={() => void toggleLandscape()}
                    className="min-h-[40px] px-3 rounded-xl bg-white/10 hover:bg-white/15 text-xs font-medium text-white inline-flex items-center gap-1 whitespace-nowrap shrink-0"
                  >
                    <Smartphone className="w-3.5 h-3.5 text-amber-400" aria-hidden="true" />
                    <span>竖屏</span>
                  </button>

                  {!isRotatedMobileLandscape && (
                    <button
                      type="button"
                      onClick={() => void toggleFullscreen()}
                      aria-label={isFullscreen ? '退出全屏' : '全屏'}
                      className="min-h-[40px] min-w-[40px] rounded-xl bg-white/10 hover:bg-white/15 text-white flex items-center justify-center shrink-0"
                    >
                      {isFullscreen ? (
                        <Minimize className="w-4 h-4" aria-hidden="true" />
                      ) : (
                        <Maximize className="w-4 h-4" aria-hidden="true" />
                      )}
                    </button>
                  )}
                </div>
              </div>
            )}
          </div>

          {/* Episode Bottom Sheet / Side Drawer */}
          {showEpisodeSheet && (
            <div
              data-no-gesture="true"
              className={`absolute inset-0 z-40 flex bg-black/65 backdrop-blur-sm ${
                showSideEpisodeDrawer
                  ? 'justify-end items-stretch'
                  : 'items-end justify-center'
              }`}
              onClick={() => setShowEpisodeSheet(false)}
            >
              <div
                role="dialog"
                aria-modal="true"
                aria-label="选集列表"
                onClick={(e) => e.stopPropagation()}
                className={
                  showSideEpisodeDrawer
                    ? `w-80 sm:w-96 max-w-[85%] h-full bg-[#14161D]/95 backdrop-blur-md border-l border-white/15 p-5 flex flex-col ${
                        isRotatedMobileLandscape
                          ? 'pr-[calc(env(safe-area-inset-bottom,0px)+18px)]'
                          : ''
                      }`
                    : 'animate-sheet-up w-full max-w-xl max-h-[72dvh] rounded-t-3xl bg-[#14161D] border-t border-white/15 px-4 sm:px-5 pt-2.5 pb-[calc(env(safe-area-inset-bottom,0px)+18px)] flex flex-col shadow-2xl'
                }
              >
                {!showSideEpisodeDrawer && (
                  <div className="w-10 h-1 rounded-full bg-white/20 mx-auto mb-2.5 shrink-0" />
                )}
                <div className="flex-1 min-h-0 overflow-hidden">
                  <EpisodeSelectorGrid
                    drama={drama}
                    currentEpisodeNumber={episode.number}
                    watchedMaxEpisode={episode.number}
                    onSelectEpisode={(epNum) =>
                      onSelectDramaEpisode(drama.id, epNum, 0)
                    }
                    onClose={() => setShowEpisodeSheet(false)}
                  />
                </div>
              </div>
            </div>
          )}

          {/* More Playback Settings Sheet */}
          <PlayerMoreSheet
            visible={showMoreSheet}
            isRotatedMobileLandscape={isRotatedMobileLandscape}
            playbackRate={playbackRate}
            preferredQuality={preferredQuality}
            autoAdvance={autoAdvance}
            subtitlesEnabled={subtitlesEnabled}
            isMuted={isMuted}
            effectiveLandscape={effectiveLandscape}
            fitMode={fitMode}
            currentLineLabel={currentLineLabel}
            onClose={() => setShowMoreSheet(false)}
            onSelectRate={(rate) => {
              setPlaybackRate(rate);
              onNotify(`已切换为 ${rate}x 倍速`);
            }}
            onChangeQuality={(quality) => {
              onChangeQuality(quality);
              const label =
                quality === 'auto'
                  ? '自动'
                  : quality.toUpperCase();
              onNotify(`清晰度已设为 ${label}`);
            }}
            onToggleAutoAdvance={() => {
              const next = !autoAdvance;
              setAutoAdvance(next);
              onNotify(next ? '自动连播已开启' : '自动连播已关闭');
            }}
            onToggleSubtitles={() => {
              const next = !subtitlesEnabled;
              setSubtitlesEnabled(next);
              onNotify(next ? '字幕已开启' : '字幕已关闭');
            }}
            onToggleMute={() => setIsMuted((m) => !m)}
            onToggleLandscape={() => void toggleLandscape()}
            onCycleFitMode={() => {
              const nextFit: FitMode =
                fitMode === 'auto'
                  ? 'contain'
                  : fitMode === 'contain'
                    ? 'cover'
                    : 'auto';
              setFitMode(nextFit);
              onNotify(
                nextFit === 'auto'
                  ? '画面：智能适配（横屏完整 / 竖屏铺满）'
                  : nextFit === 'contain'
                    ? '画面：完整显示'
                    : '画面：铺满屏幕'
              );
            }}
            onOpenLineSelector={onOpenLineSelector}
          />
        </div>

        {/* Desktop Side Panel (Vertical Mode) OR Wide Strip Below Stage (Desktop Landscape) */}
        {!isImmersiveOverlay && (
          <aside
            className={
              isLandscape
                ? 'hidden md:grid rounded-3xl bg-[#14161D] border border-white/[0.08] p-6 grid-cols-1 lg:grid-cols-12 gap-6 items-start'
                : 'hidden lg:flex flex-col w-[380px] xl:w-[420px] h-[calc(100dvh-116px)] max-h-[820px] rounded-3xl bg-[#14161D] border border-white/[0.08] p-6 overflow-hidden'
            }
          >
            <div
              className={
                isLandscape
                  ? 'lg:col-span-5 space-y-3'
                  : 'space-y-3 pb-5 border-b border-white/[0.08]'
              }
            >
              <div className="flex items-start justify-between gap-3">
                <div className="min-w-0">
                  <h2 className="text-xl font-bold text-white truncate">
                    {drama.title}
                  </h2>
                  <div className="flex flex-wrap items-center gap-1.5 mt-1.5">
                    <span className="px-1.5 py-0.5 rounded-[3px] text-[10px] font-medium bg-amber-500/15 text-amber-300 border border-amber-500/30">
                      {drama.category}
                    </span>
                    {drama.genres.map((tag) => (
                      <button
                        key={tag}
                        type="button"
                        onClick={() => {
                          onSelectTag?.(tag);
                          onExitTheater?.();
                        }}
                        className="hg-tag px-2 py-0.5 rounded-[3px] text-[10px] font-normal leading-[15px] bg-[#ffd21c]/10 text-[#ffd21c] border border-[#ffd21c]/25 hover:bg-[#ffd21c]/20 hover:border-[#ffd21c]/50 transition-colors"
                      >
                        {tag}
                      </button>
                    ))}
                    {drama.releaseYear && (
                      <span className="text-[11px] text-slate-500 font-mono ml-0.5">
                        · {drama.releaseYear}
                      </span>
                    )}
                  </div>
                </div>
                <button
                  type="button"
                  onClick={() => onToggleFollow(drama.id)}
                  className={`min-h-[40px] px-3.5 rounded-xl text-xs font-semibold inline-flex items-center gap-1.5 transition-colors whitespace-nowrap shrink-0 ${
                    isFollowed
                      ? 'bg-amber-500/20 text-amber-300 border border-amber-400/40'
                      : 'bg-amber-500 hover:bg-amber-400 text-[#0B0C10]'
                  }`}
                >
                  {isFollowed ? (
                    <>
                      <BookmarkCheck className="w-4 h-4" aria-hidden="true" />
                      <span>已追剧</span>
                    </>
                  ) : (
                    <>
                      <Bookmark className="w-4 h-4" aria-hidden="true" />
                      <span>追剧</span>
                    </>
                  )}
                </button>
              </div>

              <p className="text-xs text-slate-300 leading-relaxed line-clamp-3">
                {drama.synopsis}
              </p>

              <p className="text-xs text-slate-500 pt-1">
                快捷键：空格暂停 · F 全屏 · L 横竖屏 · ↑↓ 切集 · ←→ 快进
              </p>
            </div>

            <div
              className={
                isLandscape
                  ? 'lg:col-span-7 max-h-[320px] flex flex-col'
                  : 'flex-1 min-h-0 pt-4'
              }
            >
              <EpisodeSelectorGrid
                drama={drama}
                currentEpisodeNumber={episode.number}
                watchedMaxEpisode={episode.number}
                onSelectEpisode={(epNum) =>
                  onSelectDramaEpisode(drama.id, epNum, 0)
                }
              />
            </div>

            {!isLandscape && (
              <div className="pt-4 border-t border-white/[0.08] flex items-center justify-between text-xs text-slate-400">
                <span>支持上下滑切集 · 右上角更多设置</span>
                <span className="font-mono text-amber-400 tabular-nums">
                  {episode.number}/{drama.episodes.length}
                </span>
              </div>
            )}
          </aside>
        )}
      </div>
    </div>
  );
}
