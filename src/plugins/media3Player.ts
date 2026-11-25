import { Capacitor, registerPlugin, type PluginListenerHandle } from '@capacitor/core';

export interface InitPlayerOptions {
  streamUrl: string;
  autoPlay?: boolean;
  startSeconds?: number;
  headers?: Record<string, string>;
  resizeMode?: 'fit' | 'zoom' | 'fill';
}

export interface PlaybackStateEvent {
  state: 'idle' | 'buffering' | 'ready' | 'ended';
  slot?: number;
  reason?: string;
}

export interface IsPlayingEvent {
  isPlaying: boolean;
}

export interface TimeUpdateEvent {
  currentTime: number;
  duration: number;
  bufferedPosition: number;
  activeSlot?: number;
}

export interface VideoSizeEvent {
  width: number;
  height: number;
}

export interface PlayerErrorEvent {
  message: string;
  errorCode: number;
  errorCodeName?: string;
  httpStatus?: number;
  isAuthOrExpired?: boolean;
  errorType?: 'http' | 'network' | 'source' | 'decode' | 'unknown';
  hint?: 'token_expired' | 'http_error' | 'network_error' | 'source_error' | string;
}

export interface PlayerLifecycleEvent {
  state:
    | 'paused'
    | 'stopped'
    | 'resumed'
    | 'audioFocusLoss'
    | 'audioFocusLossTransient'
    | 'audioFocusGain';
  wasPlaying?: boolean;
  pausedByLifecycle?: boolean;
  paused?: boolean;
  resumed?: boolean;
}

export interface NextPreparedEvent {
  slot: number;
  streamUrl: string;
}

export interface Media3PlayerPlugin {
  initPlayer(options: InitPlayerOptions): Promise<{ success: boolean; streamUrl: string }>;
  prepareNext(options: { streamUrl: string; headers?: Record<string, string> }): Promise<{ success: boolean; slot: number; streamUrl: string }>;
  switchToNext(options: { streamUrl?: string; autoPlay?: boolean; headers?: Record<string, string> }): Promise<{ success: boolean; zeroDelayHit: boolean; activeSlot: number }>;
  vibrate(options?: { type?: 'light' | 'medium' | 'heavy' | 'selection' }): Promise<void>;
  play(): Promise<void>;
  pause(): Promise<void>;
  seekTo(options: { seconds: number }): Promise<void>;
  setSpeed(options: { speed: number }): Promise<void>;
  setVolume(options: { volume: number }): Promise<void>;
  setResizeMode(options: { mode: 'fit' | 'zoom' | 'fill' }): Promise<void>;
  preload(options: { streamUrl: string }): Promise<void>;
  setVisibility(options: { visible: boolean }): Promise<void>;
  setOrientation(options: { orientation: 'landscape' | 'portrait' | 'sensor' | 'auto' }): Promise<void>;
  getOrientation(): Promise<{ orientation: 'landscape' | 'portrait' }>;
  destroy(): Promise<void>;

  addListener(
    eventName: 'playbackStateChanged',
    listenerFunc: (event: PlaybackStateEvent) => void
  ): Promise<PluginListenerHandle>;

  addListener(
    eventName: 'isPlayingChanged',
    listenerFunc: (event: IsPlayingEvent) => void
  ): Promise<PluginListenerHandle>;

  addListener(
    eventName: 'timeUpdate',
    listenerFunc: (event: TimeUpdateEvent) => void
  ): Promise<PluginListenerHandle>;

  addListener(
    eventName: 'videoSizeChanged',
    listenerFunc: (event: VideoSizeEvent) => void
  ): Promise<PluginListenerHandle>;

  addListener(
    eventName: 'playerError',
    listenerFunc: (event: PlayerErrorEvent) => void
  ): Promise<PluginListenerHandle>;

  addListener(
    eventName: 'nextPrepared',
    listenerFunc: (event: NextPreparedEvent) => void
  ): Promise<PluginListenerHandle>;

  addListener(
    eventName: 'lifecycle',
    listenerFunc: (event: PlayerLifecycleEvent) => void
  ): Promise<PluginListenerHandle>;

  removeAllListeners(): Promise<void>;
}

const Media3Player = registerPlugin<Media3PlayerPlugin>('Media3Player', {
  web: () => ({
    initPlayer: async () => ({ success: false, streamUrl: '' }),
    prepareNext: async () => ({ success: false, slot: 0, streamUrl: '' }),
    switchToNext: async () => ({ success: false, zeroDelayHit: false, activeSlot: 0 }),
    vibrate: async () => {},
    play: async () => {},
    pause: async () => {},
    seekTo: async () => {},
    setSpeed: async () => {},
    setVolume: async () => {},
    setResizeMode: async () => {},
    preload: async () => {},
    setVisibility: async () => {},
    setOrientation: async () => {},
    getOrientation: async () => ({ orientation: 'portrait' as const }),
    destroy: async () => {},
    addListener: async () => ({ remove: async () => {} }),
    removeAllListeners: async () => {},
  }),
});

/**
 * Checks if native Media3 (ExoPlayer) plugin is available on the current platform.
 */
export function isNativeMedia3Available(): boolean {
  return (
    Capacitor.isNativePlatform() &&
    Capacitor.getPlatform() === 'android' &&
    Capacitor.isPluginAvailable('Media3Player')
  );
}

export default Media3Player;
