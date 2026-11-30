import { useEffect, useMemo, useRef, useState } from 'react';
import {
  Bookmark,
  BookmarkCheck,
  Clock,
  Compass,
  Play,
  Sparkles,
} from 'lucide-react';
import { snapshotToDrama } from '../hooks/useUserLibrary';
import type {
  Drama,
  FavoriteDramaEntry,
  WatchHistoryEntry,
} from '../types/drama';
import { DramaCoverImage } from './DramaPoster';

export interface FollowingViewProps {
  dramas: Drama[];
  followedIds: string[];
  followedItems?: Record<string, FavoriteDramaEntry>;
  watchHistory: WatchHistoryEntry[];
  onPlayDrama: (drama: Drama, episodeNumber?: number, resumeSeconds?: number) => void;
  onToggleFollow: (dramaId: string) => void;
  onEnsureDramaDetail?: (dramaId: string) => void;
  onExploreDiscover?: () => void;
}

type FollowingFilter = 'all' | 'updated' | 'unfinished';

interface ResolvedFollowedItem {
  drama: Drama;
  history?: WatchHistoryEntry;
  needsDetail: boolean;
  progressPercent: number;
  latestEpisode: number;
  hasUpdate: boolean;
  updateBadge: string | null;
  isUnfinished: boolean;
}

function formatRelativeTime(timestamp: number): string {
  const diffMin = Math.max(1, Math.floor((Date.now() - timestamp) / 60000));
  if (diffMin < 60) return `${diffMin} 分钟前`;
  const diffHour = Math.floor(diffMin / 60);
  if (diffHour < 24) return `${diffHour} 小时前`;
  return `${Math.floor(diffHour / 24)} 天前`;
}

