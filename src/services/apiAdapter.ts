/**
 * Centralized HTTP API Adapter Layer
 *
 * Provides:
 * - Unified request timeout handling via AbortController
 * - Structured error classification (ApiAdapterError)
 * - In-memory TTL caching with bounded size
 * - Concurrent GET in-flight deduplication
 * - Envelope / array response unwrapping helpers
 */

export type ApiErrorCode =
  | 'TIMEOUT'
  | 'NETWORK'
  | 'HTTP_ERROR'
  | 'PARSE_ERROR'
  | 'API_ERROR'
  | 'INVALID_URL';

export class ApiAdapterError extends Error {
  readonly code: ApiErrorCode;
  readonly status?: number;
  readonly url?: string;

  constructor(
    code: ApiErrorCode,
    message: string,
    options?: { status?: number; url?: string; cause?: unknown }
  ) {
    super(message);
    this.name = 'ApiAdapterError';
    this.code = code;
    this.status = options?.status;
    this.url = options?.url;
    if (options?.cause !== undefined) {
      (this as { cause?: unknown }).cause = options.cause;
    }
  }
}

export interface ApiRequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE' | 'PATCH';
  headers?: Record<string, string>;
  body?: BodyInit | null;
  timeoutMs?: number;
  ttlMs?: number;
  forceRefresh?: boolean;
  cacheKey?: string;
  /** If true, throws ApiAdapterError('API_ERROR') when huangguoai envelope has status === 0. */
  validateEnvelope?: boolean;
}

interface CacheEntry {
  value: unknown;
  expiresAt: number;
}

export const DEFAULT_API_TIMEOUT_MS = 15000;
const MAX_CACHE_ENTRIES = 180;

const responseCache = new Map<string, CacheEntry>();
const inFlightRequests = new Map<string, Promise<unknown>>();

function buildCacheKey(url: string, options?: ApiRequestOptions): string {
  if (options?.cacheKey) return options.cacheKey;
  const method = options?.method || 'GET';
  return `${method}::${url}`;
}

export function getCachedValue<T>(key: string): T | undefined {
  const entry = responseCache.get(key);
  if (!entry) return undefined;
  if (entry.expiresAt <= Date.now()) {
    responseCache.delete(key);
    return undefined;
  }
  return entry.value as T;
}

export function setCachedValue<T>(key: string, value: T, ttlMs: number): void {
  if (ttlMs <= 0) return;
  if (responseCache.size >= MAX_CACHE_ENTRIES) {
    const oldestKey = responseCache.keys().next().value;
    if (oldestKey !== undefined) {
      responseCache.delete(oldestKey);
    }
  }
  responseCache.set(key, {
    value,
    expiresAt: Date.now() + ttlMs,
  });
}

export function invalidateCache(keyOrPrefix: string, isPrefix = false): void {
  if (!isPrefix) {
    responseCache.delete(keyOrPrefix);
    return;
  }
  for (const key of responseCache.keys()) {
    if (key.startsWith(keyOrPrefix)) {
      responseCache.delete(key);
    }
  }
}

export function clearApiCache(): void {
  responseCache.clear();
}

async function executeFetch(
  url: string,
  options: ApiRequestOptions,
  defaultAccept: string
): Promise<Response> {
  const timeoutMs = options.timeoutMs ?? DEFAULT_API_TIMEOUT_MS;
  const controller = new AbortController();
  const timer = globalThis.setTimeout(() => controller.abort(), timeoutMs);

  try {
    const response = await fetch(url, {
      method: options.method || 'GET',
      headers: {
        Accept: defaultAccept,
        ...options.headers,
      },
      body: options.body,
      signal: controller.signal,
    });

    if (!response.ok) {
      throw new ApiAdapterError(
        'HTTP_ERROR',
        `服务端返回 HTTP ${response.status}`,
        { status: response.status, url }
      );
    }

    return response;
  } catch (err) {
    if (err instanceof ApiAdapterError) {
      throw err;
    }
    if (
      (err instanceof DOMException && err.name === 'AbortError') ||
      (err instanceof Error && err.name === 'AbortError')
    ) {
      throw new ApiAdapterError(
        'TIMEOUT',
        `请求超时（超过 ${Math.round(timeoutMs / 1000)} 秒），请检查网络或代理设置`,
        { url, cause: err }
      );
    }
    throw new ApiAdapterError(
      'NETWORK',
      err instanceof Error ? err.message : '网络请求失败',
      { url, cause: err }
    );
  } finally {
    globalThis.clearTimeout(timer);
  }
}

