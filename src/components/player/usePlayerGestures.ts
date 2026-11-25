import {
  useEffect,
  useRef,
  useState,
  type MutableRefObject,
  type TouchEvent,
} from 'react';
import Media3Player from '../../plugins/media3Player';
import type { PlaybackRate } from '../../types/drama';
import type { HeartBubble } from './FloatingHearts';

export interface SeekHUDState {
  visible: boolean;
  targetTime: number;
  deltaSeconds: number;
}

export interface UsePlayerGesturesOptions {
  stageRef: MutableRefObject<HTMLDivElement | null>;
  videoRef: MutableRefObject<HTMLVideoElement | null>;
  currentTimeRef: MutableRefObject<number>;
  useNativeMedia3: boolean;
  isRotatedMobileLandscape: boolean;
  effectiveLandscape: boolean;
  isFullscreen: boolean;
  hudVisible: boolean;
  isCleanMode: boolean;
  showEpisodeSheet: boolean;
  showMoreSheet: boolean;
  duration: number;
  playbackRate: PlaybackRate;
  isMuted: boolean;
  isLiked: boolean;
  episodeNumber: number;
  totalEpisodes: number;
  dramasCount: number;
  dramaId: string;
  onExitCleanMode: () => void;
  onPokeHud: () => void;
  onTogglePlayPause: () => void;
  onSeek: (seconds: number) => void;
  onToggleLike: (dramaId: string, episodeNumber: number) => void;
  onNextEpisodeOrDrama: () => void;
  onPrevEpisodeOrDrama: () => void;
  onToggleFullscreen: () => void;
  onToggleLandscape: () => void;
  onCloseMoreSheet: () => void;
  onCloseEpisodeSheet: () => void;
  onExitFullscreenState: () => void;
  onExitLandscapeState: () => void;
  onSetMuted: (muted: boolean) => void;
  onNotify: (message: string) => void;
}

/**
 * Conflict-free HongGuo/TikTok touch gesture state machine & desktop keyboard shortcuts:
 * - Single tap: toggle play/pause (or reveal HUD / exit clean mode)
 * - Double tap: heart burst + like
 * - Long press (>400ms): 2.0x speed boost
 * - Horizontal drag: seek preview + commit
 * - Vertical drag: left 30% brightness, right 30% volume, center 40% episode swipe
 */
