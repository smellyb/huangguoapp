import { memo } from 'react';
import { Film, RefreshCw, Wifi } from 'lucide-react';

export interface StreamErrorOverlayProps {
  message: string;
  currentLineLabel?: string;
  isRetrying?: boolean;
  onRetry: () => void;
  onSwitchLine: () => void;
  onUseStoryboardFallback: () => void;
}

export const StreamErrorOverlay = memo(function StreamErrorOverlay({
  message,
  currentLineLabel,
  isRetrying = false,
  onRetry,
  onSwitchLine,
  onUseStoryboardFallback,
}: StreamErrorOverlayProps) {
  return (
    <div
      data-no-gesture="true"
      className="absolute inset-0 z-30 flex items-center justify-center bg-black/80 backdrop-blur-md p-6"
    >
      <div className="max-w-xs w-full rounded-2xl bg-[#14161D] border border-white/10 p-5 text-center space-y-4 shadow-2xl">
        <div className="w-11 h-11 rounded-full bg-amber-500/15 text-amber-400 mx-auto flex items-center justify-center">
          <Film className="w-5 h-5" aria-hidden="true" />
        </div>

        <div className="space-y-1.5">
          <h4 className="text-sm font-semibold text-white">视频加载受阻</h4>
          <p className="text-xs text-slate-300 leading-relaxed">{message}</p>
        </div>

        <div className="space-y-2.5">
          <button
            type="button"
            disabled={isRetrying}
            onClick={onRetry}
            className="min-h-[44px] w-full rounded-xl bg-amber-500 hover:bg-amber-400 disabled:opacity-60 text-[#0B0C10] text-xs font-semibold inline-flex items-center justify-center gap-2 transition-colors active:scale-[0.99]"
          >
            <RefreshCw
              className={`w-3.5 h-3.5 ${isRetrying ? 'animate-spin' : ''}`}
              aria-hidden="true"
            />
            <span>{isRetrying ? '正在重新获取播放地址...' : '重试播放'}</span>
          </button>

          <button
            type="button"
            onClick={onSwitchLine}
            className="min-h-[44px] w-full rounded-xl bg-white/[0.1] hover:bg-white/[0.16] border border-amber-400/30 text-amber-300 text-xs font-semibold inline-flex items-center justify-center gap-1.5 transition-colors active:scale-[0.99]"
          >
            <Wifi className="w-3.5 h-3.5" aria-hidden="true" />
            <span>
              {currentLineLabel ? `切换线路（当前：${currentLineLabel}）` : '切换线路'}
            </span>
          </button>

          <button
            type="button"
            onClick={onUseStoryboardFallback}
            className="min-h-[40px] w-full rounded-xl bg-white/[0.05] hover:bg-white/[0.1] text-slate-300 text-xs font-medium inline-flex items-center justify-center transition-colors"
          >
            <span>使用剧照预览播放</span>
          </button>
        </div>
      </div>
    </div>
  );
});
