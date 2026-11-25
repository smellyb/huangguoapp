import type {
  ApiConfig,
  CdnAuthConfig,
  Drama,
  DramaCategory,
  DramaGenre,
  Episode,
  OfficialTagCategory,
  RankingType,
  TagCatalogResult,
  Topic,
} from '../types/drama';
import { POPULAR_TAGS } from '../types/drama';
import { DEMO_DRAMAS, DEMO_TOPICS } from '../data/demoCatalog';
import OFFICIAL_TAGS_FALLBACK from '../data/officialTags.json';
import {
  ApiAdapterError,
  getCachedValue,
  invalidateCache,
  requestJson,
  requestText,
  setCachedValue,
  unwrapArray,
} from './apiAdapter';
import { resolveEncryptedPlayback } from './edgeApiCrypto';

export const DEFAULT_IMAGE_CDN = 'https://pic.qnlycc.cn';

const CATALOG_TTL_MS = 2 * 60 * 1000;
const DETAIL_TTL_MS = 60 * 1000;
const TAGS_TTL_MS = 10 * 60 * 1000;
const PLAYBACK_TTL_MS = 90 * 1000;
const VERSION_TTL_MS = 10 * 60 * 1000;
const DEFAULT_GITHUB_REPO = 'smellyb/huangguoapp';

const topicIdToSlugCache = new Map<string, string>();

function getWindowOrigin(): string {
  return typeof window !== 'undefined' && window.location?.origin
    ? window.location.origin
    : 'https://huangguoai.com';
}

export function isValidHttpUrl(rawUrl: string): boolean {
  try {
    const parsed = new URL(rawUrl.trim(), getWindowOrigin());
    return parsed.protocol === 'http:' || parsed.protocol === 'https:' || rawUrl.startsWith('/');
  } catch {
    return false;
  }
}

export function normalizeBaseUrl(rawUrl: string): string {
  if (!rawUrl || typeof rawUrl !== 'string') return '';
  const trimmed = rawUrl.trim().replace(/\/+$/, '');

  const isNative =
    typeof window !== 'undefined' &&
    Boolean(
      (window as unknown as { Capacitor?: { isNativePlatform?: () => boolean } }).Capacitor?.isNativePlatform?.()
    );

  if (!isNative && trimmed.includes('huangguoai.com') && typeof window !== 'undefined') {
    return `${window.location.origin}/api-hg`;
  }

  return trimmed;
}

