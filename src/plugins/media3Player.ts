import { Capacitor, registerPlugin, type PluginListenerHandle } from '@capacitor/core';

export interface InitPlayerOptions {
  sessionId: string;
  streamUrl: string;
  autoPlay?: boolean;
  forceReload?: boolean;
  startSeconds?: number;
  headers?: Record<string, string>;
  resizeMode?: 'fit' | 'zoom' | 'fill';
}

export interface PlayerEventContext {
  sessionId?: string;
}

export interface PlaybackStateEvent extends PlayerEventContext {
  state: 'idle' | 'buffering' | 'ready' | 'ended';
  slot?: number;
  reason?: string;
}

export interface IsPlayingEvent extends PlayerEventContext {
  isPlaying: boolean;
  playWhenReady: boolean;
}

export interface TimeUpdateEvent extends PlayerEventContext {
  currentTime: number;
  duration: number;
  bufferedPosition: number;
  activeSlot?: number;
}

export interface VideoSizeEvent extends PlayerEventContext {
  width: number;
  height: number;
}

export interface PlayerErrorEvent extends PlayerEventContext {
  message: string;
  errorCode: number;
  errorCodeName?: string;
  httpStatus?: number;
  isAuthOrExpired?: boolean;
  errorType?: 'http' | 'network' | 'source' | 'decode' | 'unknown';
  hint?: 'token_expired' | 'http_error' | 'network_error' | 'source_error' | string;
}

export interface PlayerLifecycleEvent extends PlayerEventContext {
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

export interface PlayerStateSnapshot extends PlayerEventContext {
  initialized: boolean;
  state: PlaybackStateEvent['state'];
  isPlaying: boolean;
  playWhenReady: boolean;
  firstFrameRendered: boolean;
  width: number;
  height: number;
  error?: PlayerErrorEvent;
  currentTime: number;
  duration: number;
  bufferedPosition: number;
  activeSlot: number;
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
  preload(options: { streamUrl: string; headers?: Record<string, string> }): Promise<void>;
  setVisibility(options: { visible: boolean }): Promise<void>;
  setImmersive(options: { enabled: boolean }): Promise<void>;
  setOrientation(options: { orientation: 'landscape' | 'portrait' | 'sensor' | 'auto' }): Promise<void>;
  getOrientation(): Promise<{ orientation: 'landscape' | 'portrait' }>;
  getPlayerState(): Promise<PlayerStateSnapshot>;
  destroy(): Promise<void>;

  addListener(
    eventName: 'firstFrameRendered',
    listenerFunc: (event: PlayerEventContext) => void
  ): Promise<PluginListenerHandle>;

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
    setImmersive: async () => {},
    setOrientation: async () => {},
    getOrientation: async () => ({ orientation: 'portrait' as const }),
    getPlayerState: async () => ({
      initialized: false,
      state: 'idle' as const,
      isPlaying: false,
      playWhenReady: false,
      firstFrameRendered: false,
      width: 0,
      height: 0,
      currentTime: 0,
      duration: 0,
      bufferedPosition: 0,
      activeSlot: 0,
    }),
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
