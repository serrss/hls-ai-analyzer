# Checks

Every finding has a stable `code`. This list is generated from the source; messages are abbreviated (`…` marks text filled in at run time).

118 checks in total.

## Playlist rules (every playlist)

| Code | Severity | Reference | Message |
|---|---|---|---|
| `ATTRIBUTE_LIST_MALFORMED` | ERROR | RFC 8216 §4.2 | `<tag>`: a malformed attribute list (missing value, bad name, duplicate attribute, unterminated quote). |
| `ATTRIBUTE_NOT_QUOTED` | ERROR | RFC 8216 §4.2 | `<tag>`: `<attribute>` must be a quoted-string (URI, CODECS, GROUP-ID, NAME, …). |
| `ATTRIBUTE_QUOTED` | ERROR | RFC 8216 §4.2 | `<tag>`: `<attribute>` is an enumerated-string and must not be quoted (METHOD, TYPE, DEFAULT, …). |
| `AVERAGE_BANDWIDTH_ABOVE_PEAK` | WARNING | RFC 8216 §4.3.4.2 | AVERAGE-BANDWIDTH ( … ) is higher than the peak BANDWIDTH ( |
| `AVERAGE_BANDWIDTH_INVALID` | ERROR | RFC 8216 §4.3.4.2 | AVERAGE-BANDWIDTH must be a decimal integer. |
| `BANDWIDTH_INVALID` | ERROR | RFC 8216 §4.3.4.2 | BANDWIDTH must be a decimal integer (bits per second). |
| `BANDWIDTH_MISSING` | ERROR | RFC 8216 §4.3.4.2 | EXT-X-STREAM-INF requires BANDWIDTH. |
| `BOM` | ERROR |  |  |
| `BYTERANGE_INVALID` | ERROR | RFC 8216 §4.3.2.2 | EXT-X-BYTERANGE must be <n>[@<o>]. |
| `BYTERANGE_MISSING_OFFSET` | ERROR | RFC 8216 §4.3.2.2 | EXT-X-BYTERANGE has no offset, but the previous segment  … is not a sub-range of the same resource. |
| `CLOSED_CAPTIONS_NONE_INCONSISTENT` | ERROR |  |  |
| `CODECS_MISSING` | WARNING | RFC 8216 §4.3.4.2 | EXT-X-STREAM-INF should include CODECS so players can skip  … variants they cannot decode. |
| `CONTROL_CHARACTERS` | ERROR |  |  |
| `DATERANGE_END_BEFORE_START` | ERROR | RFC 8216 §4.3.2.7 | END-DATE is before START-DATE. |
| `DATERANGE_END_ON_NEXT_WITHOUT_CLASS` | ERROR | RFC 8216 §4.3.2.7 | END-ON-NEXT=YES requires a CLASS attribute. |
| `DATERANGE_INVALID_DURATION` | ERROR | RFC 8216 §4.3.2.7 | DURATION must be a non-negative decimal number. |
| `DATERANGE_MISSING_ID` | ERROR | RFC 8216 §4.3.2.7 | EXT-X-DATERANGE requires ID. |
| `DATERANGE_MISSING_START_DATE` | ERROR | RFC 8216 §4.3.2.7 | EXT-X-DATERANGE requires START-DATE. |
| `DATERANGE_WITHOUT_PROGRAM_DATE_TIME` | ERROR | RFC 8216 §4.3.2.7 | A playlist with EXT-X-DATERANGE must also  … contain at least one EXT-X-PROGRAM-DATE-TIME. |
| `DISCONTINUITY_SEQUENCE_DUPLICATE` | ERROR | RFC 8216 §4.3.3.3 | EXT-X-DISCONTINUITY-SEQUENCE appears more than once. |
| `DISCONTINUITY_SEQUENCE_INVALID` | ERROR | RFC 8216 §4.3.3.3 | EXT-X-DISCONTINUITY-SEQUENCE must be a decimal  … integer. |
| `DISCONTINUITY_SEQUENCE_MISPLACED` | ERROR | RFC 8216 §4.3.3.3 | EXT-X-DISCONTINUITY-SEQUENCE must appear before  … the first segment and before any EXT-X-DISCONTINUITY. |
| `ENDLIST_DUPLICATE` | WARNING | RFC 8216 §4.3.3.4 | EXT-X-ENDLIST appears more than once. … EXT-X-ENDLIST |
| `EXTINF_EXCEEDS_TARGET` | ERROR | RFC 8216 §4.3.3.1 | … segment(s) are longer than EXT-X-TARGETDURATION … once rounded (first: …s at line …, longest: …s).  … Each EXTINF, rounded to the neare… |
| `EXTINF_INVALID` | ERROR | RFC 8216 §4.3.2.1 | EXTINF duration ' … ' is not a decimal number of seconds. |
| `EXTINF_MISSING` | ERROR | RFC 8216 §4.3.2.1 | Segment  …  has no EXTINF tag. |
| `EXTINF_WITHOUT_URI` | ERROR | RFC 8216 §4.3.2.1 | EXTINF is not followed by a segment URI. |
| `FRAME_RATE_INVALID` | ERROR | RFC 8216 §4.3.4.2 | FRAME-RATE must be a decimal number. |
| `GROUP_NOT_FOUND` | ERROR | RFC 8216 §4.3.4.2 | =" … " does not match the GROUP-ID of any  |
| `HDCP_LEVEL_INVALID` | ERROR | RFC 8216 §4.3.4.2 | HDCP-LEVEL must be TYPE-0 or NONE. |
| `IFRAME_BANDWIDTH_MISSING` | ERROR | RFC 8216 §4.3.4.3 | EXT-X-I-FRAME-STREAM-INF requires BANDWIDTH. |
| `IFRAME_URI_MISSING` | ERROR | RFC 8216 §4.3.4.3 | EXT-X-I-FRAME-STREAM-INF requires URI. |
| `INVALID_URI` | ERROR | RFC 8216 §4.1 | Not a valid URI (characters such as spaces must be percent-encoded). |
| `KEY_INVALID_IV` | ERROR |  | IV must be a 128-bit hexadecimal-sequence (0x + 32 hex digits). |
| `KEY_INVALID_METHOD` | ERROR |  |  METHOD must be NONE, AES-128 or SAMPLE-AES, got ' … '. |
| `KEY_MISSING_METHOD` | ERROR |  |  requires METHOD. |
| `KEY_MISSING_URI` | ERROR |  |  with METHOD  …  requires URI. |
| `KEY_NONE_WITH_ATTRIBUTES` | ERROR |  | When METHOD is NONE, no other attributes may be present. |
| `LIVE_WINDOW_TOO_SHORT` | WARNING |  |  |
| `MAP_INVALID_BYTERANGE` | ERROR | RFC 8216 §4.3.2.5 | EXT-X-MAP BYTERANGE must be <n>[@<o>]. |
| `MAP_MISSING_URI` | ERROR | RFC 8216 §4.3.2.5 | EXT-X-MAP requires URI. |
| `MEDIA_CLOSED_CAPTIONS_WITH_URI` | ERROR | RFC 8216 §4.3.4.1 | CLOSED-CAPTIONS renditions must not have a URI. |
| `MEDIA_DEFAULT_WITHOUT_AUTOSELECT` | ERROR | RFC 8216 §4.3.4.1 | When DEFAULT=YES, AUTOSELECT (if present) must be YES. |
| `MEDIA_DUPLICATE_NAME` | ERROR |  | Rendition group  …  has  |
| `MEDIA_FORCED_NOT_SUBTITLES` | ERROR | RFC 8216 §4.3.4.1 | FORCED is only allowed when TYPE is SUBTITLES. |
| `MEDIA_INSTREAM_ID_NOT_CC` | ERROR | RFC 8216 §4.3.4.1 | INSTREAM-ID is only allowed when TYPE is CLOSED-CAPTIONS. |
| `MEDIA_INVALID_INSTREAM_ID` | ERROR | RFC 8216 §4.3.4.1 | INSTREAM-ID must be CC1-CC4 or SERVICE1-SERVICE63, got ' … '. |
| `MEDIA_INVALID_TYPE` | ERROR | RFC 8216 §4.3.4.1 | TYPE must be AUDIO, VIDEO, SUBTITLES or CLOSED-CAPTIONS, got ' … '. |
| `MEDIA_MISSING_GROUP_ID` | ERROR | RFC 8216 §4.3.4.1 | EXT-X-MEDIA requires GROUP-ID. |
| `MEDIA_MISSING_INSTREAM_ID` | ERROR | RFC 8216 §4.3.4.1 | CLOSED-CAPTIONS renditions require INSTREAM-ID. |
| `MEDIA_MISSING_NAME` | ERROR | RFC 8216 §4.3.4.1 | EXT-X-MEDIA requires NAME. |
| `MEDIA_MISSING_TYPE` | ERROR | RFC 8216 §4.3.4.1 | EXT-X-MEDIA requires TYPE. |
| `MEDIA_MULTIPLE_DEFAULTS` | ERROR |  | Rendition group  …  has  |
| `MEDIA_SEQUENCE_AFTER_SEGMENT` | ERROR | RFC 8216 §4.3.3.2 | EXT-X-MEDIA-SEQUENCE must appear before the first  … segment. |
| `MEDIA_SEQUENCE_DUPLICATE` | ERROR | RFC 8216 §4.3.3.2 | EXT-X-MEDIA-SEQUENCE appears more than once. |
| `MEDIA_SEQUENCE_INVALID` | ERROR | RFC 8216 §4.3.3.2 | EXT-X-MEDIA-SEQUENCE must be a decimal integer. |
| `MEDIA_SUBTITLES_WITHOUT_URI` | ERROR | RFC 8216 §4.3.4.1 | SUBTITLES renditions require URI. |
| `MISSING_EXTM3U` | ERROR | RFC 8216 §4.3.1.1 | The first line must be #EXTM3U. |
| `MIXED_PLAYLIST` | ERROR | RFC 8216 §4.3.3, §4.3.4 | Playlist contains both master playlist tags (variants, renditions) and media playlist tags  … (segments, target duration). A playlist mus… |
| `NOT_A_PLAYLIST` | ERROR | RFC 8216 §4 | No master or media playlist tags and no segment URIs were found. |
| `NO_SEGMENTS` | WARNING | RFC 8216 §4.3.2 | Media playlist contains no segments. |
| `NO_VARIANTS` | WARNING | RFC 8216 §4.3.4.2 | Master playlist has no EXT-X-STREAM-INF variants. |
| `PLAYLIST_TYPE_DUPLICATE` | ERROR | RFC 8216 §4.3.3.5 | EXT-X-PLAYLIST-TYPE appears more than once. |
| `PLAYLIST_TYPE_INVALID` | ERROR | RFC 8216 §4.3.3.5 | EXT-X-PLAYLIST-TYPE must be EVENT or VOD, got ' … '. |
| `PROGRAM_DATE_TIME_INVALID` | WARNING | RFC 8216 §4.3.2.6 | EXT-X-PROGRAM-DATE-TIME ' … ' is not an ISO 8601 date-time with a time zone. |
| `PROGRAM_ID_REMOVED` | WARNING | RFC 8216 §7 | PROGRAM-ID was removed in protocol version 6. |
| `RESOLUTION_INVALID` | ERROR | RFC 8216 §4.3.4.2 | RESOLUTION must be <width>x<height>. |
| `RESOLUTION_MISSING` | WARNING | RFC 8216 §4.3.4.2 | Video variant should include RESOLUTION. |
| `SESSION_DATA_MISSING_DATA_ID` | ERROR | RFC 8216 §4.3.4.4 | EXT-X-SESSION-DATA requires DATA-ID. |
| `SESSION_DATA_VALUE_XOR_URI` | ERROR | RFC 8216 §4.3.4.4 | EXT-X-SESSION-DATA must have exactly one of VALUE or URI. |
| `SESSION_KEY_METHOD_NONE` | ERROR |  | EXT-X-SESSION-KEY METHOD must not be NONE. |
| `START_INVALID_PRECISE` | ERROR | RFC 8216 §4.3.5.2 | PRECISE must be YES or NO. |
| `START_INVALID_TIME_OFFSET` | ERROR | RFC 8216 §4.3.5.2 | TIME-OFFSET must be a signed decimal number. |
| `START_MISSING_TIME_OFFSET` | ERROR | RFC 8216 §4.3.5.2 | EXT-X-START requires TIME-OFFSET. |
| `STRAY_URI` | ERROR | RFC 8216 §4.3.4.2 | URI line in a master playlist that does not follow EXT-X-STREAM-INF. |
| `STREAM_INF_TAGS_BEFORE_URI` | WARNING | RFC 8216 §4.3.4.2 | Other tags appear between EXT-X-STREAM-INF and its URI. |
| `STREAM_INF_WITHOUT_URI` | ERROR | RFC 8216 §4.3.4.2 | EXT-X-STREAM-INF is not followed by a URI line. |
| `TAB_CHARACTER` | INFO | RFC 8216 §4.1 | Contains tab characters (U+0009), for example as an empty EXTINF title. The RFC disallows control  … characters, but common segmenters wr… |
| `TARGETDURATION_DUPLICATE` | ERROR |  | EXT-X-TARGETDURATION appears  |
| `TARGETDURATION_INVALID` | ERROR | RFC 8216 §4.3.3.1 | EXT-X-TARGETDURATION must be a decimal integer number of  … seconds. |
| `TARGETDURATION_MISSING` | ERROR | RFC 8216 §4.3.3.1 | Media playlists must contain EXT-X-TARGETDURATION. |
| `UNKNOWN_TAG` | INFO |  | Unrecognized tag  …  ( |
| `VERSION_DUPLICATE` | ERROR |  | EXT-X-VERSION appears  |
| `VERSION_INVALID` | ERROR | RFC 8216 §4.3.1.2 | EXT-X-VERSION must be a decimal integer. |
| `VERSION_TOO_LOW` | ERROR | RFC 8216 §7 | Uses features that need EXT-X-VERSION  …  but declares  |
| `VOD_WITHOUT_ENDLIST` | WARNING |  |  |
| `WHITESPACE` | WARNING |  | Leading or trailing spaces on  |

## Across playlists

| Code | Severity | Reference | Message |
|---|---|---|---|
| `IFRAME_PLAYLIST_NOT_IFRAMES_ONLY` | ERROR | RFC 8216 §4.3.4.3 | EXT-X-I-FRAME-STREAM-INF points  … to a playlist without EXT-X-I-FRAMES-ONLY. |
| `PLAYLIST_CONTENT_TYPE` | WARNING |  | Playlist URI does not end in .m3u8 and the  … Content-Type is ' |
| `PLAYLIST_UNREACHABLE` | ERROR |  | Could not fetch  …  playlist  |
| `VARIANTS_LIVE_MISMATCH` | WARNING | RFC 8216 §4.3.4.2 |  of  …  variant playlists are live (no EXT-X-ENDLIST) while the others are not. |
| `VARIANT_DURATION_MISMATCH` | WARNING |  |  |
| `VARIANT_NOT_MEDIA_PLAYLIST` | ERROR | RFC 8216 §4.3.4.2 | The  …  URI must point  |
| `VARIANT_TARGET_DURATIONS_DIFFER` | INFO |  | Variant playlists use different  … target durations  |

## Segments (downloaded and probed)

| Code | Severity | Reference | Message |
|---|---|---|---|
| `BANDWIDTH_EXCEEDED` | WARNING |  |  |
| `BYTERANGE_IGNORED` | WARNING |  | Server ignored the Range request (returned  |
| `CODECS_MISMATCH` | WARNING | RFC 8216 §4.3.4.2 | Segment contains  …   |
| `INIT_SEGMENT_UNREACHABLE` | ERROR | RFC 8216 §4.3.2.5 | EXT-X-MAP init section returned HTTP  …  with no data |
| `PROBE_FAILED` | WARNING |  | ffprobe could not read the segment:  … . |
| `RESOLUTION_MISMATCH` | WARNING | RFC 8216 §4.3.4.2 | Variant declares RESOLUTION= … x |
| `SEGMENT_DURATION_MISMATCH` | WARNING | RFC 8216 §4.3.2.1 | EXTINF says …s but the media lasts …s. |
| `SEGMENT_EMPTY` | ERROR |  | Segment is empty (0 bytes). |
| `SEGMENT_ENCRYPTED` | INFO |  | Segments are encrypted with  |
| `SEGMENT_UNREACHABLE` | ERROR |  | Could not download segment:  … . |
| `TS_NO_PAT` | ERROR |  |  |
| `TS_PAT_NOT_FIRST` | WARNING |  | The first TS packet is PID 0x%04X…,  |
| `TS_SYNC_LOST` | ERROR | RFC 8216 §3.2 | Segment does not look like MPEG-TS: packets must be 188  … bytes, each starting with sync byte 0x47. |

## Live streams (`--watch`)

| Code | Severity | Reference | Message |
|---|---|---|---|
| `DISCONTINUITY_SEQUENCE_REGRESSED` | ERROR | RFC 8216 §4.3.3.3 | EXT-X-DISCONTINUITY-SEQUENCE went backwards from  …  to  |
| `DISCONTINUITY_SEQUENCE_WRONG` | ERROR | RFC 8216 §4.3.3.3 | EXT-X-DISCONTINUITY-SEQUENCE is  …  but  |
| `MEDIA_SEQUENCE_REGRESSED` | ERROR | RFC 8216 §6.2.2 | EXT-X-MEDIA-SEQUENCE went backwards from  …  to  |
| `PLAYLIST_RELOAD_FAILED` | WARNING |  |  of  …  reloads failed. |
| `SEGMENTS_REMOVED_FROM_END` | ERROR | RFC 8216 §6.2.2 | The playlist got shorter at the end (last sequence  …  ->  |
| `SEGMENT_CHANGED` | ERROR |  | Segment with media  … sequence  |
| `SEGMENT_REMOVED_OUT_OF_ORDER` | ERROR |  | Segment  |
| `STREAM_ENDED` | INFO |  |  |
| `STREAM_STALLED` | WARNING |  | No new segment for …s  … (more than … x the …s target duration). |
| `TARGETDURATION_CHANGED` | ERROR | RFC 8216 §6.2.2 | EXT-X-TARGETDURATION changed from  …  to  |
| `WATCH_NOT_LIVE` | INFO |  | The playlist has EXT-X-ENDLIST, so there was  … nothing to watch. |
