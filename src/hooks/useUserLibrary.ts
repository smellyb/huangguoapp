import { useCallback, useEffect, useRef, useState } from 'react';
import type {
  ApiConfig,
  Drama,
  DramaCategory,
  DramaSnapshot,
  FavoriteDramaEntry,
  UserLibraryState,
  WatchHistoryEntry,
} from '../types/drama';

const STORAGE_KEY = 'huangguo_drama_user_library_v1';
const MAX_HISTORY_ITEMS = 30;
const MAX_SEARCH_HISTORY = 10;

const envApiBase = (import.meta.env.VITE_DRAMA_API_BASE_URL as string | undefined)?.trim() ?? '';

const DEFAULT_STATE: UserLibraryState = {
  followedIds: [],
  followedItems: {},
  likedEpisodeKeys: [],
  watchHistory: [],
  searchHistory: ['女校唯一男教師', '前期太乖了', '选妃宴上，太子夜夜春', '短剧', '漫剧'],
  apiConfig: {
    mode: 'custom',
    baseUrl: envApiBase || 'https://huangguoai.com',
    preferredQuality: 'auto',
  },
};

function sanitizeCategory(value: unknown): DramaCategory | undefined {
  if (typeof value !== 'string' || !value.trim()) return undefined;
  return value as DramaCategory;
}

function sanitizeHistoryEntry(raw: unknown): WatchHistoryEntry | null {
  if (!raw || typeof raw !== 'object') return null;
  const r = raw as Record<string, unknown>;
  const dramaId = typeof r.dramaId === 'string' ? r.dramaId.trim() : '';
  if (!dramaId) return null;

  const episodeNumber =
    typeof r.episodeNumber === 'number' && Number.isFinite(r.episodeNumber) && r.episodeNumber >= 1
      ? Math.floor(r.episodeNumber)
      : 1;
  const durationSeconds =
    typeof r.durationSeconds === 'number' && Number.isFinite(r.durationSeconds)
      ? Math.max(1, Math.floor(r.durationSeconds))
      : 90;
  const progressSeconds =
    typeof r.progressSeconds === 'number' && Number.isFinite(r.progressSeconds)
      ? Math.min(Math.max(0, Math.floor(r.progressSeconds)), durationSeconds)
      : 0;
  const updatedAt =
    typeof r.updatedAt === 'number' && Number.isFinite(r.updatedAt) ? r.updatedAt : Date.now();

  const entry: WatchHistoryEntry = {
    dramaId,
    episodeNumber,
    progressSeconds,
    durationSeconds,
    updatedAt,
    lastEpisodeNumber:
      typeof r.lastEpisodeNumber === 'number' && r.lastEpisodeNumber >= 1
        ? Math.floor(r.lastEpisodeNumber)
        : episodeNumber,
  };

  if (typeof r.title === 'string' && r.title.trim()) entry.title = r.title.trim();
  if (typeof r.posterUrl === 'string' && r.posterUrl.trim()) entry.posterUrl = r.posterUrl.trim();
  const cat = sanitizeCategory(r.category);
  if (cat) entry.category = cat;
  if (typeof r.totalEpisodes === 'number' && r.totalEpisodes > 0) {
    entry.totalEpisodes = Math.floor(r.totalEpisodes);
  }
  if (Array.isArray(r.genres)) {
    const genres = r.genres.filter((g): g is string => typeof g === 'string' && Boolean(g.trim()));
    if (genres.length > 0) entry.genres = genres;
  }
  if (r.status === '已完结' || r.status === '连载中') {
    entry.status = r.status;
  }

  return entry;
}

