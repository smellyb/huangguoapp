import { memo, useEffect, useMemo, useRef, useState } from 'react';
import { X } from 'lucide-react';
import type { Drama } from '../../types/drama';
import { EqualizerBars } from './EqualizerBars';

export interface EpisodeSelectorGridProps {
  drama: Drama;
  currentEpisodeNumber: number;
  watchedMaxEpisode: number;
  onSelectEpisode: (epNum: number) => void;
  onClose?: () => void;
}

export const EpisodeSelectorGrid = memo(function EpisodeSelectorGrid({
  drama,
  currentEpisodeNumber,
  watchedMaxEpisode,
  onSelectEpisode,
  onClose,
}: EpisodeSelectorGridProps) {
  const chunkSize = 30;
  const totalChunks = Math.ceil(drama.episodes.length / chunkSize);
  const initialChunk = Math.floor((currentEpisodeNumber - 1) / chunkSize);
  const [chunkIndex, setChunkIndex] = useState(initialChunk);
  const activeItemRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    setChunkIndex(Math.floor((currentEpisodeNumber - 1) / chunkSize));
  }, [drama.id, currentEpisodeNumber]);

  useEffect(() => {
    const timer = window.setTimeout(() => {
      activeItemRef.current?.scrollIntoView({
        behavior: 'smooth',
        block: 'nearest',
        inline: 'center',
      });
    }, 150);
    return () => window.clearTimeout(timer);
  }, [currentEpisodeNumber, chunkIndex]);

  const visibleEpisodes = useMemo(() => {
    const start = chunkIndex * chunkSize;
    return drama.episodes.slice(start, start + chunkSize);
  }, [drama.episodes, chunkIndex]);

  return (
    <div className="flex flex-col h-full">
      <div className="flex items-center justify-between gap-3 pb-3.5 border-b border-white/[0.08]">
        <div className="min-w-0">
          <h3 className="text-base font-bold text-white truncate">
            {drama.title}
          </h3>
          <p className="text-xs text-slate-400 mt-0.5 tabular-nums">
            {drama.status === '已完结'
              ? `全 ${drama.totalEpisodes} 集`
              : `更至 ${drama.updatedEpisodes} / ${drama.totalEpisodes} 集`}{' '}
            <span aria-hidden="true">·</span> {drama.category}
          </p>
        </div>
        {onClose && (
          <button
            type="button"
            onClick={onClose}
            aria-label="关闭选集"
            className="min-h-[44px] min-w-[44px] -mr-2 flex items-center justify-center rounded-xl text-slate-400 hover:text-white hover:bg-white/10 transition-colors"
          >
            <X className="w-5 h-5" aria-hidden="true" />
          </button>
        )}
      </div>

      {totalChunks > 1 && (
        <div className="flex items-center gap-2 py-3 overflow-x-auto no-scrollbar">
          {Array.from({ length: totalChunks }).map((_, idx) => {
            const start = idx * chunkSize + 1;
            const end = Math.min((idx + 1) * chunkSize, drama.episodes.length);
            const active = chunkIndex === idx;
            return (
              <button
                key={idx}
                type="button"
                onClick={() => setChunkIndex(idx)}
                className={`min-h-[36px] px-3.5 rounded-xl text-xs font-mono tabular-nums transition-colors whitespace-nowrap shrink-0 border ${
                  active
                    ? 'bg-amber-500 text-[#0B0C10] border-amber-400 font-bold'
                    : 'bg-white/[0.06] text-slate-300 border-transparent hover:text-white hover:bg-white/10'
                }`}
              >
                {start}-{end}
              </button>
            );
          })}
        </div>
      )}

      <div className="grid grid-cols-5 gap-2.5 py-3 overflow-y-auto no-scrollbar">
        {visibleEpisodes.map((ep) => {
          const isCurrent = ep.number === currentEpisodeNumber;
          const isWatched = ep.number < watchedMaxEpisode && !isCurrent;
          return (
            <button
              key={ep.number}
              ref={isCurrent ? activeItemRef : undefined}
              type="button"
              onClick={() => {
                onSelectEpisode(ep.number);
                onClose?.();
              }}
              className={`min-h-[48px] rounded-xl font-mono text-sm tabular-nums transition-all flex flex-col items-center justify-center relative border active:scale-95 ${
                isCurrent
                  ? 'bg-amber-500 text-[#0B0C10] border-amber-300 font-bold'
                  : isWatched
                    ? 'bg-white/[0.04] text-slate-400 border-white/[0.06] hover:border-amber-500/40 hover:text-white'
                    : 'bg-[#1D202A] text-slate-100 border-white/[0.08] hover:border-amber-500/50 hover:text-amber-300'
              }`}
            >
              <span>{ep.number}</span>
              {isCurrent && (
                <EqualizerBars
                  active={true}
                  colorClass="bg-[#0B0C10]"
                  className="mt-0.5 scale-90"
                />
              )}
            </button>
          );
        })}
      </div>
    </div>
  );
});
