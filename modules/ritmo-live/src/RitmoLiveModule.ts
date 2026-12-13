import { NativeModule, requireOptionalNativeModule } from 'expo';

export type LiveDiagnosis = {
  sdk: number;
  manufacturer: string;
  /** Template of the last timer: metric (Android 17, big countdown), progress (Android 16), standard or none. */
  style?: 'card' | 'metric' | 'progress' | 'standard' | 'none';
  /** User/system allows Live Updates for MRitmo (Android 16+); null below 16. */
  canPost: boolean | null;
  /** The last timer notification met every Live Update requirement. */
  promotable: boolean | null;
  /** A timer notification is showing right now. */
  active: boolean;
  /** The system actually promoted it (FLAG_PROMOTED_ONGOING). */
  promoted: boolean | null;
};

declare class RitmoLiveModule extends NativeModule<{}> {
  start(title: string, endsAt: number, totalMs: number): void;
  pause(title: string, remainingMs: number, totalMs: number): void;
  stop(): void;
  /** 1.12.3: day % (second metric) and the character (large icon) for the next start/pause. Rows joined by \n; colors as "O=#0A0A0B,C=#FFFFFF". */
  setExtras(dayPercent: number, rows: string, lightColors: string, darkColors: string): void;
  /** 1.12: how the focus notification looks. system = Live Update, chip + Now Bar (default); card = MRitmo's own card in the notification. */
  getStyle(): 'card' | 'system';
  setStyle(style: 'card' | 'system'): void;
  diagnose(): LiveDiagnosis;
  openPromotionSettings(): void;
  /** Opens the email app's inbox. Throws when the phone has none. */
  openEmailApp(): void;
  /** Keeps the screen on (full-screen timer). */
  keepScreenOn(on: boolean): void;
}

/** Null on web and in Expo Go, where the native code is not compiled in. */
export default requireOptionalNativeModule<RitmoLiveModule>('RitmoLive');