export function normalizeImageUrl(rawUrl?: string): string {
  if (!rawUrl || typeof rawUrl !== 'string') return '';
  const trimmed = rawUrl.trim().replace(/\\/g, '/');
  if (!trimmed) return '';
  if (trimmed.startsWith('data:') || trimmed.startsWith('blob:')) {
    return trimmed;
  }
  if (trimmed.startsWith('//')) {
    return `https:${trimmed}`;
  }
  if (trimmed.startsWith('http://')) {
    if (trimmed.includes('pic.qnlycc.cn')) {
      return trimmed.replace(/^http:\/\//, 'https://');
    }
    return trimmed;
  }
  if (trimmed.startsWith('https://')) {
    return trimmed;
  }
  if (trimmed.startsWith('/')) {
    return `${DEFAULT_IMAGE_CDN}${trimmed}`;
  }
  return `${DEFAULT_IMAGE_CDN}/${trimmed}`;
}

/**
 * Strips auth signatures (auth_key, sign, token, etc.) from CDN image URLs.
 * If a signature expires, stripping the expired signature allows recovering the asset.
 */
export function cleanCoverUrl(rawUrl?: string): string {
  if (!rawUrl || typeof rawUrl !== 'string') return '';
  const normalized = normalizeImageUrl(rawUrl);
  if (!normalized) return '';
  try {
    const url = new URL(normalized);
    const signatureParams = ['auth_key', 'sign', 'token', 'wsSecret', 'wsTime', 't', '_t'];
    let changed = false;
    for (const p of signatureParams) {
      if (url.searchParams.has(p)) {
        url.searchParams.delete(p);
        changed = true;
      }
    }
    if (!changed) return normalized;
    const result = url.toString();
    return result.endsWith('?') ? result.slice(0, -1) : result;
  } catch {
    return normalized
      .replace(/[?&](auth_key|sign|token|wsSecret|wsTime|t|_t)=[^&]+/g, '')
      .replace(/\?$/, '');
  }
}

export function getFallbackPoster(_indexOrId?: number | string): string {
  return COVER_PLACEHOLDER_DATA_URL;
}

export const COVER_PLACEHOLDER_DATA_URL =
  'data:image/svg+xml;charset=utf-8,' +
  encodeURIComponent(
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 400" width="300" height="400">
      <defs>
        <linearGradient id="bg" x1="0%" y1="0%" x2="100%" y2="100%">
          <stop offset="0%" stop-color="#1D202A"/>
          <stop offset="50%" stop-color="#14161D"/>
          <stop offset="100%" stop-color="#0B0C10"/>
        </linearGradient>
      </defs>
      <rect width="100%" height="100%" fill="url(#bg)"/>
      <g transform="translate(110, 150)" stroke="#F59E0B" stroke-width="2" fill="none" stroke-linecap="round" stroke-linejoin="round" opacity="0.8">
        <rect x="2" y="2" width="76" height="60" rx="6"/>
        <line x1="2" y1="20" x2="78" y2="20"/>
        <line x1="22" y1="2" x2="14" y2="20"/>
        <line x1="42" y1="2" x2="34" y2="20"/>
        <line x1="62" y1="2" x2="54" y2="20"/>
        <polygon points="34,32 50,42 34,52" fill="#F59E0B" opacity="0.9"/>
      </g>
      <text x="150" y="245" fill="#94A3B8" font-size="14" font-family="sans-serif" text-anchor="middle" font-weight="500">短剧封面</text>
    </svg>`
  );

export interface HuangguoVideoItem {
  id?: number | string;
  video_id?: number | string;
  title: string;
  desc?: string;
  description?: string;
  cover?: string;
  hot?: number;
  duration?: string | number;
  cate_id?: string | number;
  cate_name?: string;
  score?: number;
  tags?: string[];
  badge?: string;
  is_hot?: number;
  is_original?: number;
  new_at?: number;
  episode_count?: number;
  total_episodes?: number;
  is_finished?: boolean;
  episodes?: Array<{
    ep_num: number;
    title: string;
    duration: number;
    status?: number;
  }>;
  author?: {
    name?: string;
    avatar?: string;
  };
  play_at?: string;
  created_at?: string;
  metrics?: {
    play?: number;
    like?: number;
    collect?: number;
    comment?: number;
  };
  counts?: {
    hot?: number;
    like?: number;
    collect?: number;
    comment?: number;
  };
  rank?: number;
  metric_label?: string;
  metric_value?: number;
  like_count?: number;
  collect_count?: number;
  comment_count?: number;
}

export interface HuangguoTopicItem {
  id: number | string;
  title: string;
  slug?: string;
  cover?: string;
  intro?: string;
  video_count?: number;
}

function formatHeatLabel(heat?: number): string | undefined {
  if (typeof heat !== 'number' || !Number.isFinite(heat) || heat <= 0) {
    return undefined;
  }
  if (heat >= 10000000) {
    return `${(heat / 10000000).toFixed(1)}千万热度`;
  }
  if (heat >= 10000) {
    return `${(heat / 10000).toFixed(1)}万热度`;
  }
  return `${Math.round(heat)}热度`;
}

function deriveCategory(item: HuangguoVideoItem): DramaCategory {
  const tagsStr = (item.tags || []).join(' ');
  const title = item.title || '';
  if (
    tagsStr.includes('魔改') ||
    item.cate_id === 27 ||
    item.cate_id === '27' ||
    item.cate_name === 'AI魔改' ||
    title.includes('魔改')
  ) {
    return 'AI魔改';
  }
  if (
    tagsStr.includes('换脸') ||
    item.cate_id === 26 ||
    item.cate_id === '26' ||
    item.cate_name === 'AI换脸' ||
    title.includes('换脸')
  ) {
    return 'AI换脸';
  }
  if (
    tagsStr.includes('漫剧') ||
    item.cate_id === 25 ||
    item.cate_id === '25' ||
    item.cate_name === '漫剧' ||
    title.includes('漫剧')
  ) {
    return '漫剧';
  }
  if (item.is_original === 1 || item.badge === '黄果原创') {
    return '黄果原创';
  }
  return '短剧';
}

function deriveGenres(item: HuangguoVideoItem): DramaGenre[] {
  if (Array.isArray(item.tags) && item.tags.length > 0) {
    const raw = item.tags.map((t) => String(t).trim()).filter(Boolean);
    if (raw.length > 0) return raw;
  }

  const combined = `${item.title || ''} ${item.desc || ''} ${item.description || ''}`;
  const detected: DramaGenre[] = [];
  for (const t of POPULAR_TAGS) {
    if (t !== '全部' && combined.includes(t)) {
      detected.push(t);
    }
  }
  if (detected.length > 0) return detected;

  if (combined.includes('古') || combined.includes('仙侠') || combined.includes('武侠')) return ['古风'];
  if (combined.includes('悬疑') || combined.includes('灵异') || combined.includes('恐怖')) return ['悬疑'];
  if (combined.includes('科幻') || combined.includes('机甲')) return ['科幻'];
  if (combined.includes('系统') || combined.includes('脑洞') || combined.includes('游戏')) return ['系统'];
  if (combined.includes('逆袭') || combined.includes('打脸') || combined.includes('战神')) return ['逆袭'];
  if (combined.includes('职场') || combined.includes('商战')) return ['职场'];
  return ['都市'];
}

function transformTopicItem(t: HuangguoTopicItem, index: number): Topic {
  const numericId = t.id !== undefined && t.id !== null ? String(t.id) : '';
  const slug = typeof t.slug === 'string' && t.slug.trim() ? t.slug.trim() : undefined;
  const stableId = slug || numericId || `topic-${index + 1}`;
  if (numericId && slug) {
    topicIdToSlugCache.set(numericId, slug);
  }
  const intro = (t.intro || '').trim();
  const subtitle = intro.length > 60 ? `${intro.slice(0, 60)}...` : intro;
  const videoCount = typeof t.video_count === 'number' && t.video_count >= 0 ? t.video_count : undefined;

  return {
    id: stableId,
    slug,
    title: t.title,
    subtitle,
    coverUrl: normalizeImageUrl(t.cover),
    dramaIds: [],
    videoCount,
    accentNote: videoCount !== undefined ? `共 ${videoCount} 部短剧` : '精选专题',
  };
}

/**
 * 动态拉取 huangguoai.com 官方全维度 9 大类标签
 */
const TAG_NAME_TO_SLUG: Record<string, string> = {};
const TAG_SLUG_TO_NAME: Record<string, string> = {};

for (const cat of OFFICIAL_TAGS_FALLBACK as OfficialTagCategory[]) {
  if (Array.isArray(cat.tags)) {
    for (const t of cat.tags) {
      if (t.name && t.slug) {
        TAG_NAME_TO_SLUG[t.name] = t.slug;
        TAG_SLUG_TO_NAME[t.slug] = t.name;
      }
    }
  }
}

export function getTagSlug(tag: string): string {
  const trimmed = tag.trim();
  return TAG_NAME_TO_SLUG[trimmed] || trimmed.toLowerCase();
}

export function getTagNameBySlug(slug: string): string {
  const trimmed = slug.trim().toLowerCase();
  return TAG_SLUG_TO_NAME[trimmed] || slug;
}

export async function fetchDramasByTag(
  baseUrl: string,
  tag: string,
  page = 1,
  size = 36
): Promise<TagCatalogResult | null> {
  const activeBase = normalizeBaseUrl(baseUrl || 'https://huangguoai.com');
  if (!activeBase) return null;

  const slug = getTagSlug(tag);
  const tagName = TAG_SLUG_TO_NAME[tag.trim().toLowerCase()] || tag.trim();

  // 1. Prefer structured JSON endpoint: GET /api/videos/tag/:tagName
  try {
    const jsonUrl = `${activeBase}/api/videos/tag/${encodeURIComponent(tagName)}?page=${page}&size=${size}`;
    const res = await requestJson<{
      data?: {
        items?: HuangguoVideoItem[];
        pagination?: { total?: number; page?: number; pages?: number };
      };
    }>(jsonUrl, { ttlMs: CATALOG_TTL_MS, validateEnvelope: true });

    const items = res?.data?.items || [];
    if (items.length > 0) {
      const dramas = items.map((item, idx) => transformHuangguoItemToDrama(item, (page - 1) * size + idx));
      return {
        tagName,
        tagSlug: slug,
        totalCount: res?.data?.pagination?.total ?? dramas.length,
        dramas,
      };
    }
  } catch (err) {
    console.warn(`[dramaApi] JSON tag query failed for "${tagName}", trying HTML fallback:`, err);
  }

  // 2. Isolated HTML fallback: GET /tag/:slug/
  return fetchDramasByTagHtmlFallback(activeBase, tagName, slug);
}

async function fetchDramasByTagHtmlFallback(
  activeBase: string,
  tagName: string,
  slug: string
): Promise<TagCatalogResult | null> {
  const targetUrl = `${activeBase}/tag/${encodeURIComponent(slug)}/`;
  try {
    const html = await requestText(targetUrl, { ttlMs: CATALOG_TTL_MS });

    const countMatch = html.match(/全部[^·]+·\s*共\s*(\d+)\s*部/);
    const totalCount = countMatch ? parseInt(countMatch[1], 10) : undefined;

    const introMatch = html.match(/class="hg-channel-page__intro">([^<]+)<\/p>/);
    const intro = introMatch ? introMatch[1].trim() : undefined;

    const cardRegex =
      /<div class="hg-drama-card"[^>]*data-track-item-id="([^"]+)"[^>]*data-track-item-name="([^"]+)"[\s\S]*?<\/div>\s*<\/div>\s*<\/div>/g;
    let match: RegExpExecArray | null;
    const dramas: Drama[] = [];
    let idx = 0;

    while ((match = cardRegex.exec(html)) !== null) {
      const cardHtml = match[0];
      const id = match[1];
      const title = match[2];

      const coverMatch = cardHtml.match(/data-src="([^"]+)"/) || cardHtml.match(/src="([^"]+)"/);
      const posterUrl = normalizeImageUrl(coverMatch ? coverMatch[1] : '');

      const scoreMatch = cardHtml.match(/class="hg-drama-card__score">([^<]+)<\/span>/);
      const parsedScore = scoreMatch ? parseFloat(scoreMatch[1].replace('分', '')) : NaN;
      const rating = Number.isFinite(parsedScore) && parsedScore > 0 ? parsedScore : undefined;

      const epMatch = cardHtml.match(/class="hg-drama-card__episode">([^<]+)<\/span>/);
      const epText = epMatch ? epMatch[1] : '';
      const epNumMatch = epText.match(/\d+/);
      const totalEpisodes = epNumMatch ? parseInt(epNumMatch[0], 10) : 1;

      const tags: string[] = [];
      const tagRegex = /<a class="hg-tag"[^>]*>([^<]+)<\/a>/g;
      let tMatch: RegExpExecArray | null;
      while ((tMatch = tagRegex.exec(cardHtml)) !== null) {
        tags.push(tMatch[1].trim());
      }
      if (tags.length === 0) {
        tags.push(tagName);
      }

      const isOriginal = cardHtml.includes('原创');
      const isNew = cardHtml.includes('新片');

      dramas.push({
        id,
        title,
        tagline: tags.slice(0, 3).join(' · '),
        category: tags.includes('漫剧') ? '漫剧' : isOriginal ? '黄果原创' : '短剧',
        genres: tags,
        posterUrl,
        heroUrl: posterUrl,
        status: epText.includes('全') || epText.includes('完结') ? '已完结' : '连载中',
        totalEpisodes,
        updatedEpisodes: totalEpisodes,
        likesBase: 0,
        rating,
        releaseYear: '2026',
        studio: isOriginal ? '黄果原创' : '黄果短剧',
        synopsis: intro || `精选${tagName}题材短剧。`,
        topicIds: [],
        isFeatured: isOriginal,
        isNew,
        episodes: Array.from({ length: totalEpisodes }, (_, i) => ({
          number: i + 1,
          title: `第 ${i + 1} 集`,
          hook: '',
          durationSeconds: 90,
          subtitles: [],
          posterUrl: posterUrl || undefined,
        })),
      });

      idx++;
    }

    if (dramas.length > 0) {
      return {
        tagName,
        tagSlug: slug,
        totalCount: totalCount || dramas.length,
        intro,
        dramas,
      };
    }
  } catch (err) {
    console.warn(`[dramaApi] fetchDramasByTag HTML fallback failed for "${tagName}":`, err);
  }

  return null;
}

export async function fetchOfficialTags(baseUrl?: string): Promise<OfficialTagCategory[]> {
  const activeBase = normalizeBaseUrl(baseUrl || '');
  if (!activeBase) {
    return OFFICIAL_TAGS_FALLBACK as OfficialTagCategory[];
  }
  try {
    const res = await requestJson<{
      data?: {
        categories?: Array<{
          id: number;
          name: string;
          code: string;
          tags: Array<{
            id: number;
            name: string;
            slug: string;
            is_hot?: boolean;
            hot_score?: number;
          }>;
        }>;
      };
    }>(`${activeBase}/api/tags/`, { ttlMs: TAGS_TTL_MS });

    const categories = res?.data?.categories;
    if (Array.isArray(categories) && categories.length > 0) {
      return categories
        .filter((c) => Array.isArray(c.tags) && c.tags.length > 0)
        .map((c) => ({
          id: c.id,
          name: c.name,
          code: c.code,
          tags: c.tags.map((t) => ({
            id: t.id,
            name: t.name,
            slug: t.slug,
            isHot: Boolean(t.is_hot),
            hotScore: t.hot_score || 0,
          })),
        }));
    }
  } catch (err) {
    console.warn('[dramaApi] fetchOfficialTags failed, falling back to bundled catalog:', err);
  }
  return OFFICIAL_TAGS_FALLBACK as OfficialTagCategory[];
}

export function transformHuangguoItemToDrama(item: HuangguoVideoItem, _index = 0): Drama {
  const rawId = item.id ?? item.video_id ?? '';
  const id = String(rawId);
  const posterUrl = normalizeImageUrl(item.cover) || '';
  const totalEpisodes =
    (typeof item.total_episodes === 'number' && item.total_episodes > 0 ? item.total_episodes : 0) ||
    (typeof item.episode_count === 'number' && item.episode_count > 0 ? item.episode_count : 0) ||
    (Array.isArray(item.episodes) && item.episodes.length > 0 ? item.episodes.length : 1);

  const durationSec = Math.floor(Number(item.duration) || 90);

  const episodes: Episode[] =
    Array.isArray(item.episodes) && item.episodes.length > 0
      ? item.episodes.map((ep) => ({
          number: ep.ep_num,
          title: ep.title || `第 ${ep.ep_num} 集`,
          hook: '',
          durationSeconds: Number(ep.duration) || durationSec,
          subtitles: [],
          posterUrl: posterUrl || undefined,
        }))
      : Array.from({ length: totalEpisodes }, (_, idx) => ({
          number: idx + 1,
          title: `第 ${idx + 1} 集`,
          hook: '',
          durationSeconds: durationSec,
          subtitles: [],
          posterUrl: posterUrl || undefined,
        }));

  const rawHeat =
    typeof item.hot === 'number'
      ? item.hot
      : typeof item.metrics?.play === 'number'
        ? item.metrics.play
        : typeof item.counts?.hot === 'number'
          ? item.counts.hot
          : typeof item.metric_value === 'number'
            ? item.metric_value
            : undefined;
  const heatScore = typeof rawHeat === 'number' && Number.isFinite(rawHeat) && rawHeat >= 0 ? rawHeat : undefined;
  const playCountLabel = formatHeatLabel(heatScore);

  const rating =
    typeof item.score === 'number' && Number.isFinite(item.score) && item.score > 0
      ? item.score
      : undefined;

  const likesBase =
    typeof item.like_count === 'number'
      ? item.like_count
      : typeof item.metrics?.like === 'number'
        ? item.metrics.like
        : typeof item.counts?.like === 'number'
          ? item.counts.like
          : 0;

  const synopsis = item.desc || item.description || '';
  const genres = deriveGenres(item);
  const tagline =
    Array.isArray(item.tags) && item.tags.length > 0
      ? item.tags.slice(0, 3).join(' · ')
      : genres.slice(0, 3).join(' · ');

  return {
    id,
    title: item.title || `短剧 ${id}`,
    tagline,
    category: deriveCategory(item),
    genres,
    posterUrl,
    heroUrl: posterUrl,
    status: item.is_finished ? '已完结' : '连载中',
    totalEpisodes,
    updatedEpisodes:
      typeof item.episode_count === 'number' && item.episode_count > 0
        ? item.episode_count
        : totalEpisodes,
    heatScore,
    playCountLabel,
    likesBase,
    rating,
    metricLabel: item.metric_label,
    metricValue: typeof item.metric_value === 'number' ? item.metric_value : undefined,
    rank: typeof item.rank === 'number' ? item.rank : undefined,
    releaseYear: item.play_at?.slice(0, 4) || item.created_at?.slice(0, 4) || '2026',
    studio: item.author?.name || (item.is_original ? '黄果原创' : '黄果短剧'),
    synopsis,
    topicIds: [],
    isFeatured: Boolean(item.is_hot === 1),
    isNew: Boolean(item.new_at && item.new_at > 0),
    detailLoaded: Array.isArray(item.episodes) && item.episodes.length > 0,
    episodes,
  };
}

export interface EpisodePlaybackInfo {
  streamUrl: string;
  hevcUrl?: string;
  previewUrl?: string;
  cdn?: CdnAuthConfig;
  timestamp?: number;
}

export interface FetchEpisodePlaybackOptions {
  forceRefresh?: boolean;
}

export async function fetchEpisodePlayback(
  baseUrl: string,
  dramaId: string,
  episodeNumber: number,
  options?: FetchEpisodePlaybackOptions
): Promise<EpisodePlaybackInfo | undefined> {
  const base = normalizeBaseUrl(baseUrl);
  const cacheKey = `playback::${base}::${dramaId}::${episodeNumber}`;

  if (options?.forceRefresh) {
    invalidateCache(cacheKey);
  } else {
    const cached = getCachedValue<EpisodePlaybackInfo>(cacheKey);
    if (cached?.streamUrl) {
      return cached;
    }
  }

  // 1. 优先尝试官方边缘加密通信协议 (dx150-edge-v1 ECDH P-256 + HKDF + AES-GCM)
  try {
    const encryptedResult = await resolveEncryptedPlayback(base, dramaId, episodeNumber);
    if (encryptedResult?.streamUrl && encryptedResult.streamUrl.trim().length > 0) {
      const info: EpisodePlaybackInfo = {
        streamUrl: encryptedResult.streamUrl.trim(),
        hevcUrl: encryptedResult.hevcUrl?.trim() || undefined,
        previewUrl: encryptedResult.previewUrl?.trim() || undefined,
        cdn: encryptedResult.cdn,
        timestamp: encryptedResult.timestamp,
      };
      setCachedValue(cacheKey, info, PLAYBACK_TTL_MS);
      return info;
    }
  } catch (err) {
    console.warn(
      `[dramaApi] Encrypted edge playback resolution failed for drama ${dramaId} ep ${episodeNumber}:`,
      err
    );
  }

  // 2. 备用平坦/直接线路尝试 (针对未启用边缘加密的镜像或反向代理)
  const endpoint = `${base}/api/videos/${encodeURIComponent(dramaId)}/episodes/${episodeNumber}/playback`;
  const fallbackEndpoint = `${base}/api/videos/${encodeURIComponent(dramaId)}/playback`;
  const playGetEndpoint = `${base}/api/videos/${encodeURIComponent(dramaId)}/play?ep=${episodeNumber}`;

  type DirectPlaybackPayload = {
    data?: {
      streams?: {
        main?: string;
        hevc?: string;
        preview?: string;
      };
      cdn?: CdnAuthConfig;
      timestamp?: number;
    };
  };

  for (const postUrl of [endpoint, fallbackEndpoint]) {
    try {
      const payload = await requestJson<DirectPlaybackPayload>(postUrl, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        timeoutMs: 10000,
        forceRefresh: true,
      });
      const stream =
        payload?.data?.streams?.main ||
        payload?.data?.streams?.preview ||
        payload?.data?.streams?.hevc;
      if (stream && typeof stream === 'string' && stream.trim().length > 0) {
        const info: EpisodePlaybackInfo = {
          streamUrl: stream.trim(),
          hevcUrl: payload.data?.streams?.hevc?.trim() || undefined,
          previewUrl: payload.data?.streams?.preview?.trim() || undefined,
          cdn: payload.data?.cdn,
          timestamp: payload.data?.timestamp,
        };
        setCachedValue(cacheKey, info, PLAYBACK_TTL_MS);
        return info;
      }
    } catch {
      // try next fallback endpoint
    }
  }

  // 3. 尝试公开 GET /api/videos/:id/play?ep=:ep
  try {
    const playPayload = await requestJson<{
      status?: number;
      data?: {
        video_url?: string;
        video_url_hevc?: string;
      };
    }>(playGetEndpoint, { timeoutMs: 10000, forceRefresh: true });

    const rawUrl = playPayload?.data?.video_url;
    if (
      playPayload?.status === 1 &&
      typeof rawUrl === 'string' &&
      rawUrl.trim().length > 0 &&
      (rawUrl.startsWith('http://') || rawUrl.startsWith('https://'))
    ) {
      const info: EpisodePlaybackInfo = {
        streamUrl: rawUrl.trim(),
        hevcUrl: playPayload.data?.video_url_hevc?.trim() || undefined,
      };
      setCachedValue(cacheKey, info, PLAYBACK_TTL_MS);
      return info;
    }
  } catch (err) {
    console.warn(
      `[dramaApi] Failed direct playback resolution for drama ${dramaId} ep ${episodeNumber}:`,
      err
    );
  }

  return undefined;
}

export async function fetchEpisodeStreamUrl(
  baseUrl: string,
  dramaId: string,
  episodeNumber: number,
  options?: FetchEpisodePlaybackOptions
): Promise<string | undefined> {
  const info = await fetchEpisodePlayback(baseUrl, dramaId, episodeNumber, options);
  return info?.streamUrl;
}

export interface DramaDetailResult {
  episodes: Episode[];
  synopsis?: string;
  totalEpisodes?: number;
  posterUrl?: string;
  title?: string;
  category?: DramaCategory;
  genres?: DramaGenre[];
  status?: '连载中' | '已完结';
  rating?: number;
  heatScore?: number;
  playCountLabel?: string;
  drama?: Drama;
}

export async function fetchDramaDetail(
  baseUrl: string,
  dramaId: string
): Promise<DramaDetailResult | undefined> {
  const base = normalizeBaseUrl(baseUrl || 'https://huangguoai.com');
  const url = `${base}/api/videos/${encodeURIComponent(dramaId)}`;
  try {
    const res = await requestJson<{
      data?: HuangguoVideoItem & {
        counts?: {
          collect?: number;
          comment?: number;
          hot?: number;
          like?: number;
        };
      };
    }>(url, { ttlMs: DETAIL_TTL_MS, validateEnvelope: true });

    const raw = res?.data;
    if (!raw) return undefined;

    const drama = transformHuangguoItemToDrama({ ...raw, id: raw.id ?? dramaId }, 0);
    drama.detailLoaded = true;

    if (drama.episodes.length > 0) {
      return {
        episodes: drama.episodes,
        synopsis: drama.synopsis || undefined,
        totalEpisodes: drama.totalEpisodes,
        posterUrl: drama.posterUrl || undefined,
        title: drama.title,
        category: drama.category,
        genres: drama.genres,
        status: drama.status,
        rating: drama.rating,
        heatScore: drama.heatScore,
        playCountLabel: drama.playCountLabel,
        drama,
      };
    }
  } catch (err) {
    console.warn(`[dramaApi] Failed to fetch drama detail for ${dramaId}:`, err);
  }
  return undefined;
}

export async function fetchDramaById(
  baseUrl: string,
  dramaId: string
): Promise<Drama | null> {
  const activeBase = normalizeBaseUrl(baseUrl || '');
  if (!activeBase) {
    return DEMO_DRAMAS.find((d) => d.id === dramaId) ?? null;
  }
  const detail = await fetchDramaDetail(activeBase, dramaId);
  return detail?.drama ?? null;
}

export async function searchRemoteDramas(baseUrl: string, query: string): Promise<Drama[]> {
  const q = query.trim();
  if (!q) return [];
  const base = normalizeBaseUrl(baseUrl);
  const url = `${base}/api/search?q=${encodeURIComponent(q)}`;
  try {
    const res = await requestJson<{
      data?: {
        items?: HuangguoVideoItem[];
      };
    }>(url, { ttlMs: 30 * 1000, validateEnvelope: true });
    const items = res?.data?.items || [];
    return items.map((item, idx) => transformHuangguoItemToDrama(item, idx));
  } catch (err) {
    console.warn(`[dramaApi] Remote search failed:`, err);
    return [];
  }
}

export async function fetchHotSearchKeywords(baseUrl: string): Promise<string[]> {
  const base = normalizeBaseUrl(baseUrl);
  const url = `${base}/api/search/hot`;
  try {
    const res = await requestJson<{
      data?: {
        items?: Array<{ word: string }>;
      };
    }>(url, { ttlMs: 5 * 60 * 1000 });
    const items = res?.data?.items;
    if (Array.isArray(items) && items.length > 0) {
      return items.map((i) => i.word).filter(Boolean);
    }
  } catch {
    // fallback
  }
  return ['高三爱情故事', '神瞳觉醒', '少妇白洁', '时停手表', '锁情咒', 'AI漫剧', '琼明神女录'];
}

export interface CatalogResponse {
  dramas: Drama[];
  topics: Topic[];
  source: 'demo' | 'custom';
  warning?: string;
}

export async function fetchTopics(baseUrl: string): Promise<Topic[]> {
  const activeBase = normalizeBaseUrl(baseUrl || '');
  if (!activeBase) {
    return DEMO_TOPICS;
  }

  try {
    const topicsRes = await requestJson<{
      data?: {
        items?: HuangguoTopicItem[];
      };
    }>(`${activeBase}/api/topics`, { ttlMs: CATALOG_TTL_MS, validateEnvelope: true });
    const topicItems = topicsRes?.data?.items || [];
    return topicItems.map((t, idx) => transformTopicItem(t, idx));
  } catch (err) {
    console.warn('[dramaApi] fetchTopics failed:', err);
    return [];
  }
}

export interface TopicDetailResult {
  topic: Topic;
  dramas: Drama[];
  total: number;
  page: number;
  hasMore: boolean;
  relatedTopics: Topic[];
}

export async function fetchTopicDetail(
  baseUrl: string,
  slugOrId: string,
  page = 1,
  size = 24
): Promise<TopicDetailResult | null> {
  const activeBase = normalizeBaseUrl(baseUrl || '');
  if (!activeBase) {
    const matched = DEMO_TOPICS.find((t) => t.id === slugOrId || t.slug === slugOrId);
    if (!matched) return null;
    const idSet = new Set(matched.dramaIds);
    const dramas = DEMO_DRAMAS.filter((d) => idSet.has(d.id));
    return {
      topic: matched,
      dramas,
      total: dramas.length,
      page: 1,
      hasMore: false,
      relatedTopics: DEMO_TOPICS.filter((t) => t.id !== matched.id),
    };
  }

  // Live huangguoai /api/topics/:slug requires the slug (numeric IDs return status=0)
  let resolvedSlug = topicIdToSlugCache.get(slugOrId) || slugOrId;
  if (/^\d+$/.test(resolvedSlug) && !topicIdToSlugCache.has(resolvedSlug)) {
    const allTopics = await fetchTopics(activeBase);
    const found = allTopics.find(
      (t) => t.id === slugOrId || t.slug === slugOrId
    );
    if (found?.slug) {
      resolvedSlug = found.slug;
    }
  }

  try {
    const url = `${activeBase}/api/topics/${encodeURIComponent(resolvedSlug)}?page=${page}&size=${size}`;
    const res = await requestJson<{
      data?: {
        topic?: HuangguoTopicItem;
        videos?: {
          items?: HuangguoVideoItem[];
          pagination?: { page?: number; pages?: number; size?: number; total?: number };
        };
        related?: HuangguoTopicItem[];
      };
    }>(url, { ttlMs: CATALOG_TTL_MS, validateEnvelope: true });

    const data = res?.data;
    if (!data?.topic) return null;

    const rawItems = data.videos?.items || [];
    const dramas = rawItems.map((item, idx) =>
      transformHuangguoItemToDrama(item, (page - 1) * size + idx)
    );
    const topic = transformTopicItem(data.topic, 0);
    topic.dramaIds = dramas.map((d) => d.id);

    const pagination = data.videos?.pagination;
    const total = pagination?.total ?? topic.videoCount ?? dramas.length;
    const currentPage = pagination?.page ?? page;
    const totalPages = pagination?.pages ?? Math.ceil(total / size);

    const relatedTopics = Array.isArray(data.related)
      ? data.related.map((rt, idx) => transformTopicItem(rt, idx))
      : [];

    return {
      topic,
      dramas,
      total,
      page: currentPage,
      hasMore: currentPage < totalPages,
      relatedTopics,
    };
  } catch (err) {
    console.warn(`[dramaApi] fetchTopicDetail failed for "${slugOrId}":`, err);
    return null;
  }
}

export async function loadDramaCatalog(config: ApiConfig): Promise<CatalogResponse> {
  const envBase = (import.meta.env.VITE_DRAMA_API_BASE_URL as string | undefined)?.trim() ?? '';
  const activeBase =
    config.mode === 'custom' && config.baseUrl.trim()
      ? normalizeBaseUrl(config.baseUrl)
      : config.mode === 'custom' && envBase
        ? normalizeBaseUrl(envBase)
        : envBase
          ? normalizeBaseUrl(envBase)
          : normalizeBaseUrl('https://huangguoai.com');

  if (!activeBase) {
    return {
      dramas: DEMO_DRAMAS,
      topics: DEMO_TOPICS,
      source: 'demo',
    };
  }

  // 1. Try huangguoai JSON APIs in parallel (/api/videos + /api/topics)
  try {
    const huangguoUrl = `${activeBase}/api/videos?page=1&size=30&sort=new`;
    const [videosRes, topicsList] = await Promise.all([
      requestJson<{
        data?: {
          items?: HuangguoVideoItem[];
          pagination?: { total: number };
        };
      }>(huangguoUrl, { ttlMs: CATALOG_TTL_MS, validateEnvelope: true }),
      fetchTopics(activeBase),
    ]);

    const items = videosRes?.data?.items;
    if (Array.isArray(items) && items.length > 0) {
      const dramas = items.map((item, idx) => transformHuangguoItemToDrama(item, idx));
      return {
        dramas,
        topics: topicsList,
        source: 'custom',
      };
    }
  } catch {
    // If /api/videos failed, try generic /dramas endpoint next
  }

  // 2. Try generic standard /dramas endpoint
  try {
    const dramasPayload = await requestJson<unknown>(`${activeBase}/dramas`, {
      ttlMs: CATALOG_TTL_MS,
    });
    const rawDramas = unwrapArray<Partial<Drama>>(dramasPayload);

    if (rawDramas.length > 0) {
      const dramas = rawDramas.map((item, idx) => {
        const posterUrl = item.posterUrl ? normalizeImageUrl(item.posterUrl) : COVER_PLACEHOLDER_DATA_URL;
        const heatScore = typeof item.heatScore === 'number' ? item.heatScore : undefined;
        return {
          id: typeof item.id === 'string' && item.id.trim() ? item.id.trim() : `custom-drama-${idx + 1}`,
          title: typeof item.title === 'string' && item.title.trim() ? item.title.trim() : `未命名短剧 ${idx + 1}`,
          tagline: typeof item.tagline === 'string' ? item.tagline : '精选短剧内容',
          category: (item.category as DramaCategory) || '短剧',
          genres: Array.isArray(item.genres) && item.genres.length > 0 ? item.genres : ['都市'],
          posterUrl,
          heroUrl: item.heroUrl ? normalizeImageUrl(item.heroUrl) : posterUrl,
          status: item.status === '已完结' ? '已完结' : '连载中',
          totalEpisodes: typeof item.totalEpisodes === 'number' && item.totalEpisodes > 0 ? item.totalEpisodes : 1,
          updatedEpisodes: typeof item.updatedEpisodes === 'number' && item.updatedEpisodes > 0 ? item.updatedEpisodes : 1,
          heatScore,
          playCountLabel: typeof item.playCountLabel === 'string' ? item.playCountLabel : formatHeatLabel(heatScore),
          likesBase: typeof item.likesBase === 'number' ? item.likesBase : 0,
          rating: typeof item.rating === 'number' && item.rating > 0 ? item.rating : undefined,
          releaseYear: typeof item.releaseYear === 'string' ? item.releaseYear : '2026',
          studio: typeof item.studio === 'string' ? item.studio : '自定义片源',
          synopsis: typeof item.synopsis === 'string' ? item.synopsis : '',
          topicIds: Array.isArray(item.topicIds) ? item.topicIds : [],
          isFeatured: Boolean(item.isFeatured),
          isNew: Boolean(item.isNew),
          episodes: Array.isArray(item.episodes) ? item.episodes : [],
        } as Drama;
      });

      let topics: Topic[] = [];
      try {
        const topicsPayload = await requestJson<unknown>(`${activeBase}/topics`, {
          ttlMs: CATALOG_TTL_MS,
        });
        const rawTopics = unwrapArray<Partial<Topic>>(topicsPayload);
        topics = rawTopics
          .filter((t) => typeof t.title === 'string' && t.title.trim())
          .map((t, idx) => ({
            id: typeof t.id === 'string' ? t.id : `topic-${idx + 1}`,
            slug: typeof t.slug === 'string' ? t.slug : undefined,
            title: t.title!.trim(),
            subtitle: typeof t.subtitle === 'string' ? t.subtitle : '',
            coverUrl: t.coverUrl ? normalizeImageUrl(t.coverUrl) : '',
            dramaIds: Array.isArray(t.dramaIds) ? t.dramaIds : [],
            videoCount: typeof t.videoCount === 'number' ? t.videoCount : undefined,
            accentNote: typeof t.accentNote === 'string' ? t.accentNote : '精选专题',
          }));
      } catch {
        topics = [];
      }

      return {
        dramas,
        topics,
        source: 'custom',
      };
    }
  } catch (err) {
    if (DEMO_DRAMAS.length > 0) {
      return {
        dramas: DEMO_DRAMAS,
        topics: DEMO_TOPICS,
        source: 'demo',
      };
    }
    const reason = err instanceof Error ? err.message : '无法连接至短剧片源接口';
    return {
      dramas: [],
      topics: [],
      source: 'custom',
      warning: `片源接口连接受阻（${reason}）。请检查网络或切换线路。`,
    };
  }

  if (DEMO_DRAMAS.length > 0) {
    return {
      dramas: DEMO_DRAMAS,
      topics: DEMO_TOPICS,
      source: 'demo',
    };
  }

  return {
    dramas: [],
    topics: [],
    source: 'custom',
    warning: '片源接口未返回剧集列表，请检查网络或切换线路。',
  };
}

export interface HomeSectionsData {
  original: Drama[];
  featured: Drama[];
  latest: Drama[];
  hot: Drama[];
  topics: Topic[];
}

function parseCardsFromSectionHtml(htmlChunk: string, defaultCategory: DramaCategory = '短剧'): Drama[] {
  const cardRegex = /<div class=["']hg-drama-card["'][\s\S]*?<\/div>\s*<\/div>\s*<\/div>/g;
  let match: RegExpExecArray | null;
  const dramas: Drama[] = [];

  while ((match = cardRegex.exec(htmlChunk)) !== null) {
    const cardHtml = match[0];
    const idMatch =
      cardHtml.match(/data-track-item-id=["']([^"']+)["']/) ||
      cardHtml.match(/href=["']\/video\/(\d+)\/?["']/);
    const id = idMatch ? idMatch[1].trim() : '';

    const titleMatch =
      cardHtml.match(/data-track-item-name=["']([^"']+)["']/) ||
      cardHtml.match(/class=["']hg-drama-card__title["'][^>]*><a[^>]*>([^<]+)<\/a>/) ||
      cardHtml.match(/alt=["']([^"']+)["']/);
    const title = titleMatch ? titleMatch[1].trim() : '';

    if (!id || !title) continue;

    const coverMatch = cardHtml.match(/data-src=["']([^"']+)["']/) || cardHtml.match(/src=["']([^"']+)["']/);
    const posterUrl = normalizeImageUrl(coverMatch ? coverMatch[1] : '');

    const scoreMatch = cardHtml.match(/class=["']hg-drama-card__score["']>([^<]+)<\/span>/);
    const parsedScore = scoreMatch ? parseFloat(scoreMatch[1].replace('分', '')) : NaN;
    const rating = Number.isFinite(parsedScore) && parsedScore > 0 ? parsedScore : undefined;

    const epMatch = cardHtml.match(/class=["']hg-drama-card__episode["']>([^<]+)<\/span>/);
    const epText = epMatch ? epMatch[1].trim() : '';
    const epNumMatch = epText.match(/\d+/);
    const totalEpisodes = epNumMatch ? parseInt(epNumMatch[0], 10) : 1;

    const viewsMatch = cardHtml.match(/class=["']hg-drama-card__views["'][^>]*>([\s\S]*?)<\/span>/);
    const views = viewsMatch ? viewsMatch[1].replace(/<[^>]+>/g, '').trim() : '';

    const tags: string[] = [];
    const tagRegex = /<span class=["']hg-tag["'][^>]*>([^<]+)<\/span>/g;
    let tm: RegExpExecArray | null;
    while ((tm = tagRegex.exec(cardHtml)) !== null) {
      tags.push(tm[1].trim());
    }

    const isOriginal = cardHtml.includes('原创') || defaultCategory === '黄果原创';
    const isNew = cardHtml.includes('新片');

    dramas.push({
      id,
      title,
      tagline: tags.length > 0 ? tags.slice(0, 3).join(' · ') : '精选微短剧',
      category: defaultCategory === '黄果原创' ? '黄果原创' : tags.includes('漫剧') ? '漫剧' : '短剧',
      genres: tags.length > 0 ? tags : ['都市'],
      posterUrl,
      heroUrl: posterUrl,
      status: epText.includes('全') || epText.includes('完结') ? '已完结' : '连载中',
      totalEpisodes,
      updatedEpisodes: totalEpisodes,
      playCountLabel: views || undefined,
      likesBase: 0,
      rating,
      releaseYear: '2026',
      studio: isOriginal ? '黄果原创' : '黄果短剧',
      synopsis: '',
      topicIds: [],
      isFeatured: isOriginal,
      isNew,
      episodes: Array.from({ length: totalEpisodes }, (_, i) => ({
        number: i + 1,
        title: `第 ${i + 1} 集`,
        hook: '',
        durationSeconds: 90,
        subtitles: [],
        posterUrl: posterUrl || undefined,
      })),
    });
  }
  return dramas;
}

function parseTopicsFromSectionHtml(htmlChunk: string): Topic[] {
  const topics: Topic[] = [];
  const topicRegex = /<a class=["']hg-topic-card["'][\s\S]*?<\/a>/g;
  let match: RegExpExecArray | null;
  while ((match = topicRegex.exec(htmlChunk)) !== null) {
    const tHtml = match[0];
    const idMatch = tHtml.match(/href=["']\/topics\/([^"'/]+)\/?["']/);
    const slug = idMatch ? idMatch[1] : '';
    const titleMatch = tHtml.match(/class=["']hg-topic-card__title["']>([^<]+)<\/h3>/);
    const title = titleMatch ? titleMatch[1].trim() : '';
    const metaMatch = tHtml.match(/class=["']hg-topic-card__meta["'][^>]*><span>([^<]+)<\/span>/);
    const countText = metaMatch ? metaMatch[1].trim() : '';
    const descMatch = tHtml.match(/class=["']hg-topic-card__desc["']>([^<]+)<\/p>/);
    const desc = descMatch ? descMatch[1].trim() : '';
    const coverMatch = tHtml.match(/data-src=["']([^"']+)["']/) || tHtml.match(/src=["']([^"']+)["']/);
    const cover = coverMatch ? normalizeImageUrl(coverMatch[1]) : '';

    if (title) {
      topics.push({
        id: slug || title,
        slug: slug || undefined,
        title,
        subtitle: desc,
        coverUrl: cover,
        dramaIds: [],
        accentNote: countText || '精选专辑',
      });
    }
  }
  return topics;
}

export function parseHomeSectionsFromHtml(html: string): HomeSectionsData | null {
  const secRegex = /<section\b[^>]*class=["']([^"']*)["'][^>]*>([\s\S]*?)<\/section>/g;
  let match: RegExpExecArray | null;
  let original: Drama[] = [];
  let featured: Drama[] = [];
  let latest: Drama[] = [];
  let hot: Drama[] = [];
  let topics: Topic[] = [];

  while ((match = secRegex.exec(html)) !== null) {
    const content = match[2];
    const h2Match = content.match(/<h2>([^<]+)<\/h2>/);
    if (!h2Match) continue;
    const sectionName = h2Match[1].trim();

    if (sectionName === '黄果原创') {
      original = parseCardsFromSectionHtml(content, '黄果原创');
    } else if (sectionName === '精选推荐') {
      featured = parseCardsFromSectionHtml(content);
    } else if (sectionName === '最近上新') {
      latest = parseCardsFromSectionHtml(content);
    } else if (sectionName === '热播短剧') {
      hot = parseCardsFromSectionHtml(content);
    } else if (sectionName === '专题推荐') {
      topics = parseTopicsFromSectionHtml(content);
    }
  }

  if (original.length > 0 || featured.length > 0 || latest.length > 0 || hot.length > 0) {
    return { original, featured, latest, hot, topics };
  }
  return null;
}

export function deriveHomeSections(dramas: Drama[], topics: Topic[]): HomeSectionsData {
  const original = dramas.filter(
    (d) => d.category === '黄果原创' || d.studio?.includes('原创')
  );
  const finalOriginal = original.length >= 4 ? original : dramas.slice(0, 6);

  const featured = dramas.filter(
    (d) => d.isFeatured || (d.rating && d.rating >= 9.0)
  );
  const finalFeatured =
    featured.length >= 4
      ? featured
      : [...dramas].sort((a, b) => (b.rating ?? 0) - (a.rating ?? 0)).slice(0, 6);

  const latest = [...dramas].slice(0, 8);
  const hot = [...dramas].sort((a, b) => (b.heatScore ?? 0) - (a.heatScore ?? 0)).slice(0, 8);

  return {
    original: finalOriginal.slice(0, 6),
    featured: finalFeatured.slice(0, 6),
    latest,
    hot,
    topics,
  };
}

async function fetchHomeHtmlFallback(normalizedBase: string): Promise<HomeSectionsData | null> {
  try {
    const homeUrl = normalizedBase.endsWith('/') ? normalizedBase : `${normalizedBase}/`;
    const html = await requestText(homeUrl, { ttlMs: CATALOG_TTL_MS });
    return parseHomeSectionsFromHtml(html);
  } catch (err) {
    console.warn('[dramaApi] fetchHomeSections HTML fallback failed:', err);
    return null;
  }
}

export async function fetchHomeSections(
  baseUrl?: string,
  dramas: Drama[] = [],
  topics: Topic[] = []
): Promise<HomeSectionsData> {
  const normalized = normalizeBaseUrl(baseUrl || 'https://huangguoai.com');
  if (normalized) {
    // 1. Primary path: structured JSON endpoints (/api/home + /api/videos?is_original=1 + /api/ranks/hot)
    try {
      const [homeRes, originalRes, hotList] = await Promise.all([
        requestJson<{
          data?: {
            featured?: HuangguoVideoItem[];
            latest?: HuangguoVideoItem[];
            topic_rec?: HuangguoTopicItem[];
          };
        }>(`${normalized}/api/home`, { ttlMs: CATALOG_TTL_MS, validateEnvelope: true }).catch(() => null),
        requestJson<{
          data?: {
            items?: HuangguoVideoItem[];
          };
        }>(`${normalized}/api/videos?is_original=1&page=1&size=6&sort=new`, {
          ttlMs: CATALOG_TTL_MS,
          validateEnvelope: true,
        }).catch(() => null),
        fetchRankings(normalized, 'hot', 1, 8).catch(() => []),
      ]);

      const featured = (homeRes?.data?.featured || []).map((item, idx) =>
        transformHuangguoItemToDrama(item, idx)
      );
      const latest = (homeRes?.data?.latest || []).map((item, idx) =>
        transformHuangguoItemToDrama(item, idx)
      );
      const original = (originalRes?.data?.items || []).map((item, idx) =>
        transformHuangguoItemToDrama(item, idx)
      );
      const homeTopics = (homeRes?.data?.topic_rec || []).map((t, idx) =>
        transformTopicItem(t, idx)
      );

      if (original.length > 0 || featured.length > 0 || latest.length > 0 || hotList.length > 0) {
        return {
          original: original.length > 0 ? original : dramas.slice(0, 6),
          featured: featured.length > 0 ? featured : dramas.slice(0, 6),
          latest: latest.length > 0 ? latest : dramas.slice(0, 8),
          hot: hotList.length > 0 ? hotList.slice(0, 8) : dramas.slice(0, 8),
          topics: homeTopics.length > 0 ? homeTopics : topics,
        };
      }
    } catch (err) {
      console.warn('[dramaApi] fetchHomeSections JSON endpoints failed, trying HTML fallback:', err);
    }

    // 2. Secondary fallback: isolated HTML parsing for HTML-only mirrors
    const parsed = await fetchHomeHtmlFallback(normalized);
    if (parsed && (parsed.original.length > 0 || parsed.featured.length > 0 || parsed.latest.length > 0)) {
      return {
        original: parsed.original.length > 0 ? parsed.original : dramas.slice(0, 6),
        featured: parsed.featured.length > 0 ? parsed.featured : dramas.slice(0, 6),
        latest: parsed.latest.length > 0 ? parsed.latest : dramas.slice(0, 8),
        hot: parsed.hot.length > 0 ? parsed.hot : dramas.slice(0, 8),
        topics: parsed.topics.length > 0 ? parsed.topics : topics,
      };
    }
  }

  return deriveHomeSections(dramas, topics);
}

export interface ChannelDramasResult {
  dramas: Drama[];
  total: number;
  page: number;
  hasMore: boolean;
}

export async function fetchChannelDramas(
  baseUrl: string,
  channel: DramaCategory | string,
  page: number = 1,
  sortMode: 'new' | 'hot' = 'new',
  size: number = 24,
  subFilter?: string
): Promise<ChannelDramasResult> {
  const activeBase = normalizeBaseUrl(baseUrl || 'https://huangguoai.com');
  if (!activeBase) {
    let filtered = DEMO_DRAMAS;
    if (channel === '短剧') {
      filtered = DEMO_DRAMAS.filter((d) => d.category === '短剧');
    } else if (channel === '漫剧') {
      filtered = DEMO_DRAMAS.filter((d) => d.category === '漫剧');
    } else if (channel === '黄果原创') {
      filtered = DEMO_DRAMAS.filter((d) => d.category === '黄果原创' || d.studio.includes('原创'));
      if (subFilter === 'manju') {
        filtered = filtered.filter((d) => d.category === '漫剧');
      } else if (subFilter === 'duanju') {
        filtered = filtered.filter((d) => d.category === '短剧');
      }
    } else if (channel === '排行榜') {
      filtered = [...DEMO_DRAMAS].sort((a, b) => (b.heatScore ?? 0) - (a.heatScore ?? 0));
    }
    const start = (page - 1) * size;
    const pageItems = filtered.slice(start, start + size);
    return {
      dramas: pageItems,
      total: filtered.length,
      page,
      hasMore: start + size < filtered.length,
    };
  }

  const params = new URLSearchParams();
  params.set('page', String(page));
  params.set('size', String(size));

  let effectiveSort = sortMode;
  if (subFilter === 'hot' || subFilter === 'recommended') {
    effectiveSort = 'hot';
  } else if (subFilter === 'latest') {
    effectiveSort = 'new';
  }

  if (channel === '短剧') {
    params.set('cate_id', '24');
    params.set('sort', effectiveSort);
  } else if (channel === '漫剧') {
    params.set('cate_id', '25');
    params.set('sort', effectiveSort);
  } else if (channel === 'AI换脸') {
    params.set('cate_id', '26');
    params.set('sort', effectiveSort);
  } else if (channel === 'AI魔改') {
    params.set('cate_id', '27');
    params.set('sort', effectiveSort);
  } else if (channel === '黄果原创') {
    params.set('is_original', '1');
    if (subFilter === 'manju') {
      params.set('cate_id', '25');
    } else if (subFilter === 'duanju') {
      params.set('cate_id', '24');
    }
    params.set('sort', effectiveSort);
  } else if (channel === '排行榜') {
    params.set('sort', 'hot');
  } else {
    params.set('sort', effectiveSort);
  }

  const url = `${activeBase}/api/videos?${params.toString()}`;
  try {
    const res = await requestJson<{
      data?: {
        items?: HuangguoVideoItem[];
        pagination?: { total: number };
      };
    }>(url, { ttlMs: 60 * 1000, validateEnvelope: true });

    const items = res?.data?.items || [];
    const total = res?.data?.pagination?.total || items.length;
    const dramas = items.map((item, idx) =>
      transformHuangguoItemToDrama(item, (page - 1) * size + idx)
    );

    return {
      dramas,
      total,
      page,
      hasMore: page * size < total,
    };
  } catch (err) {
    console.warn(`[dramaApi] fetchChannelDramas failed for channel=${channel}, page=${page}:`, err);
    return {
      dramas: [],
      total: 0,
      page,
      hasMore: false,
    };
  }
}

export async function testCustomApiEndpoint(baseUrl: string): Promise<{
  ok: boolean;
  message: string;
  count?: number;
  latencyMs?: number;
}> {
  if (!isValidHttpUrl(baseUrl)) {
    return {
      ok: false,
      message: '请输入以 http:// 或 https:// 开头的有效 API 地址，或本地代理路径如 /api-hg。',
    };
  }

  const normalized = normalizeBaseUrl(baseUrl);
  const start = performance.now();

  try {
    const hgPayload = await requestJson<{
      data?: {
        items?: HuangguoVideoItem[];
        pagination?: { total: number };
      };
    }>(`${normalized}/api/videos?page=1&size=5`, { timeoutMs: 8000, forceRefresh: true });

    const latencyMs = Math.round(performance.now() - start);
    const items = hgPayload?.data?.items || [];
    const total = hgPayload?.data?.pagination?.total || items.length;

    if (items.length > 0) {
      return {
        ok: true,
        message: `成功连通黄果短剧 API（共收录 ${total} 部短剧，响应耗时 ${latencyMs}ms）。`,
        count: total,
        latencyMs,
      };
    }
  } catch {
    // try generic
  }

  try {
    const payload = await requestJson<unknown>(`${normalized}/dramas`, {
      timeoutMs: 8000,
      forceRefresh: true,
    });
    const list = unwrapArray<unknown>(payload);
    const latencyMs = Math.round(performance.now() - start);

    if (list.length > 0) {
      return {
        ok: true,
        message: `连接成功，读取到 ${list.length} 部剧集（响应耗时 ${latencyMs}ms）。`,
        count: list.length,
        latencyMs,
      };
    }

    return {
      ok: false,
      message: `接口可访问（${latencyMs}ms），但未识别到短剧列表数据。`,
      latencyMs,
    };
  } catch (err) {
    return {
      ok: false,
      message: err instanceof Error ? err.message : '接口测试失败，请检查网络代理与 CORS 设置。',
    };
  }
}

/**
 * Fetches real server-backed ranking lists:
 * - 'hot' -> GET /api/ranks/hot
 * - 'recommend' -> GET /api/ranks/recommend
 * - 'potential' -> GET /api/ranks/potential
 * - 'new' -> GET /api/videos?sort=new
 * - 'comic' -> GET /api/videos?cate_id=25&sort=hot
 */
export async function fetchRankings(
  baseUrl: string,
  type: RankingType,
  page = 1,
  size = 20
): Promise<Drama[]> {
  const activeBase = normalizeBaseUrl(baseUrl || '');
  if (!activeBase) {
    return deriveRankings(DEMO_DRAMAS, type).slice(0, size);
  }

  const endpoint =
    type === 'hot' || type === 'recommend' || type === 'potential'
      ? `${activeBase}/api/ranks/${type}`
      : type === 'comic'
        ? `${activeBase}/api/videos?page=${page}&size=${size}&cate_id=25&sort=hot`
        : `${activeBase}/api/videos?page=${page}&size=${size}&sort=new`;

  try {
    const res = await requestJson<{
      data?: {
        items?: HuangguoVideoItem[];
      };
    }>(endpoint, { ttlMs: CATALOG_TTL_MS, validateEnvelope: true });

    const items = res?.data?.items || [];
    if (items.length > 0) {
      return items.slice(0, size).map((item, idx) => transformHuangguoItemToDrama(item, idx));
    }

    // If /api/ranks/:type returned empty, fallback to /api/videos?sort=hot for 'hot'
    if (type === 'hot' || type === 'recommend' || type === 'potential') {
      const fallbackSort = type === 'potential' ? 'new' : 'hot';
      const fallbackRes = await requestJson<{
        data?: { items?: HuangguoVideoItem[] };
      }>(`${activeBase}/api/videos?page=${page}&size=${size}&sort=${fallbackSort}`, {
        ttlMs: CATALOG_TTL_MS,
        validateEnvelope: true,
      });
      return (fallbackRes?.data?.items || []).map((item, idx) =>
        transformHuangguoItemToDrama(item, idx)
      );
    }
  } catch (err) {
    console.warn(`[dramaApi] fetchRankings failed for type="${type}":`, err);
  }

  return [];
}

export function deriveRankings(dramas: Drama[], type: RankingType): Drama[] {
  const copy = [...dramas];
  if (type === 'comic') {
    return copy
      .filter((d) => d.category === '漫剧')
      .concat(copy.filter((d) => d.category !== '漫剧'))
      .sort((a, b) => {
        const aComic = a.category === '漫剧' ? 1 : 0;
        const bComic = b.category === '漫剧' ? 1 : 0;
        if (aComic !== bComic) return bComic - aComic;
        return (b.heatScore ?? 0) - (a.heatScore ?? 0);
      });
  }

  if (type === 'new' || type === 'potential') {
    return copy.sort((a, b) => {
      const aNew = a.isNew ? 1 : 0;
      const bNew = b.isNew ? 1 : 0;
      if (aNew !== bNew) return bNew - aNew;
      return b.updatedEpisodes - a.updatedEpisodes;
    });
  }

  if (type === 'recommend') {
    return copy.sort((a, b) => {
      const aFeat = a.isFeatured ? 1 : 0;
      const bFeat = b.isFeatured ? 1 : 0;
      if (aFeat !== bFeat) return bFeat - aFeat;
      return (b.rating ?? 0) - (a.rating ?? 0);
    });
  }

  return copy.sort((a, b) => (b.heatScore ?? 0) - (a.heatScore ?? 0));
}

export function filterDramasByQuery(dramas: Drama[], rawQuery: string): Drama[] {
  const q = rawQuery.trim().toLowerCase();
  if (!q) return [];

  return dramas.filter((drama) => {
    const haystack = [
      drama.title,
      drama.tagline,
      drama.category,
      drama.studio,
      drama.synopsis,
      ...drama.genres,
    ]
      .join(' ')
      .toLowerCase();
    return haystack.includes(q);
  });
}

export interface VersionCheckResult {
  ok: boolean;
  currentVersion: string;
  latestVersion?: string;
  hasUpdate: boolean;
  releaseName?: string;
  releaseNotes?: string;
  releaseUrl?: string;
  downloadUrl?: string;
  publishedAt?: string;
  error?: string;
}

export function compareSemver(a: string, b: string): number {
  const pa = a.replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
  const pb = b.replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
  const len = Math.max(pa.length, pb.length);
  for (let i = 0; i < len; i++) {
    const na = pa[i] ?? 0;
    const nb = pb[i] ?? 0;
    if (na > nb) return 1;
    if (na < nb) return -1;
  }
  return 0;
}

/**
 * Checks GitHub Releases API (with raw package.json fallback on 403/404)
 * to compare current client version against the latest release.
 */
export async function fetchLatestVersionInfo(
  currentVersion = '2.5.0',
  options?: { forceRefresh?: boolean; repo?: string }
): Promise<VersionCheckResult> {
  const repo = options?.repo || DEFAULT_GITHUB_REPO;
  const releasesApiUrl = `https://api.github.com/repos/${repo}/releases/latest`;
  const rawPkgUrl = `https://raw.githubusercontent.com/${repo}/main/package.json`;
  const fallbackReleaseUrl = `https://github.com/${repo}/releases`;

  try {
    const release = await requestJson<{
      tag_name?: string;
      name?: string;
      body?: string;
      html_url?: string;
      published_at?: string;
      assets?: Array<{ name?: string; browser_download_url?: string }>;
    }>(releasesApiUrl, {
      headers: { Accept: 'application/vnd.github+json' },
      timeoutMs: 8000,
      ttlMs: VERSION_TTL_MS,
      forceRefresh: options?.forceRefresh,
    });

    const latestVersion = (release.tag_name || '').replace(/^v/i, '').trim();
    if (latestVersion) {
      const apkAsset = release.assets?.find(
        (a) => typeof a.name === 'string' && a.name.toLowerCase().endsWith('.apk')
      );
      return {
        ok: true,
        currentVersion,
        latestVersion,
        hasUpdate: compareSemver(latestVersion, currentVersion) > 0,
        releaseName: release.name || `v${latestVersion}`,
        releaseNotes: release.body,
        releaseUrl: release.html_url || fallbackReleaseUrl,
        downloadUrl: apkAsset?.browser_download_url || release.html_url || fallbackReleaseUrl,
        publishedAt: release.published_at,
      };
    }
  } catch (err) {
    // Fallback to raw package.json if GitHub Releases returns 404 (no releases yet) or 403 (API rate limit)
    const status = err instanceof ApiAdapterError ? err.status : undefined;
    if (status === 403 || status === 404) {
      try {
        const pkg = await requestJson<{ version?: string }>(rawPkgUrl, {
          timeoutMs: 8000,
          ttlMs: VERSION_TTL_MS,
          forceRefresh: options?.forceRefresh,
        });
        const latestVersion = (pkg.version || '').replace(/^v/i, '').trim();
        if (latestVersion) {
          return {
            ok: true,
            currentVersion,
            latestVersion,
            hasUpdate: compareSemver(latestVersion, currentVersion) > 0,
            releaseName: `v${latestVersion}`,
            releaseUrl: fallbackReleaseUrl,
          };
        }
      } catch (rawErr) {
        return {
          ok: false,
          currentVersion,
          hasUpdate: false,
          error: rawErr instanceof Error ? rawErr.message : '版本检查失败，请稍后重试',
        };
      }
    }

    return {
      ok: false,
      currentVersion,
      hasUpdate: false,
      error: err instanceof Error ? err.message : '无法连接版本检查服务，请检查网络',
    };
  }

  return {
    ok: false,
    currentVersion,
    hasUpdate: false,
    error: '未获取到有效的版本发布信息',
  };
}
