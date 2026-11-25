import type { PlaybackRate, QualityPreference } from '../../types/drama';

export const PLAYBACK_RATES: PlaybackRate[] = [0.75, 1, 1.25, 1.5, 2];

export const QUALITY_OPTIONS: { value: QualityPreference; label: string }[] = [
  { value: 'auto', label: '自动' },
  { value: '1080p', label: '1080P' },
  { value: '720p', label: '720P' },
  { value: '480p', label: '480P' },
];

export type FitMode = 'auto' | 'contain' | 'cover';

export interface StreamErrorInfo {
  message: string;
  isAuthOrExpired?: boolean;
  httpStatus?: number;
}

export function formatTime(seconds: number): string {
  const safe = Math.max(0, Math.floor(seconds));
  const m = Math.floor(safe / 60);
  const s = safe % 60;
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
}

export function formatLikes(count: number): string {
  if (count >= 10000) {
    return `${(count / 10000).toFixed(1)}万`;
  }
  return String(count);
}

export function isAuthOrExpiredMessage(message?: string, httpStatus?: number): boolean {
  if (httpStatus === 401 || httpStatus === 403 || httpStatus === 410) {
    return true;
  }
  if (!message) return false;
  const lower = message.toLowerCase();
  return (
    lower.includes('403') ||
    lower.includes('401') ||
    lower.includes('410') ||
    lower.includes('forbidden') ||
    lower.includes('unauthorized') ||
    lower.includes('expired') ||
    lower.includes('过期') ||
    lower.includes('鉴权')
  );
}