export function usePlayerGestures({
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
  episodeNumber,
  totalEpisodes,
  dramasCount,
  dramaId,
  onExitCleanMode,
  onPokeHud,
  onTogglePlayPause,
  onSeek,
  onToggleLike,
  onNextEpisodeOrDrama,
  onPrevEpisodeOrDrama,
  onToggleFullscreen,
  onToggleLandscape,
  onCloseMoreSheet,
  onCloseEpisodeSheet,
  onExitFullscreenState,
  onExitLandscapeState,
  onSetMuted,
  onNotify,
}: UsePlayerGesturesOptions) {
  const [hearts, setHearts] = useState<HeartBubble[]>([]);
  const [isSpeedBoosting, setIsSpeedBoosting] = useState(false);
  const [brightness, setBrightness] = useState(1.0);
  const [volume, setVolume] = useState(1.0);
  const [isAdjustingBrightness, setIsAdjustingBrightness] = useState(false);
  const [isAdjustingVolume, setIsAdjustingVolume] = useState(false);
  const [dragDeltaY, setDragDeltaY] = useState(0);
  const [isDraggingEpisode, setIsDraggingEpisode] = useState(false);
  const [seekHUD, setSeekHUD] = useState<SeekHUDState | null>(null);

  const touchStartRef = useRef<{
    x: number;
    y: number;
    startLocalX: number;
    time: number;
    stageW: number;
    stageH: number;
    startBrightness: number;
    startVolume: number;
    startSeekTime: number;
  } | null>(null);
  const longPressTimerRef = useRef<number | null>(null);
  const singleTapTimerRef = useRef<number | null>(null);
  const lastTapTimeRef = useRef(0);
  const lastTapPosRef = useRef({ x: 0, y: 0 });
  const lastTouchHandledAtRef = useRef(0);
  const brightnessTimerRef = useRef<number | null>(null);
  const volumeTimerRef = useRef<number | null>(null);
  const gestureTypeRef = useRef<
    'none' | 'long_press' | 'seek' | 'brightness' | 'volume' | 'swipe'
  >('none');

  useEffect(() => {
    return () => {
      if (singleTapTimerRef.current) window.clearTimeout(singleTapTimerRef.current);
      if (longPressTimerRef.current) window.clearTimeout(longPressTimerRef.current);
      if (brightnessTimerRef.current) window.clearTimeout(brightnessTimerRef.current);
      if (volumeTimerRef.current) window.clearTimeout(volumeTimerRef.current);
    };
  }, []);

  // Desktop keyboard shortcuts
  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      const target = event.target as HTMLElement | null;
      if (
        target &&
        (target.tagName === 'INPUT' ||
          target.tagName === 'TEXTAREA' ||
          target.tagName === 'SELECT')
      ) {
        return;
      }

      if (event.code === 'Space') {
        event.preventDefault();
        onTogglePlayPause();
      } else if (event.key === 'f' || event.key === 'F') {
        event.preventDefault();
        onToggleFullscreen();
      } else if (event.key === 'l' || event.key === 'L') {
        event.preventDefault();
        onToggleLandscape();
      } else if (event.key === 'Escape') {
        if (showMoreSheet) {
          onCloseMoreSheet();
        } else if (showEpisodeSheet) {
          onCloseEpisodeSheet();
        } else if (isFullscreen && !document.fullscreenElement) {
          onExitFullscreenState();
          onNotify('已退出全屏');
        } else if (effectiveLandscape) {
          onExitLandscapeState();
          onNotify('已恢复竖屏刷剧');
        }
      } else if (event.code === 'ArrowDown') {
        event.preventDefault();
        onNextEpisodeOrDrama();
      } else if (event.code === 'ArrowUp') {
        event.preventDefault();
        onPrevEpisodeOrDrama();
      } else if (event.code === 'ArrowRight') {
        event.preventDefault();
        onSeek(Math.min(duration, currentTimeRef.current + 5));
      } else if (event.code === 'ArrowLeft') {
        event.preventDefault();
        onSeek(Math.max(0, currentTimeRef.current - 5));
      }
    };

    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [
    currentTimeRef,
    duration,
    effectiveLandscape,
    isFullscreen,
    onCloseEpisodeSheet,
    onCloseMoreSheet,
    onExitFullscreenState,
    onExitLandscapeState,
    onNextEpisodeOrDrama,
    onNotify,
    onPrevEpisodeOrDrama,
    onSeek,
    onToggleFullscreen,
    onToggleLandscape,
    onTogglePlayPause,
    showEpisodeSheet,
    showMoreSheet,
  ]);

  const handleTouchStart = (event: TouchEvent<HTMLDivElement>) => {
    if (event.touches.length !== 1) return;

    const targetEl = event.target as HTMLElement | null;
    if (
      targetEl?.closest('button, input, a, [role="dialog"], [data-no-gesture="true"]')
    ) {
      touchStartRef.current = null;
      return;
    }

    const touch = event.touches[0];
    const stage = stageRef.current;
    const rect = stage?.getBoundingClientRect();
    const stageW = isRotatedMobileLandscape
      ? rect?.height || window.innerHeight
      : rect?.width || window.innerWidth;
    const stageH = isRotatedMobileLandscape
      ? rect?.width || window.innerWidth
      : rect?.height || window.innerHeight;
    const touchX = isRotatedMobileLandscape
      ? touch.clientY - (rect?.top || 0)
      : touch.clientX - (rect?.left || 0);
    const touchY = isRotatedMobileLandscape
      ? (rect?.right || window.innerWidth) - touch.clientX
      : touch.clientY - (rect?.top || 0);

    lastTouchHandledAtRef.current = Date.now();
    onPokeHud();

    const now = Date.now();
    const tapInterval = now - lastTapTimeRef.current;
    const dist = Math.hypot(
      touch.clientX - lastTapPosRef.current.x,
      touch.clientY - lastTapPosRef.current.y
    );

    // Double-tap to Like (cancels pending single-tap play/pause cleanly)
    if (tapInterval < 260 && dist < 38) {
      if (singleTapTimerRef.current) {
        window.clearTimeout(singleTapTimerRef.current);
        singleTapTimerRef.current = null;
      }
      if (longPressTimerRef.current) {
        window.clearTimeout(longPressTimerRef.current);
        longPressTimerRef.current = null;
      }
      gestureTypeRef.current = 'none';
      touchStartRef.current = null;
      lastTapTimeRef.current = 0;

      const newHeart: HeartBubble = {
        id: Date.now() + Math.random(),
        x: touchX,
        y: touchY,
        rotate: (Math.random() - 0.5) * 30,
      };
      setHearts((prev) => [...prev, newHeart]);
      window.setTimeout(() => {
        setHearts((prev) => prev.filter((h) => h.id !== newHeart.id));
      }, 850);

      if (useNativeMedia3) {
        Media3Player.vibrate({ type: 'medium' }).catch(() => null);
      } else if (typeof navigator !== 'undefined' && navigator.vibrate) {
        navigator.vibrate(20);
      }

      if (!isLiked) {
        onToggleLike(dramaId, episodeNumber);
      }
      return;
    }

    lastTapTimeRef.current = now;
    lastTapPosRef.current = { x: touch.clientX, y: touch.clientY };
    gestureTypeRef.current = 'none';

    touchStartRef.current = {
      x: touch.clientX,
      y: touch.clientY,
      startLocalX: touchX,
      time: now,
      stageW,
      stageH,
      startBrightness: brightness,
      startVolume: videoRef.current ? videoRef.current.volume : volume,
      startSeekTime: currentTimeRef.current,
    };

    // Long press > 400ms activates 2.0x speed boost
    if (longPressTimerRef.current) {
      window.clearTimeout(longPressTimerRef.current);
    }
    longPressTimerRef.current = window.setTimeout(() => {
      if (gestureTypeRef.current === 'none' && touchStartRef.current) {
        gestureTypeRef.current = 'long_press';
        setIsSpeedBoosting(true);
        if (useNativeMedia3) {
          Media3Player.setSpeed({ speed: 2.0 }).catch(() => null);
        } else if (videoRef.current) {
          videoRef.current.playbackRate = 2.0;
        }
        if (useNativeMedia3) {
          Media3Player.vibrate({ type: 'selection' }).catch(() => null);
        } else if (typeof navigator !== 'undefined' && navigator.vibrate) {
          navigator.vibrate(18);
        }
      }
    }, 400);
  };

  const handleTouchMove = (event: TouchEvent<HTMLDivElement>) => {
    if (!touchStartRef.current || event.touches.length !== 1) return;
    const touch = event.touches[0];
    const start = touchStartRef.current;
    const dx = isRotatedMobileLandscape
      ? touch.clientY - start.y
      : touch.clientX - start.x;
    const dy = isRotatedMobileLandscape
      ? start.x - touch.clientX
      : touch.clientY - start.y;
    const absDx = Math.abs(dx);
    const absDy = Math.abs(dy);

    if (Math.hypot(dx, dy) > 10 && longPressTimerRef.current) {
      window.clearTimeout(longPressTimerRef.current);
      longPressTimerRef.current = null;
    }

    if (gestureTypeRef.current === 'long_press') {
      return;
    }

    if (gestureTypeRef.current === 'none') {
      if (absDx > 16 && absDx > absDy * 1.25) {
        gestureTypeRef.current = 'seek';
      } else if (absDy > 14 && absDy > absDx * 1.15) {
        if (start.startLocalX < start.stageW * 0.3) {
          gestureTypeRef.current = 'brightness';
        } else if (start.startLocalX > start.stageW * 0.7) {
          gestureTypeRef.current = 'volume';
        } else {
          gestureTypeRef.current = 'swipe';
        }
      }
    }

    if (gestureTypeRef.current === 'seek') {
      const deltaSec =
        (dx / start.stageW) * Math.min(90, Math.max(30, duration * 0.45));
      const targetTime = Math.max(0, Math.min(duration, start.startSeekTime + deltaSec));
      setSeekHUD({
        visible: true,
        targetTime,
        deltaSeconds: deltaSec,
      });
    } else if (gestureTypeRef.current === 'brightness') {
      const nextB = Math.max(
        0.2,
        Math.min(1.0, start.startBrightness - (dy / start.stageH) * 1.2)
      );
      setBrightness(nextB);
      setIsAdjustingBrightness(true);
      if (brightnessTimerRef.current) window.clearTimeout(brightnessTimerRef.current);
    } else if (gestureTypeRef.current === 'volume') {
      const nextV = Math.max(
        0,
        Math.min(1.0, start.startVolume - (dy / start.stageH) * 1.2)
      );
      setVolume(nextV);
      setIsAdjustingVolume(true);
      if (useNativeMedia3) {
        Media3Player.setVolume({ volume: nextV }).catch(() => null);
        if (nextV > 0 && isMuted) onSetMuted(false);
      } else if (videoRef.current) {
        videoRef.current.volume = nextV;
        if (nextV > 0 && isMuted) onSetMuted(false);
      }
      if (volumeTimerRef.current) window.clearTimeout(volumeTimerRef.current);
    } else if (gestureTypeRef.current === 'swipe') {
      setIsDraggingEpisode(true);
      const isTopBoundary = episodeNumber <= 1 && dy > 0;
      const isBottomBoundary =
        episodeNumber >= totalEpisodes && dramasCount <= 1 && dy < 0;
      const effectiveDy = isTopBoundary || isBottomBoundary ? dy * 0.28 : dy * 0.78;
      setDragDeltaY(effectiveDy);
    }
  };

  const handleTouchEnd = () => {
    if (longPressTimerRef.current) {
      window.clearTimeout(longPressTimerRef.current);
      longPressTimerRef.current = null;
    }

    const start = touchStartRef.current;
    const gType = gestureTypeRef.current;

    if (gType === 'long_press') {
      setIsSpeedBoosting(false);
      if (useNativeMedia3) {
        Media3Player.setSpeed({ speed: playbackRate }).catch(() => null);
      } else if (videoRef.current) {
        videoRef.current.playbackRate = playbackRate;
      }
      gestureTypeRef.current = 'none';
      touchStartRef.current = null;
      return;
    }

    if (gType === 'seek') {
      if (seekHUD) {
        onSeek(seekHUD.targetTime);
        setSeekHUD(null);
      }
      gestureTypeRef.current = 'none';
      touchStartRef.current = null;
      return;
    }

    if (gType === 'brightness') {
      brightnessTimerRef.current = window.setTimeout(() => {
        setIsAdjustingBrightness(false);
      }, 700);
      gestureTypeRef.current = 'none';
      touchStartRef.current = null;
      return;
    }

    if (gType === 'volume') {
      volumeTimerRef.current = window.setTimeout(() => {
        setIsAdjustingVolume(false);
      }, 700);
      gestureTypeRef.current = 'none';
      touchStartRef.current = null;
      return;
    }

    if (gType === 'swipe') {
      const currentDy = dragDeltaY;
      setDragDeltaY(0);
      setIsDraggingEpisode(false);

      if (currentDy < -56) {
        if (episodeNumber >= totalEpisodes && dramasCount <= 1) {
          onNotify('已经是最后一集了');
        } else {
          onNextEpisodeOrDrama();
        }
      } else if (currentDy > 56) {
        if (episodeNumber <= 1) {
          onNotify('已经是第一集了');
        } else {
          onPrevEpisodeOrDrama();
        }
      }
      gestureTypeRef.current = 'none';
      touchStartRef.current = null;
      return;
    }

    if (start && Date.now() - start.time < 320) {
      if (singleTapTimerRef.current) {
        window.clearTimeout(singleTapTimerRef.current);
      }
      singleTapTimerRef.current = window.setTimeout(() => {
        singleTapTimerRef.current = null;
        if (isCleanMode) {
          onExitCleanMode();
          onPokeHud();
        } else if ((effectiveLandscape || isFullscreen) && !hudVisible) {
          onPokeHud();
        } else {
          onTogglePlayPause();
        }
      }, 230);
    }

    gestureTypeRef.current = 'none';
    touchStartRef.current = null;
  };

  const handleStageMouseClick = () => {
    if (Date.now() - lastTouchHandledAtRef.current < 500) return;

    if (isCleanMode) {
      onExitCleanMode();
      onPokeHud();
      return;
    }
    if ((effectiveLandscape || isFullscreen) && !hudVisible) {
      onPokeHud();
      return;
    }
    onTogglePlayPause();
  };

  return {
    hearts,
    isSpeedBoosting,
    brightness,
    volume,
    isAdjustingBrightness,
    isAdjustingVolume,
    dragDeltaY,
    isDraggingEpisode,
    seekHUD,
    lastTouchHandledAtRef,
    handleTouchStart,
    handleTouchMove,
    handleTouchEnd,
    handleStageMouseClick,
  };
}