function sanitizeFollowedItems(raw: unknown): Record<string, FavoriteDramaEntry> {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return {};
  const result: Record<string, FavoriteDramaEntry> = {};

  for (const [key, val] of Object.entries(raw as Record<string, unknown>)) {
    if (!val || typeof val !== 'object') continue;
    const item = val as Record<string, unknown>;
    const dramaId = typeof item.dramaId === 'string' && item.dramaId.trim() ? item.dramaId.trim() : key;
    const title = typeof item.title === 'string' ? item.title.trim() : '';
    if (!dramaId || !title) continue;

    result[dramaId] = {
      id: typeof item.id === 'string' && item.id.trim() ? item.id.trim() : dramaId,
      dramaId,
      title,
      posterUrl: typeof item.posterUrl === 'string' ? item.posterUrl : '',
      category: sanitizeCategory(item.category),
      genres: Array.isArray(item.genres)
        ? item.genres.filter((g): g is string => typeof g === 'string' && Boolean(g.trim()))
        : undefined,
      totalEpisodes:
        typeof item.totalEpisodes === 'number' && item.totalEpisodes > 0
          ? Math.floor(item.totalEpisodes)
          : undefined,
      updatedEpisodes:
        typeof item.updatedEpisodes === 'number' && item.updatedEpisodes > 0
          ? Math.floor(item.updatedEpisodes)
          : undefined,
      status: item.status === '已完结' || item.status === '连载中' ? item.status : undefined,
      tagline: typeof item.tagline === 'string' ? item.tagline : undefined,
      studio: typeof item.studio === 'string' ? item.studio : undefined,
      synopsis: typeof item.synopsis === 'string' ? item.synopsis : undefined,
      savedAt: typeof item.savedAt === 'number' ? item.savedAt : undefined,
      addedAt: typeof item.addedAt === 'number' ? item.addedAt : Date.now(),
    };
  }

  return result;
}

function readPersistedState(): UserLibraryState {
  try {
    const raw = window.localStorage.getItem(STORAGE_KEY);
    if (!raw) return DEFAULT_STATE;
    const parsed = JSON.parse(raw) as Partial<UserLibraryState>;
    const followedIds = Array.isArray(parsed.followedIds)
      ? Array.from(
          new Set(
            parsed.followedIds.filter((id): id is string => typeof id === 'string' && Boolean(id.trim()))
          )
        )
      : DEFAULT_STATE.followedIds;

    const watchHistory = Array.isArray(parsed.watchHistory)
      ? parsed.watchHistory
          .map(sanitizeHistoryEntry)
          .filter((item): item is WatchHistoryEntry => Boolean(item))
          .slice(0, MAX_HISTORY_ITEMS)
      : DEFAULT_STATE.watchHistory;

    return {
      followedIds,
      followedItems: sanitizeFollowedItems(parsed.followedItems),
      likedEpisodeKeys: Array.isArray(parsed.likedEpisodeKeys)
        ? parsed.likedEpisodeKeys.filter((k): k is string => typeof k === 'string' && Boolean(k.trim()))
        : DEFAULT_STATE.likedEpisodeKeys,
      watchHistory,
      searchHistory: Array.isArray(parsed.searchHistory)
        ? parsed.searchHistory.filter((s): s is string => typeof s === 'string' && Boolean(s.trim()))
        : DEFAULT_STATE.searchHistory,
      apiConfig: {
        mode:
          parsed.apiConfig?.mode === 'demo' && !parsed.apiConfig?.baseUrl
            ? (envApiBase ? 'custom' : 'demo')
            : (parsed.apiConfig?.mode ?? (envApiBase ? 'custom' : 'demo')),
        baseUrl:
          typeof parsed.apiConfig?.baseUrl === 'string' && parsed.apiConfig.baseUrl.trim()
            ? parsed.apiConfig.baseUrl
            : (envApiBase || 'https://huangguoai.com'),
        preferredQuality: parsed.apiConfig?.preferredQuality ?? 'auto',
      },
    };
  } catch {
    return DEFAULT_STATE;
  }
}

