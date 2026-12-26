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
    partTarget?: number; drm?: string[]; error?: string;
  }[];
  findings: Finding[];
  notes: string[];
};

/** The media playlists that a master playlist lists. Empty for a media playlist. */
export function links(playlist: Playlist): Link[];

/** Checks a playlist and, if it is a master playlist, the given playlists that it lists. */
export function check(playlists: Playlist[], options?: { profile?: "none" | "apple"; now?: number }): Report;

export type Comparison = {
  reference: string;
  /** How many media playlists could be compared. */
  playlists: number;
  differences: {
    change: "ADDED" | "REMOVED" | "CHANGED";
    area: "stream" | "quality" | "audio" | "subtitles" | "captions" | "video";
    /** The qualities or languages that it is about. Empty for the whole stream. */
    where: string[];
    /** Whether these are all that could be compared. */
    everywhere: boolean;
    /** The property that changed. Missing when a quality or language was added or removed. */
    what?: string;
    before?: string;
    after?: string;
    /** What it means for players and viewers. */
    effect?: string;
  }[];
  /** Checks that found something more often in one of them, and how often. */
  mistakes: { severity: "ERROR" | "WARNING" | "INFO"; code: string; before: number; after: number; message: string }[];
  notes: string[];
};

/**
 * Says what is different in a stream that should be like another one. Each list starts with the master playlist. Qualities and
 * languages are matched by what they are, not by their address.
 */
export function compare(reference: Playlist[], stream: Playlist[], options?: { profile?: "none" | "apple"; now?: number }): Comparison;

export type PlayerReport = {
  /** As in {@code --players}, such as "tizen". */
  id: string;
  name: string;
  /** Which release the documentation is about, such as "1.7", or for a TV from which to which. Missing for Apple and Google Cast. */
  version?: string;
  /** The oldest model year that was asked for. */
  modelYear?: number;
  plays: "YES" | "PARTLY" | "MAYBE" | "NO";
  /** The first release of the TV's system that plays it, and its year. Missing when all do, or when it isn't a TV. */
  since?: string;
  year?: number;
  /** The most important one first. */
  points: {
    /** NOT_PLAYED: a part of the stream. NEWER: needs a newer TV. DEPENDS: on the browser or device. APP: the app has to do something. */
    kind: "NOT_PLAYED" | "NEWER" | "DEPENDS" | "APP" | "IGNORED" | "NOT_DOCUMENTED";
    text: string;
  }[];
  /** The addresses of the documentation. */
  sources: string[];
};

/**
 * Says where a stream plays, by what the makers of the players write about them. The first playlist is the one to play, the others are
 * those it lists.
 * @param names such as "hls.js,apple,tizen:2019". Without it, all players
 * @returns null when there is nothing to play. Throws an error when a player isn't known.
 */
export function players(playlists: Playlist[], names?: string | null): PlayerReport[] | null;

/** The players that {@link players} knows. A TV has the first and the last model year that its documentation is about. */
export function knownPlayers(): { id: string; name: string; version?: string; oldest?: number; newest?: number }[];

/** What one answer of a live playlist brought. */
export type Step = {
  /** False when the playlist couldn't be loaded, or when the answer is something else. */
  ok: boolean;
  /** Whether more is to come. If so, load it again after {@link wait} milliseconds. */
  live: boolean;
  /** EXT-X-ENDLIST appeared. */
  ended: boolean;
  changed: boolean;
  wait: number;
  /** In seconds. */
  targetDuration?: number;
  /** The media sequence number of the first segment. */
  first?: number;
  /** New media since the first load, in seconds and in segments. */
  newSeconds: number;
  newSegments: number;
  /** Seconds between two updates, on average. Missing before the second one. */
  averageUpdate?: number;
  /** The segments that weren't there before. The date is EXT-X-PROGRAM-DATE-TIME, in milliseconds since 1970. */
  segments: { sequence: number; seconds: number; uri: string; discontinuity: boolean; gap: boolean; date?: number }[];
  /** Only those that are new with this answer. */
  findings: Finding[];
};

