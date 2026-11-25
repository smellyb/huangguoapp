import { memo } from 'react';
import {
  Captions,
  Gauge,
  Layers,
  Play,
  Ratio,
  RotateCw,
  Volume2,
  VolumeX,
  Wifi,
  X,
} from 'lucide-react';
import type { PlaybackRate, QualityPreference } from '../../types/drama';
import { PLAYBACK_RATES, QUALITY_OPTIONS, type FitMode } from './playerTypes';

export interface PlayerMoreSheetProps {
  visible: boolean;
  isRotatedMobileLandscape: boolean;
  playbackRate: PlaybackRate;
  preferredQuality: QualityPreference;
  autoAdvance: boolean;
  subtitlesEnabled: boolean;
  isMuted: boolean;
  effectiveLandscape: boolean;
  fitMode: FitMode;
  currentLineLabel?: string;
  onClose: () => void;
  onSelectRate: (rate: PlaybackRate) => void;
  onChangeQuality: (quality: QualityPreference) => void;
  onToggleAutoAdvance: () => void;
  onToggleSubtitles: () => void;
  onToggleMute: () => void;
  onToggleLandscape: () => void;
  onCycleFitMode: () => void;
  onOpenLineSelector?: () => void;
}

export const PlayerMoreSheet = memo(function PlayerMoreSheet({
  visible,
  isRotatedMobileLandscape,
  playbackRate,
  preferredQuality,
  autoAdvance,
  subtitlesEnabled,
  isMuted,
  effectiveLandscape,
  fitMode,
  currentLineLabel,
  onClose,
  onSelectRate,
  onChangeQuality,
  onToggleAutoAdvance,
  onToggleSubtitles,
  onToggleMute,
  onToggleLandscape,
  onCycleFitMode,
  onOpenLineSelector,
}: PlayerMoreSheetProps) {
  if (!visible) return null;

  return (
    <div
      data-no-gesture="true"
      className="absolute inset-0 z-40 flex items-end justify-center bg-black/65 backdrop-blur-sm"
      onClick={onClose}
    >
      <div
        role="dialog"
        aria-modal="true"
        aria-label="更多播放设置"
        onClick={(e) => e.stopPropagation()}
        className={`animate-sheet-up w-full max-w-xl rounded-t-3xl bg-[#14161D] border-t border-white/15 px-5 pt-2.5 space-y-5 shadow-2xl max-h-[88%] overflow-y-auto no-scrollbar ${
          isRotatedMobileLandscape
            ? 'pb-5'
            : 'pb-[calc(env(safe-area-inset-bottom,0px)+20px)]'
        }`}
      >
        <div className="w-10 h-1 rounded-full bg-white/20 mx-auto" />

        <div className="flex items-center justify-between">
          <h3 className="text-base font-bold text-white">播放设置</h3>
          <button
            type="button"
            onClick={onClose}
            aria-label="关闭设置"
            className="min-h-[44px] min-w-[44px] -mr-2 flex items-center justify-center rounded-xl text-slate-400 hover:text-white"
          >
            <X className="w-5 h-5" aria-hidden="true" />
          </button>
        </div>

        {/* Playback Speed */}
        <div className="space-y-2">
          <div className="flex items-center gap-1.5 text-xs text-slate-400">
            <Gauge className="w-3.5 h-3.5 text-amber-400" aria-hidden="true" />
            <span>播放倍速</span>
          </div>
          <div className="grid grid-cols-5 gap-2">
            {PLAYBACK_RATES.map((rate) => (
              <button
                key={rate}
                type="button"
                onClick={() => onSelectRate(rate)}
                className={`min-h-[42px] rounded-xl text-xs font-mono tabular-nums font-semibold transition-colors ${
                  playbackRate === rate
                    ? 'bg-amber-500 text-[#0B0C10]'
                    : 'bg-[#1D202A] text-slate-200 hover:bg-white/10'
                }`}
              >
                {rate}x
              </button>
            ))}
          </div>
        </div>

        {/* Video Quality */}
        <div className="space-y-2">
          <div className="flex items-center gap-1.5 text-xs text-slate-400">
            <Layers className="w-3.5 h-3.5 text-amber-400" aria-hidden="true" />
            <span>画质清晰度</span>
          </div>
          <div className="grid grid-cols-4 gap-2">
            {QUALITY_OPTIONS.map((opt) => (
              <button
                key={opt.value}
                type="button"
                onClick={() => onChangeQuality(opt.value)}
                className={`min-h-[42px] rounded-xl text-xs font-medium transition-colors ${
                  preferredQuality === opt.value
                    ? 'bg-amber-500 text-[#0B0C10] font-bold'
                    : 'bg-[#1D202A] text-slate-200 hover:bg-white/10'
                }`}
              >
                {opt.label}
              </button>
            ))}
          </div>
        </div>

        {/* Quick Toggles Grid */}
        <div className="grid grid-cols-3 gap-2.5 pt-1">
          <button
            type="button"
            onClick={onToggleAutoAdvance}
            className={`min-h-[58px] px-2 rounded-2xl flex flex-col items-center justify-center gap-1 text-xs transition-colors border ${
              autoAdvance
                ? 'bg-amber-500/15 border-amber-500/40 text-amber-300 font-semibold'
                : 'bg-[#1D202A] border-transparent text-slate-300'
            }`}
          >
            <Play className="w-4 h-4" aria-hidden="true" />
            <span>{autoAdvance ? '连播：开' : '连播：关'}</span>
          </button>

          <button
            type="button"
            onClick={onToggleSubtitles}
            className={`min-h-[58px] px-2 rounded-2xl flex flex-col items-center justify-center gap-1 text-xs transition-colors border ${
              subtitlesEnabled
                ? 'bg-amber-500/15 border-amber-500/40 text-amber-300 font-semibold'
                : 'bg-[#1D202A] border-transparent text-slate-300'
            }`}
          >
            <Captions className="w-4 h-4" aria-hidden="true" />
            <span>{subtitlesEnabled ? '字幕：开' : '字幕：关'}</span>
          </button>

          <button
            type="button"
            onClick={onToggleMute}
            className={`min-h-[58px] px-2 rounded-2xl flex flex-col items-center justify-center gap-1 text-xs transition-colors border ${
              isMuted
                ? 'bg-amber-500/15 border-amber-500/40 text-amber-300 font-semibold'
                : 'bg-[#1D202A] border-transparent text-slate-300'
            }`}
          >
            {isMuted ? (
              <VolumeX className="w-4 h-4" aria-hidden="true" />
            ) : (
              <Volume2 className="w-4 h-4" aria-hidden="true" />
            )}
            <span>{isMuted ? '已静音' : '声音开启'}</span>
          </button>

          <button
            type="button"
            onClick={onToggleLandscape}
            className={`min-h-[58px] px-2 rounded-2xl flex flex-col items-center justify-center gap-1 text-xs transition-colors border ${
              effectiveLandscape
                ? 'bg-amber-500/15 border-amber-500/40 text-amber-300 font-semibold'
                : 'bg-[#1D202A] border-transparent text-slate-300'
            }`}
          >
            <RotateCw className="w-4 h-4" aria-hidden="true" />
            <span>{effectiveLandscape ? '恢复竖屏' : '横屏影院'}</span>
          </button>

          <button
            type="button"
            onClick={onCycleFitMode}
            className={`min-h-[58px] px-2 rounded-2xl flex flex-col items-center justify-center gap-1 text-xs transition-colors border ${
              fitMode !== 'auto'
                ? 'bg-amber-500/15 border-amber-500/40 text-amber-300 font-semibold'
                : 'bg-[#1D202A] border-transparent text-slate-200 hover:bg-white/10'
            }`}
          >
            <Ratio className="w-4 h-4 text-amber-400" aria-hidden="true" />
            <span>
              {fitMode === 'auto'
                ? '画面：智能'
                : fitMode === 'contain'
                  ? '画面：完整'
                  : '画面：铺满'}
            </span>
          </button>

          {onOpenLineSelector && (
            <button
              type="button"
              onClick={() => {
                onClose();
                onOpenLineSelector();
              }}
              className="min-h-[58px] px-2 rounded-2xl bg-[#1D202A] text-slate-200 flex flex-col items-center justify-center gap-1 text-xs transition-colors hover:bg-white/10"
            >
              <Wifi className="w-4 h-4 text-amber-400" aria-hidden="true" />
              <span className="truncate max-w-full">
                {currentLineLabel ? `换线(${currentLineLabel})` : '切换线路'}
              </span>
            </button>
          )}
        </div>

        <p className="text-[11px] text-slate-500 text-center">
          手势提示：全屏上下滑切集 · 单击暂停 · 双击点赞 · 长按 2x 倍速
        </p>
      </div>
    </div>
  );
});
