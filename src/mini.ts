import type { Video } from "./state.svelte";
import type { Cue } from "./subtitles";

export type MiniStream = {
  hls?: string;
  url?: string;
  audio?: string;
};

export type PanelState = {
  video: Video;
  liked: boolean;
  paused: boolean;
  previous: boolean;
  next: boolean;
  subtitle: string;
  cues: Cue[];
  top: boolean;
  subtitles: boolean;
  error: boolean;
  corner: string;
  time: number;
  duration: number;
  volume: number;
  rate: number;
  stream?: MiniStream;
};

export type Control =
  | "ready"
  | "toggle"
  | "like"
  | "previous"
  | "next"
  | "restore"
  | "dismiss"
  | "captions"
  | { type: "sync"; time: number; paused: boolean; ended?: boolean };

export const channelName = "linky-mini-player";
