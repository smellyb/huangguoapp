import {
  memo,
  useCallback,
  useMemo,
  useRef,
  useState,
  type KeyboardEvent as ReactKeyboardEvent,
  type PointerEvent as ReactPointerEvent,
} from 'react';
import type { SubtitleCue } from '../../types/drama';
import { formatTime } from './playerTypes';

export interface PlayerProgressOverlayProps {
  currentTime: number;
  duration: number;
  bufferedRatio: number;
  subtitlesEnabled: boolean;
  subtitles: SubtitleCue[];
  isPlaying: boolean;
  onSeek: (seconds: number) => void;
  showControls: boolean;
  compactPortrait?: boolean;
  isRotated90?: boolean;
}

export const PlayerProgressOverlay = memo(function PlayerProgressOverlay({
  currentTime,
  duration,
  bufferedRatio,
  subtitlesEnabled,
  subtitles,
  isPlaying,
  onSeek,
  showControls,
  compactPortrait = false,
  isRotated90 = false,
}: PlayerProgressOverlayProps) {
  const [scrubbingTime, setScrubbingTime] = useState<number | null>(null);
  const trackRef = useRef<HTMLDivElement>(null);
  const isDraggingRef = useRef(false);
  const activePointerIdRef = useRef<number | null>(null);
  const latestScrubTimeRef = useRef<number | null>(null);

  const activeSubtitle = useMemo(() => {
    if (!subtitlesEnabled || subtitles.length === 0) return '';
    const cue = subtitles.find(
      (item) => currentTime >= item.start && currentTime <= item.end
    );
    return cue?.text ?? '';
  }, [subtitlesEnabled, subtitles, currentTime]);

  const resolveTimeFromPoint = useCallback(
    (clientX: number, clientY: number) => {
      const track = trackRef.current;
      if (!track || duration <= 0) return currentTime;
      const rect = track.getBoundingClientRect();
      // When inside a clockwise 90deg CSS-rotated stage, visual left->right maps to physical top->bottom
      const ratio = isRotated90
        ? rect.height > 0
          ? (clientY - rect.top) / rect.height
          : 0
        : rect.width > 0
          ? (clientX - rect.left) / rect.width
          : 0;
      const clamped = Math.max(0, Math.min(1, ratio));
      return clamped * duration;
    },
    [currentTime, duration, isRotated90]
  );

  const handleTrackPointerDown = useCallback(
    (e: ReactPointerEvent<HTMLDivElement>) => {
      e.stopPropagation();
      e.currentTarget.setPointerCapture?.(e.pointerId);
      isDraggingRef.current = true;
      activePointerIdRef.current = e.pointerId;
      const next = resolveTimeFromPoint(e.clientX, e.clientY);
      latestScrubTimeRef.current = next;
      setScrubbingTime(next);
    },
    [resolveTimeFromPoint]
  );

  const handleTrackPointerMove = useCallback(
    (e: ReactPointerEvent<HTMLDivElement>) => {
      if (!isDraggingRef.current || activePointerIdRef.current !== e.pointerId) return;
      e.stopPropagation();
      const next = resolveTimeFromPoint(e.clientX, e.clientY);
      latestScrubTimeRef.current = next;
      setScrubbingTime(next);
    },
    [resolveTimeFromPoint]
  );

  const handleTrackPointerEnd = useCallback(
    (e: ReactPointerEvent<HTMLDivElement>) => {
      if (!isDraggingRef.current || activePointerIdRef.current !== e.pointerId) return;
      e.stopPropagation();
      isDraggingRef.current = false;
      activePointerIdRef.current = null;
      if (e.currentTarget.hasPointerCapture?.(e.pointerId)) {
        e.currentTarget.releasePointerCapture(e.pointerId);
      }
      const finalTime =
        latestScrubTimeRef.current ?? resolveTimeFromPoint(e.clientX, e.clientY);
      latestScrubTimeRef.current = null;
      setScrubbingTime(null);
      onSeek(finalTime);
    },
    [onSeek, resolveTimeFromPoint]
  );

  const handleTrackKeyDown = useCallback(
    (e: ReactKeyboardEvent<HTMLDivElement>) => {
      if (duration <= 0) return;
      if (e.key === 'ArrowRight' || e.key === 'ArrowUp') {
        e.preventDefault();
        onSeek(Math.min(duration, currentTime + 5));
      } else if (e.key === 'ArrowLeft' || e.key === 'ArrowDown') {
        e.preventDefault();
        onSeek(Math.max(0, currentTime - 5));
      } else if (e.key === 'Home') {
        e.preventDefault();
        onSeek(0);
      } else if (e.key === 'End') {
        e.preventDefault();
        onSeek(duration);
      }
    },
    [currentTime, duration, onSeek]
  );

  const displayTime = scrubbingTime ?? currentTime;
  const progressPercent =
    duration > 0 ? Math.min(100, (displayTime / duration) * 100) : 0;
  const bufferedPercent = Math.min(
    100,
    Math.max(progressPercent, bufferedRatio * 100)
  );
  const isExpanded = scrubbingTime !== null || !isPlaying || !compactPortrait;

  return (
    <div className="space-y-2" data-no-gesture="true">
      {activeSubtitle && (
        <div className="px-2 text-center pointer-events-none">
          <p className="inline-block max-w-[92%] px-3 py-1 rounded-xl bg-black/70 backdrop-blur-sm text-sm font-medium text-white leading-snug">
            {activeSubtitle}
          </p>
        </div>
      )}

      {scrubbingTime !== null && (
        <div className="flex justify-center pointer-events-none">
          <div className="px-3 py-1 rounded-full bg-black/80 border border-white/15 text-xs font-mono tabular-nums text-white">
            <span className="text-amber-400 font-semibold">
              {formatTime(scrubbingTime)}
            </span>
            <span className="text-slate-500 mx-1">/</span>
            <span className="text-slate-300">{formatTime(duration)}</span>
          </div>
        </div>
      )}

      <div
        className={`transition-opacity duration-200 ${
          showControls ? 'opacity-100' : 'opacity-0 pointer-events-none'
        }`}
      >
        {/* 40px expanded touch hitbox with rotated-axis coordinate awareness */}
        <div
          ref={trackRef}
          role="slider"
          tabIndex={0}
          aria-label="播放进度"
          aria-valuemin={0}
          aria-valuemax={Math.round(Math.max(duration, 1))}
          aria-valuenow={Math.round(displayTime)}
          aria-valuetext={`${formatTime(displayTime)} / ${formatTime(duration)}`}
          onPointerDown={handleTrackPointerDown}
          onPointerMove={handleTrackPointerMove}
          onPointerUp={handleTrackPointerEnd}
          onPointerCancel={handleTrackPointerEnd}
          onTouchStart={(e) => e.stopPropagation()}
          onTouchMove={(e) => e.stopPropagation()}
          onTouchEnd={(e) => e.stopPropagation()}
          onKeyDown={handleTrackKeyDown}
          className="relative h-10 flex items-center cursor-pointer touch-none select-none focus:outline-none focus-visible:ring-2 focus-visible:ring-amber-400/70 rounded-lg"
        >
          <div
            className={`w-full rounded-full bg-white/25 overflow-hidden transition-all duration-150 pointer-events-none ${
              isExpanded ? 'h-1.5' : 'h-[3px]'
            }`}
          >
            <div
              className="h-full bg-white/35 transition-[width] duration-200"
              style={{ width: `${bufferedPercent}%` }}
            />
          </div>
          <div
            className={`absolute left-0 rounded-full bg-amber-400 pointer-events-none transition-all duration-75 ${
              isExpanded ? 'h-1.5' : 'h-[3px]'
            }`}
            style={{ width: `${progressPercent}%` }}
          />
          {isExpanded && (
            <div
              className="absolute w-3.5 h-3.5 rounded-full bg-white shadow-md border-2 border-amber-400 pointer-events-none -translate-x-1/2"
              style={{ left: `${progressPercent}%` }}
            />
          )}
        </div>

        {isExpanded && (
          <div className="flex items-center justify-between text-[11px] font-mono tabular-nums text-slate-300/90 -mt-1.5">
            <span>{formatTime(displayTime)}</span>
            <span>{formatTime(duration)}</span>
          </div>
        )}
      </div>
    </div>
  );
});
