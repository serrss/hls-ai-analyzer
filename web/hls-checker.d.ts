export type Playlist = {
  /** Where the master playlist says it is. Without one, the playlist counts as a local file. */
  url?: string;
  /** Where it came from, when the server redirected. */
  finalUrl?: string;
  text?: string;
  /** Why there is no text, such as "HTTP 404". */
  problem?: string;
};

export type Link = { role: string; label: string; url: string };

export type Finding = {
  severity: "ERROR" | "WARNING" | "INFO";
  /** One of https://hls-ai-analyzer.com/checks */
  code: string;
  message: string;
  source?: string;
  line?: number;
  reference?: string;
  alsoIn?: string[];
};

export type Report = {
  tool: string;
  version: string;
  url: string;
  playlistType: string;
  startedAt: string;
  status: "OK" | "WARN" | "FAIL";
  counts: { errors: number; warnings: number; info: number };
  playlists: {
    role: string; uri: string; label?: string; type?: string; version?: number; targetDuration?: number; segmentCount?: number;
    totalDuration?: number; live?: boolean; playlistType?: string; variantCount?: number; renditionCount?: number;
    partTarget?: number; error?: string;
  }[];
  findings: Finding[];
  notes: string[];
};

/** The media playlists that a master playlist lists. Empty for a media playlist. */
export function links(playlist: Playlist): Link[];

/** Checks a playlist and, if it is a master playlist, the given playlists that it lists. */
export function check(playlists: Playlist[], options?: { profile?: "none" | "apple"; now?: number }): Report;

export function version(): string;