export function extractDramaSnapshot(
  source: Partial<Drama> | Partial<DramaSnapshot> | Partial<WatchHistoryEntry>
): Partial<DramaSnapshot> {
  const rec = source as Record<string, unknown>;
  const id =
    typeof rec.id === 'string' && rec.id.trim()
      ? rec.id.trim()
      : typeof rec.dramaId === 'string' && rec.dramaId.trim()
        ? rec.dramaId.trim()
        : undefined;

  return {
    ...(id ? { id } : {}),
    ...(typeof rec.title === 'string' && rec.title.trim() ? { title: rec.title.trim() } : {}),
    ...(typeof rec.posterUrl === 'string' && rec.posterUrl.trim()
      ? { posterUrl: rec.posterUrl.trim() }
      : {}),
    ...(sanitizeCategory(rec.category) ? { category: sanitizeCategory(rec.category) } : {}),
    ...(Array.isArray(rec.genres) && rec.genres.length > 0
      ? { genres: rec.genres.filter((g): g is string => typeof g === 'string' && Boolean(g.trim())) }
      : {}),
    ...(typeof rec.totalEpisodes === 'number' && rec.totalEpisodes > 0
      ? { totalEpisodes: Math.floor(rec.totalEpisodes) }
      : {}),
    ...(typeof rec.updatedEpisodes === 'number' && rec.updatedEpisodes > 0
      ? { updatedEpisodes: Math.floor(rec.updatedEpisodes) }
      : {}),
    ...(rec.status === '已完结' || rec.status === '连载中' ? { status: rec.status } : {}),
    ...(typeof rec.tagline === 'string' && rec.tagline.trim() ? { tagline: rec.tagline.trim() } : {}),
    ...(typeof rec.studio === 'string' && rec.studio.trim() ? { studio: rec.studio.trim() } : {}),
    ...(typeof rec.synopsis === 'string' && rec.synopsis.trim() ? { synopsis: rec.synopsis.trim() } : {}),
  };
}

/**
 * Converts a persisted WatchHistoryEntry or FavoriteDramaEntry snapshot into a valid
 * displayable/playable Drama shell so favorites and watch history work immediately across restarts.
 */
export function snapshotToDrama(
  snapshot: DramaSnapshot | WatchHistoryEntry | FavoriteDramaEntry
): Drama {
  const id = 'dramaId' in snapshot ? snapshot.dramaId : snapshot.id;
  const title = snapshot.title?.trim() || `短剧 ${id}`;
  const posterUrl = snapshot.posterUrl || '';
  const totalEpisodes = Math.max(
    1,
    snapshot.totalEpisodes ?? ('lastEpisodeNumber' in snapshot ? snapshot.lastEpisodeNumber : undefined) ?? 1
  );
  const updatedEpisodes =
    ('updatedEpisodes' in snapshot && snapshot.updatedEpisodes) ? snapshot.updatedEpisodes : totalEpisodes;
  const category: DramaCategory = snapshot.category ?? '短剧';
  const genres = snapshot.genres && snapshot.genres.length > 0 ? snapshot.genres : [category === '漫剧' ? '漫剧' : '都市'];
  const status = snapshot.status ?? '连载中';
  const durationSeconds =
    'durationSeconds' in snapshot && snapshot.durationSeconds > 0 ? snapshot.durationSeconds : 90;

  return {
    id,
    title,
    tagline: ('tagline' in snapshot && snapshot.tagline) || genres.slice(0, 3).join(' · '),
    category,
    genres,
    posterUrl,
    heroUrl: posterUrl,
    status,
    totalEpisodes,
    updatedEpisodes,
    likesBase: 0,
    releaseYear: '2026',
    studio: ('studio' in snapshot && snapshot.studio) || '黄果短剧',
    synopsis: ('synopsis' in snapshot && snapshot.synopsis) || `${title}`,
    topicIds: [],
    detailLoaded: false,
    episodes: Array.from({ length: totalEpisodes }, (_, idx) => ({
      number: idx + 1,
      title: `第 ${idx + 1} 集`,
      hook: '',
      durationSeconds,
      subtitles: [],
      posterUrl: posterUrl || undefined,
    })),
  };
}

export function episodeLikeKey(dramaId: string, episodeNumber: number): string {
  return `${dramaId}::${episodeNumber}`;
}