/**
 * Follows all playlists of one live stream. Call {@code load} with each answer, and with the time in milliseconds when it
 * arrived. The name of a playlist, such as "1080p", is used in findings about another one.
 */
export function watch(): { load(playlist: Playlist & { name?: string }, now: number): Step };

/** How a stream plays on one connection. Times are in seconds after pressing play. */
export type Playback = {
  network: string;
  /** The first picture. Missing when nothing ever arrived. */
  startup?: number;
  stalls: { at: number; seconds: number }[];
  /** All stalls together, without the start. */
  stalled: number;
  /** How much of the stream was played, and its average bitrate. */
  seconds: number;
  kbps: number;
  /** How often the quality changed. */
  switches: number;
  watched: { quality: string; seconds: number }[];
  /** Loaded and thrown away, because the player gave up on a segment. */
  wastedKb: number;
  /** Each segment in the order of loading: from when to when, and {@code at} which second of the stream it is. */
  loads: { quality: string; from: number; to: number; at: number; seconds: number; bytes: number; abandoned: boolean }[];
  /** False when the connection was too slow to get to the end. */
  finished: boolean;
  /** Only for connections that don't change. */
  findings: Finding[];
};

export type Connection = {
  name: string;
  /** Seconds between a request and the first byte of the answer. */
  latency: number;
  /** After the last one comes the first one again. */
  spans: { seconds: number; kbps: number }[];
};

export type Simulation = {
  /** From the lowest to the highest. {@code averageKbps} is what the segments really need. */
  qualities: { name: string; kbps: number; averageKbps: number }[];
  /** The quality that the player starts with. */
  first?: string;
  /** How much of the stream is played. At most the first three minutes. */
  seconds: number;
  /** Segments without a known size. Until it is given, the simulation takes it from the declared bandwidth. */
  unknown: string[];
  notes: string[];
  /** @param connection such as "4g", "5mbps/100ms" or "5mbps*30s+0*10s" */
  play(connection: string | Connection): Playback;
};

/**
 * Plays a stream with a model of a player. The first playlist is the one to play, the others are those it lists.
 * @param sizes bytes by the address of a segment
 */
export function simulate(playlists: Playlist[], sizes: Record<string, number>): Simulation;

/** What these connections are, separated by commas. Without a text, all that have a name. */
export function connections(text?: string): Connection[];

export type Change = {
  /** The findings that it corrects. */
  codes: string[];
  /** The line in the given playlist. Missing when the line is new. */
  line?: number;
  /** The line in the corrected playlist. Missing when the line was removed. */
  newLine?: number;
  before?: string;
  after?: string;
};

/** Corrects mistakes that have only one sensible correction. Returns the playlists that changed. */
export function fix(playlists: Playlist[]): { url: string; text: string; changes: Change[] }[];

export type DrmData = {
  /** "Widevine", for example, or the SystemID of a system without a known name. */
  system: string;
  systemId: string;
  format: string;
  keyIds: string[];
  /** "cenc" or "cbcs", for example. Missing when the data doesn't say it. */
  scheme?: string;
  provider?: string;
  contentId?: string;
  licenseUrl?: string;
};

export type Inspection = {
  keys: {
    line: number; tag: string; method?: string; scheme?: string; system?: string; keyFormat: string; uri?: string; keyId?: string;
    data?: DrmData; problem?: string;
  }[];
  /** pssh boxes and PlayReady Objects outside of a playlist. */
  drm: DrmData[];
  /** The audio and video in the file. */
  tracks: { type: "audio" | "video"; format: string; scheme?: string; keyId?: string; pattern?: string; encrypted?: boolean }[];
  /** What doesn't fit together. */
  findings: Finding[];
  /** Why the text or the file can't be read. */
  problem?: string;
};

/**
 * Says what is in DRM data, and whether it fits together.
 * @param text a playlist, key tags from one, or a pssh box or PlayReady Object in Base64
 * @param file an fMP4 initialization section or an MPEG-TS segment
 */
export function drm(text: string, file?: Int8Array | null): Inspection;

export function version(): string;