export function FollowingView({
  dramas,
  followedIds,
  followedItems,
  watchHistory,
  onPlayDrama,
  onToggleFollow,
  onEnsureDramaDetail,
  onExploreDiscover,
}: FollowingViewProps) {
  const [filter, setFilter] = useState<FollowingFilter>('all');
  const backfilledIdsRef = useRef<Set<string>>(new Set());

  const dramaMap = useMemo(
    () => new Map(dramas.map((d) => [d.id, d])),
    [dramas]
  );

  const historyMap = useMemo(
    () => new Map(watchHistory.map((h) => [h.dramaId, h])),
    [watchHistory]
  );

  const resolvedItems = useMemo<ResolvedFollowedItem[]>(() => {
    return followedIds.map((id) => {
      const existing = dramaMap.get(id);
      const snap = followedItems?.[id];
      const history = historyMap.get(id);

      const drama = existing
        ? existing
        : snap
          ? snapshotToDrama(snap)
          : history
            ? snapshotToDrama(history)
            : snapshotToDrama({ id, title: `短剧 ${id}`, posterUrl: '' });

      const needsDetail = !existing || !existing.detailLoaded;

      const latestEpisode =
        drama.updatedEpisodes > 0
          ? drama.updatedEpisodes
          : Math.max(drama.episodes?.length || 0, drama.totalEpisodes || 0, 1);

      const progressPercent = history
        ? Math.min(
            100,
            Math.round(
              (history.progressSeconds / Math.max(history.durationSeconds, 1)) * 100
            )
          )
        : 0;

      // Real update detection based strictly on server updatedEpisodes vs user's watched episode or saved snapshot
      let hasUpdate = false;
      let updateBadge: string | null = null;

      if (history) {
        if (latestEpisode > history.episodeNumber) {
          hasUpdate = true;
          updateBadge = '有新集';
        }
      } else if (
        existing &&
        typeof snap?.updatedEpisodes === 'number' &&
        snap.updatedEpisodes > 0 &&
        existing.updatedEpisodes > snap.updatedEpisodes
      ) {
        hasUpdate = true;
        updateBadge = '已更新';
      }

      const isUnfinished =
        !history ||
        history.episodeNumber < latestEpisode ||
        progressPercent < 90;

      return {
        drama,
        history,
        needsDetail,
        progressPercent,
        latestEpisode,
        hasUpdate,
        updateBadge,
        isUnfinished,
      };
    });
  }, [dramaMap, followedIds, followedItems, historyMap]);

  // Silently backfill missing details on mount (capped cleanly so it never loops)
  useEffect(() => {
    if (!onEnsureDramaDetail) return;
    const missingIds = new Set<string>();
    for (const item of resolvedItems) {
      if (item.needsDetail && !backfilledIdsRef.current.has(item.drama.id)) {
        missingIds.add(item.drama.id);
      }
    }
    if (missingIds.size === 0) return;

    Array.from(missingIds)
      .slice(0, 10)
      .forEach((id) => {
        backfilledIdsRef.current.add(id);
        onEnsureDramaDetail(id);
      });
  }, [resolvedItems, onEnsureDramaDetail]);

  const counts = useMemo(() => {
    let updated = 0;
    let unfinished = 0;
    for (const item of resolvedItems) {
      if (item.hasUpdate) updated += 1;
      if (item.isUnfinished) unfinished += 1;
    }
    return {
      all: resolvedItems.length,
      updated,
      unfinished,
    };
  }, [resolvedItems]);

  const filteredItems = useMemo(() => {
    if (filter === 'updated') {
      return resolvedItems.filter((item) => item.hasUpdate);
    }
    if (filter === 'unfinished') {
      return resolvedItems.filter((item) => item.isUnfinished);
    }
    return resolvedItems;
  }, [filter, resolvedItems]);

  const filterTabs: { id: FollowingFilter; label: string; count: number }[] = [
    { id: 'all', label: '全部追剧', count: counts.all },
    { id: 'updated', label: '有更新', count: counts.updated },
    { id: 'unfinished', label: '未看完', count: counts.unfinished },
  ];

  return (
    <div className="max-w-6xl mx-auto px-3.5 sm:px-6 lg:px-8 py-4 sm:py-8 space-y-5">
      {/* Header + Filter Tabs */}
      <div className="flex flex-col sm:flex-row sm:items-end justify-between gap-3.5 pb-4 border-b border-white/[0.08]">
        <div className="space-y-1">
          <h1 className="text-xl sm:text-2xl font-bold text-white flex items-center gap-2">
            <Bookmark className="w-5 h-5 text-amber-400" aria-hidden="true" />
            <span>我的追剧</span>
          </h1>
          <p className="text-xs sm:text-sm text-slate-400 tabular-nums">
            {followedIds.length === 0
              ? '收藏喜欢的短剧后，更新与断点会自动同步于此'
              : `共追剧 ${counts.all} 部 · 有更新 ${counts.updated} 部 · 未看完 ${counts.unfinished} 部`}
          </p>
        </div>

        {followedIds.length > 0 && (
          <div
            role="tablist"
            aria-label="追剧筛选"
            className="grid grid-cols-3 sm:inline-flex items-center gap-1 p-1 rounded-xl bg-[#14161D] border border-white/[0.08]"
          >
            {filterTabs.map((tab) => {
              const active = filter === tab.id;
              return (
                <button
                  key={tab.id}
                  type="button"
                  role="tab"
                  aria-selected={active}
                  onClick={() => setFilter(tab.id)}
                  className={`min-h-[38px] px-3 sm:px-3.5 rounded-lg text-xs font-medium transition-colors whitespace-nowrap tabular-nums inline-flex items-center justify-center gap-1 ${
                    active
                      ? 'bg-amber-500 text-[#0B0C10] font-semibold'
                      : 'text-slate-300 hover:text-white'
                  }`}
                >
                  <span>{tab.label}</span>
                  <span
                    className={`text-[11px] ${
                      active ? 'text-[#0B0C10]/80' : 'text-slate-500'
                    }`}
                  >
                    {tab.count}
                  </span>
                </button>
              );
            })}
          </div>
        )}
      </div>

      {/* Empty State */}
      {followedIds.length === 0 ? (
        <div className="rounded-2xl bg-[#14161D] border border-white/[0.08] py-14 px-6 text-center space-y-4">
          <div className="w-12 h-12 rounded-2xl bg-amber-500/15 border border-amber-500/25 text-amber-400 mx-auto flex items-center justify-center">
            <Bookmark className="w-6 h-6" aria-hidden="true" />
          </div>
          <div className="space-y-1.5 max-w-sm mx-auto">
            <p className="text-base font-semibold text-white">还没有追剧收藏</p>
            <p className="text-xs sm:text-sm text-slate-400 leading-relaxed">
              在首页或剧场播放页点一下「追剧」，即可在此集中追踪剧集更新与观看进度
            </p>
          </div>
          {onExploreDiscover && (
            <button
              type="button"
              onClick={onExploreDiscover}
              className="min-h-[44px] px-6 rounded-xl bg-amber-500 hover:bg-amber-400 text-[#0B0C10] text-sm font-semibold inline-flex items-center justify-center gap-2 transition-colors active:scale-95"
            >
              <Compass className="w-4 h-4" aria-hidden="true" />
              <span>去首页逛逛</span>
            </button>
          )}
        </div>
      ) : filteredItems.length === 0 ? (
        <div className="rounded-2xl bg-[#14161D] border border-white/[0.08] py-12 px-6 text-center space-y-3">
          <p className="text-sm font-medium text-slate-200">
            {filter === 'updated'
              ? '当前追剧暂时没有新更新'
              : '已追剧集都已经看完啦'}
          </p>
          <button
            type="button"
            onClick={() => setFilter('all')}
            className="min-h-[40px] px-4 rounded-xl bg-white/[0.06] hover:bg-white/[0.12] text-xs font-medium text-amber-400 transition-colors"
          >
            查看全部追剧 ({counts.all})
          </button>
        </div>
      ) : (
        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-3.5">
          {filteredItems.map((item) => {
            const {
              drama,
              history,
              progressPercent,
              latestEpisode,
              hasUpdate,
              updateBadge,
            } = item;
            const targetEp = history ? history.episodeNumber : 1;
            const targetSec = history ? history.progressSeconds : 0;

            const episodeMeta =
              drama.status === '已完结'
                ? `全 ${drama.totalEpisodes || latestEpisode} 集`
                : `更新至第 ${latestEpisode} 集`;

            return (
              <div
                key={drama.id}
                className={`rounded-2xl bg-[#14161D] border p-3.5 flex gap-3.5 transition-colors ${
                  hasUpdate
                    ? 'border-amber-500/40 hover:border-amber-400/60'
                    : 'border-white/[0.08] hover:border-white/[0.16]'
                }`}
              >
                {/* Poster Thumbnail */}
                <button
                  type="button"
                  onClick={() => onPlayDrama(drama, targetEp, targetSec)}
                  aria-label={`播放 ${drama.title}`}
                  className="group relative w-[84px] sm:w-[92px] aspect-[3/4] rounded-xl overflow-hidden bg-[#1D202A] shrink-0 active:scale-[0.98] transition-transform"
                >
                  <DramaCoverImage
                    src={drama.posterUrl}
                    alt={drama.title}
                    fallbackId={drama.id}
                    title={drama.title}
                    category={drama.category}
                    genres={drama.genres}
                    compact
                    className="h-full w-full object-cover"
                  />
                  <span className="absolute inset-0 bg-black/25 group-hover:bg-black/40 flex items-center justify-center transition-colors pointer-events-none">
                    <span className="w-8 h-8 rounded-full bg-amber-500/90 text-[#0B0C10] flex items-center justify-center shadow">
                      <Play className="w-3.5 h-3.5 fill-current ml-0.5" aria-hidden="true" />
                    </span>
                  </span>
                  {hasUpdate && updateBadge && (
                    <span className="absolute top-1.5 left-1.5 px-1.5 py-0.5 rounded bg-amber-500 text-[#0B0C10] text-[10px] font-bold leading-tight shadow">
                      {updateBadge}
                    </span>
                  )}
                </button>

                {/* Info & Actions */}
                <div className="min-w-0 flex-1 flex flex-col justify-between gap-2.5">
                  <button
                    type="button"
                    onClick={() => onPlayDrama(drama, targetEp, targetSec)}
                    className="min-w-0 text-left space-y-1.5 focus-visible:outline-none"
                  >
                    <div className="flex items-start justify-between gap-2">
                      <h2 className="text-sm sm:text-[15px] font-semibold text-white line-clamp-1">
                        {drama.title}
                      </h2>
                      {hasUpdate && updateBadge && (
                        <span className="inline-flex items-center gap-0.5 px-1.5 py-0.5 rounded-md bg-amber-500/15 border border-amber-500/35 text-amber-300 text-[10px] font-semibold shrink-0">
                          <Sparkles className="w-2.5 h-2.5" aria-hidden="true" />
                          <span>{updateBadge}</span>
                        </span>
                      )}
                    </div>

                    <div className="flex flex-wrap items-center gap-x-2 gap-y-0.5 text-[11px] text-slate-400">
                      <span className={hasUpdate ? 'text-amber-300 font-medium' : ''}>
                        {episodeMeta}
                      </span>
                      {drama.category && (
                        <>
                          <span aria-hidden="true">·</span>
                          <span>{drama.category}</span>
                        </>
                      )}
                      {history && (
                        <>
                          <span aria-hidden="true">·</span>
                          <span>{formatRelativeTime(history.updatedAt)}</span>
                        </>
                      )}
                    </div>

                    <div className="space-y-1.5 pt-0.5">
                      {history ? (
                        <p className="text-xs text-amber-300/95 font-mono tabular-nums truncate flex items-center gap-1">
                          <Clock className="w-3 h-3 shrink-0 text-amber-400" aria-hidden="true" />
                          <span>
                            看到第 {history.episodeNumber} 集 · {progressPercent}%
                          </span>
                        </p>
                      ) : (
                        <p className="text-xs text-slate-400 truncate">
                          尚未观看 · 从第 1 集开始
                        </p>
                      )}

                      <div className="h-1.5 rounded-full bg-white/[0.08] overflow-hidden">
                        <div
                          className={`h-full rounded-full transition-all ${
                            history ? 'bg-amber-400' : 'bg-transparent'
                          }`}
                          style={{ width: `${progressPercent}%` }}
                        />
                      </div>
                    </div>
                  </button>

                  <div className="flex items-center justify-between gap-2">
                    <button
                      type="button"
                      onClick={() => onPlayDrama(drama, targetEp, targetSec)}
                      className="min-h-[36px] px-3 rounded-xl bg-amber-500/15 hover:bg-amber-500/25 border border-amber-500/30 text-amber-300 text-xs font-semibold inline-flex items-center gap-1.5 transition-colors active:scale-95"
                    >
                      <Play className="w-3.5 h-3.5 fill-current" aria-hidden="true" />
                      <span>{history ? '继续观看' : '开始观看'}</span>
                    </button>

                    <button
                      type="button"
                      onClick={() => onToggleFollow(drama.id)}
                      aria-label={`取消追剧 ${drama.title}`}
                      className="min-h-[36px] px-2.5 rounded-xl bg-white/[0.05] hover:bg-red-500/15 text-slate-400 hover:text-red-300 text-xs inline-flex items-center gap-1 transition-colors active:scale-95 shrink-0"
                    >
                      <BookmarkCheck className="w-3.5 h-3.5" aria-hidden="true" />
                      <span>取消追剧</span>
                    </button>
                  </div>
                </div>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}