export async function requestJson<T>(
  url: string,
  options: ApiRequestOptions = {}
): Promise<T> {
  const method = options.method || 'GET';
  const ttlMs = options.ttlMs ?? 0;
  const key = buildCacheKey(url, options);

  if (options.forceRefresh) {
    responseCache.delete(key);
  } else if (method === 'GET' && ttlMs > 0) {
    const cached = getCachedValue<T>(key);
    if (cached !== undefined) {
      return cached;
    }
  }

  if (method === 'GET' && !options.forceRefresh) {
    const ongoing = inFlightRequests.get(key);
    if (ongoing) {
      return ongoing as Promise<T>;
    }
  }

  const run = async (): Promise<T> => {
    const response = await executeFetch(url, options, 'application/json');
    let parsed: unknown;
    try {
      parsed = await response.json();
    } catch (err) {
      throw new ApiAdapterError('PARSE_ERROR', '响应 JSON 解析失败', {
        status: response.status,
        url,
        cause: err,
      });
    }

    if (options.validateEnvelope && parsed && typeof parsed === 'object') {
      const rec = parsed as Record<string, unknown>;
      if (rec.status === 0) {
        const msg =
          typeof rec.msg === 'string' && rec.msg.trim()
            ? rec.msg.trim()
            : '接口返回业务错误';
        throw new ApiAdapterError('API_ERROR', msg, { status: response.status, url });
      }
    }

    if (method === 'GET' && ttlMs > 0) {
      setCachedValue(key, parsed, ttlMs);
    }
    return parsed as T;
  };

  if (method === 'GET' && !options.forceRefresh) {
    const promise = run().finally(() => {
      inFlightRequests.delete(key);
    });
    inFlightRequests.set(key, promise);
    return promise;
  }

  return run();
}

export async function requestText(
  url: string,
  options: ApiRequestOptions = {}
): Promise<string> {
  const method = options.method || 'GET';
  const ttlMs = options.ttlMs ?? 0;
  const key = `TEXT::${buildCacheKey(url, options)}`;

  if (options.forceRefresh) {
    responseCache.delete(key);
  } else if (method === 'GET' && ttlMs > 0) {
    const cached = getCachedValue<string>(key);
    if (cached !== undefined) {
      return cached;
    }
  }

  const response = await executeFetch(
    url,
    options,
    'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8'
  );
  const text = await response.text();
  if (method === 'GET' && ttlMs > 0) {
    setCachedValue(key, text, ttlMs);
  }
  return text;
}

export function unwrapHuangguoEnvelope<T>(payload: unknown): {
  ok: boolean;
  data?: T;
  msg?: string;
} {
  if (!payload || typeof payload !== 'object') {
    return { ok: false };
  }
  const rec = payload as Record<string, unknown>;
  const status = typeof rec.status === 'number' ? rec.status : 1;
  if (status === 0) {
    return {
      ok: false,
      msg: typeof rec.msg === 'string' ? rec.msg : undefined,
    };
  }
  return {
    ok: true,
    data: (rec.data !== undefined ? rec.data : payload) as T,
    msg: typeof rec.msg === 'string' ? rec.msg : undefined,
  };
}

export function unwrapArray<T>(payload: unknown): T[] {
  if (Array.isArray(payload)) return payload as T[];
  if (payload && typeof payload === 'object') {
    const record = payload as Record<string, unknown>;
    if (Array.isArray(record.data)) return record.data as T[];
    if (record.data && typeof record.data === 'object') {
      const dataRecord = record.data as Record<string, unknown>;
      if (Array.isArray(dataRecord.items)) return dataRecord.items as T[];
      if (Array.isArray(dataRecord.list)) return dataRecord.list as T[];
    }
    if (Array.isArray(record.items)) return record.items as T[];
    if (Array.isArray(record.list)) return record.list as T[];
  }
  return [];
}