export function useUserLibrary() {
  const [state, setState] = useState<UserLibraryState>(readPersistedState);
  const lastProgressWriteRef = useRef<number>(0);
  const lastProgressKeyRef = useRef<string>('');

  useEffect(() => {
    try {
      window.localStorage.setItem(STORAGE_KEY, JSON.stringify(state));
    } catch {
      // Ignore storage quota or sandbox restrictions
    }
  }, [state]);

  const toggleFollow = useCallback(
    (
      dramaOrId: string | Drama | DramaSnapshot,
      snapshot?: Partial<DramaSnapshot>
    ): boolean => {
      const dramaId =
        typeof dramaOrId === 'string'
          ? dramaOrId
          : dramaOrId.id;
      const incomingSnap =
        typeof dramaOrId === 'string'
          ? (snapshot ? extractDramaSnapshot(snapshot) : undefined)
          : extractDramaSnapshot(dramaOrId);

      let added = false;
      setState((prev) => {
        const exists = prev.followedIds.includes(dramaId);
        added = !exists;

        if (exists) {
          const nextItems = { ...prev.followedItems };
          delete nextItems[dramaId];
          return {
            ...prev,
            followedIds: prev.followedIds.filter((id) => id !== dramaId),
            followedItems: nextItems,
          };
        }

        const historyMatch = prev.watchHistory.find((item) => item.dramaId === dramaId);
        const historySnap = historyMatch ? extractDramaSnapshot(historyMatch) : undefined;
        const mergedTitle = incomingSnap?.title || historySnap?.title || '';
        const nextItems = { ...prev.followedItems };

        if (mergedTitle || incomingSnap?.posterUrl || historySnap?.posterUrl) {
          const now = Date.now();
          nextItems[dramaId] = {
            id: dramaId,
            dramaId,
            title: mergedTitle || `短剧 ${dramaId}`,
            posterUrl: incomingSnap?.posterUrl || historySnap?.posterUrl || '',
            category: incomingSnap?.category || historySnap?.category,
            genres: incomingSnap?.genres || historySnap?.genres,
            totalEpisodes: incomingSnap?.totalEpisodes || historySnap?.totalEpisodes,
            updatedEpisodes: incomingSnap?.updatedEpisodes,
            status: incomingSnap?.status || historySnap?.status,
            tagline: incomingSnap?.tagline,
            studio: incomingSnap?.studio,
            synopsis: incomingSnap?.synopsis,
            savedAt: now,
            addedAt: prev.followedItems[dramaId]?.addedAt ?? now,
          };
        }

        return {
          ...prev,
          followedIds: [dramaId, ...prev.followedIds],
          followedItems: nextItems,
        };
      });
      return added;
    },
    []
  );

  const toggleLikeEpisode = useCallback((dramaId: string, episodeNumber: number): boolean => {
    const key = episodeLikeKey(dramaId, episodeNumber);
    let liked = false;
    setState((prev) => {
      const exists = prev.likedEpisodeKeys.includes(key);
      liked = !exists;
      return {
        ...prev,
        likedEpisodeKeys: exists
          ? prev.likedEpisodeKeys.filter((item) => item !== key)
          : [key, ...prev.likedEpisodeKeys],
      };
    });
    return liked;
  }, []);

  const recordProgress = useCallback(
    (
      dramaId: string,
      episodeNumber: number,
      progressSeconds: number,
      durationSeconds: number,
      immediate = false,
      snapshot?: Partial<DramaSnapshot>
    ) => {
      const now = Date.now();
      const progressKey = `${dramaId}:${episodeNumber}`;
      if (
        !immediate &&
        lastProgressKeyRef.current === progressKey &&
        now - lastProgressWriteRef.current < 3000
      ) {
        return;
      }
      lastProgressWriteRef.current = now;
      lastProgressKeyRef.current = progressKey;

      const safeDuration = Math.max(durationSeconds, 1);
      const safeProgress = Math.min(Math.max(0, Math.floor(progressSeconds)), safeDuration);
      const cleanSnap = snapshot ? extractDramaSnapshot(snapshot) : undefined;

      setTimeout(() => {
        setState((prev) => {
          const existing = prev.watchHistory.find((item) => item.dramaId === dramaId);
          const followedSnap = prev.followedItems[dramaId];
          const rest = prev.watchHistory.filter((item) => item.dramaId !== dramaId);

          const entry: WatchHistoryEntry = {
            dramaId,
            episodeNumber,
            lastEpisodeNumber: episodeNumber,
            progressSeconds: safeProgress,
            durationSeconds: safeDuration,
            updatedAt: now,
            title: cleanSnap?.title || existing?.title || followedSnap?.title,
            posterUrl: cleanSnap?.posterUrl || existing?.posterUrl || followedSnap?.posterUrl,
            category: cleanSnap?.category || existing?.category || followedSnap?.category,
            totalEpisodes:
              cleanSnap?.totalEpisodes || existing?.totalEpisodes || followedSnap?.totalEpisodes,
            genres: cleanSnap?.genres || existing?.genres || followedSnap?.genres,
            status: cleanSnap?.status || existing?.status || followedSnap?.status,
          };

          return {
            ...prev,
            watchHistory: [entry, ...rest].slice(0, MAX_HISTORY_ITEMS),
          };
        });
      }, 0);
    },
    []
  );

  /**
   * Backfills/refreshes persisted display snapshots for existing favorites and watch history
   * whenever full Drama objects are fetched from catalog or /api/videos/:id.
   */
  const upsertLibrarySnapshots = useCallback((dramas: Drama[]) => {
    if (!Array.isArray(dramas) || dramas.length === 0) return;
    const byId = new Map(dramas.map((d) => [d.id, d]));

    setState((prev) => {
      let changed = false;
      const nextFollowedItems = { ...prev.followedItems };

      for (const id of prev.followedIds) {
        const d = byId.get(id);
        if (!d) continue;
        const cur = nextFollowedItems[id];
        if (
          !cur ||
          cur.title !== d.title ||
          (d.posterUrl && cur.posterUrl !== d.posterUrl) ||
          cur.totalEpisodes !== d.totalEpisodes ||
          cur.category !== d.category
        ) {
          nextFollowedItems[id] = {
            id: d.id,
            dramaId: d.id,
            title: d.title,
            posterUrl: d.posterUrl || cur?.posterUrl || '',
            category: d.category,
            genres: d.genres,
            totalEpisodes: d.totalEpisodes,
            updatedEpisodes: d.updatedEpisodes,
            status: d.status,
            tagline: d.tagline,
            studio: d.studio,
            synopsis: d.synopsis,
            savedAt: Date.now(),
            addedAt: cur?.addedAt ?? Date.now(),
          };
          changed = true;
        }
      }

      const nextHistory = prev.watchHistory.map((entry) => {
        const d = byId.get(entry.dramaId);
        if (!d) return entry;
        if (
          entry.title === d.title &&
          (!d.posterUrl || entry.posterUrl === d.posterUrl) &&
          entry.totalEpisodes === d.totalEpisodes &&
          entry.category === d.category
        ) {
          return entry;
        }
        changed = true;
        return {
          ...entry,
          title: d.title,
          posterUrl: d.posterUrl || entry.posterUrl,
          category: d.category,
          totalEpisodes: d.totalEpisodes,
          genres: d.genres,
          status: d.status,
        };
      });

      if (!changed) return prev;
      return {
        ...prev,
        followedItems: nextFollowedItems,
        watchHistory: nextHistory,
      };
    });
  }, []);

  const removeHistoryItem = useCallback((dramaId: string) => {
    setState((prev) => ({
      ...prev,
      watchHistory: prev.watchHistory.filter((item) => item.dramaId !== dramaId),
    }));
  }, []);

  const clearHistory = useCallback(() => {
    setState((prev) => ({
      ...prev,
      watchHistory: [],
    }));
  }, []);

  const addSearchTerm = useCallback((term: string) => {
    const trimmed = term.trim();
    if (!trimmed) return;
    setState((prev) => ({
      ...prev,
      searchHistory: [
        trimmed,
        ...prev.searchHistory.filter((item) => item !== trimmed),
      ].slice(0, MAX_SEARCH_HISTORY),
    }));
  }, []);

  const removeSearchTerm = useCallback((term: string) => {
    setState((prev) => ({
      ...prev,
      searchHistory: prev.searchHistory.filter((item) => item !== term),
    }));
  }, []);

  const clearSearchHistory = useCallback(() => {
    setState((prev) => ({
      ...prev,
      searchHistory: [],
    }));
  }, []);

  const updateApiConfig = useCallback((patch: Partial<ApiConfig>) => {
    setState((prev) => ({
      ...prev,
      apiConfig: {
        ...prev.apiConfig,
        ...patch,
      },
    }));
  }, []);

  return {
    state,
    toggleFollow,
    toggleLikeEpisode,
    recordProgress,
    upsertLibrarySnapshots,
    removeHistoryItem,
    clearHistory,
    addSearchTerm,
    removeSearchTerm,
    clearSearchHistory,
    updateApiConfig,
  };
}
