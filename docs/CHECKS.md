# Checks

Every finding has a stable `code`, a severity and, where one applies, the RFC 8216 section it enforces. The message in a report adds the details: which tag, which value, which segment. `--explain CODE` prints the same description on the command line, and an [example](EXAMPLES.md) if the check has one.

430 checks in total.

## Playlist rules (every playlist, including Low-Latency HLS)

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `ATTRIBUTE_EMPTY` | ERROR / WARNING | RFC 8216bis §4.2 | An attribute has an empty text as its value. An error where the tag needs it, such as URI, GROUP-ID or ID, and for the name of a group. |
| `ATTRIBUTE_LIST_MALFORMED` | ERROR | RFC 8216 §4.2 | `<tag>`: a malformed attribute list (missing value, bad name, duplicate attribute, unterminated quote). |
| `ATTRIBUTE_MISSPELLED` | WARNING | RFC 8216 §4.2 | A tag has an attribute that the specification doesn't know, but one with almost the same name is missing. Players ignore what they don't know, so it has no effect. |
| `ATTRIBUTE_NOT_QUOTED` | ERROR | RFC 8216 §4.2 | An attribute that must be a quoted string, such as URI, CODECS, GROUP-ID or NAME, has no quotes. |
| `ATTRIBUTE_QUOTED` | ERROR | RFC 8216 §4.2 | An attribute with a fixed set of values, such as METHOD, TYPE or DEFAULT, must not be in quotes. |
| `ATTRIBUTE_UNKNOWN` | INFO | RFC 8216 §6.3.1 | A tag has an attribute that the specification doesn't know. Players ignore it. Names that start with X- are for your own attributes and not reported. |
| `AVERAGE_BANDWIDTH_ABOVE_PEAK` | WARNING | RFC 8216 §4.3.4.2 | AVERAGE-BANDWIDTH is higher than BANDWIDTH, which is the peak. |
| `AVERAGE_BANDWIDTH_INVALID` | ERROR | RFC 8216 §4.3.4.2 | AVERAGE-BANDWIDTH must be a decimal integer. |
| `BANDWIDTH_INVALID` | ERROR | RFC 8216 §4.3.4.2 | BANDWIDTH must be a decimal integer (bits per second). |
| `BANDWIDTH_MISSING` | ERROR | RFC 8216 §4.3.4.2 | EXT-X-STREAM-INF requires BANDWIDTH. |
| `BOM` | ERROR | RFC 8216 §4.1 | Playlist starts with a byte order mark; playlists must not contain one. |
| `BYTERANGE_INVALID` | ERROR | RFC 8216 §4.3.2.2 | EXT-X-BYTERANGE must be `<n>[@<o>]`. |
| `BYTERANGE_MISSING` | WARNING | RFC 8216 §4.3.2.2 | A segment is all of a file, and the one next to it is only a part of the same file. |
| `BYTERANGE_MISSING_OFFSET` | ERROR | RFC 8216 §4.3.2.2 | EXT-X-BYTERANGE has no offset, but the previous segment is not a sub-range of the same resource. |
| `BYTERANGE_OVERLAP` | WARNING | RFC 8216 §4.3.2.2 | A byte range starts before the end of the one before it in the same file, so some media plays twice or a length is wrong. |
| `BYTERANGE_WITHOUT_URI` | WARNING | RFC 8216 §4.3.2.2 | No segment follows the last EXT-X-BYTERANGE, so it applies to nothing. It belongs before the URI of its segment. |
| `CHANNELS_INVALID` | ERROR | RFC 8216bis, EXT-X-MEDIA | CHANNELS must begin with the number of channels: "6" for 5.1 sound, not "5.1". Only sound can have it. |
| `CHARACTERISTIC_UNKNOWN` | WARNING | RFC 8216bis, EXT-X-MEDIA | CHARACTERISTICS has a name for accessibility that players don't know, usually a typing mistake. The people who need the rendition don't get it. |
| `CLOSED_CAPTIONS_NONE_INCONSISTENT` | ERROR | RFC 8216 §4.3.4.2 | CLOSED-CAPTIONS=NONE is used on some variants but not all. |
| `CODECS_MISSING` | WARNING | RFC 8216 §4.3.4.2 | EXT-X-STREAM-INF should include CODECS so players can skip variants they cannot decode. |
| `CONTROL_CHARACTERS` | ERROR | RFC 8216 §4.1 | Control characters (other than CR/LF and TAB) are not allowed in playlists. |
| `DATERANGE_CONFLICTING_ATTRIBUTE` | ERROR | RFC 8216 §4.3.2.7 | Two EXT-X-DATERANGE tags with the same ID have different values for the same attribute. They describe one date range, so its values must not change. |
| `DATERANGE_END_BEFORE_START` | ERROR | RFC 8216 §4.3.2.7 | END-DATE is before START-DATE. |
| `DATERANGE_END_MISMATCH` | ERROR | RFC 8216 §4.3.2.7 | END-DATE is not START-DATE plus DURATION. |
| `DATERANGE_END_ON_NEXT_WITHOUT_CLASS` | ERROR | RFC 8216 §4.3.2.7 | END-ON-NEXT=YES requires a CLASS attribute. |
| `DATERANGE_END_ON_NEXT_WITH_END` | ERROR | RFC 8216 §4.3.2.7 | END-ON-NEXT=YES together with DURATION or END-DATE. The range already ends where the next one starts. |
| `DATERANGE_INVALID_CUE` | ERROR / WARNING | RFC 8216bis, EXT-X-DATERANGE | CUE contains both PRE and POST, is not a quoted string, or contains a trigger other than PRE, POST and ONCE (a warning: players ignore it). |
| `DATERANGE_INVALID_DATE` | WARNING | RFC 8216 §4.3.2.7 | START-DATE or END-DATE is not an ISO 8601 date-time with a time zone. |
| `DATERANGE_INVALID_DURATION` | ERROR | RFC 8216 §4.3.2.7 | DURATION or PLANNED-DURATION is not a non-negative decimal number. |
| `DATERANGE_INVALID_END_ON_NEXT` | ERROR | RFC 8216 §4.3.2.7 | END-ON-NEXT may only be YES. |
| `DATERANGE_MISSING_ID` | ERROR | RFC 8216 §4.3.2.7 | EXT-X-DATERANGE requires ID. |
| `DATERANGE_MISSING_START_DATE` | ERROR | RFC 8216 §4.3.2.7 | EXT-X-DATERANGE requires START-DATE, unless an earlier tag with the same ID has it. |
| `DATERANGE_WITHOUT_PROGRAM_DATE_TIME` | ERROR | RFC 8216 §4.3.2.7 | A playlist with EXT-X-DATERANGE must also contain at least one EXT-X-PROGRAM-DATE-TIME. |
| `DEFINE_DUPLICATE` | ERROR | RFC 8216bis, EXT-X-DEFINE | Two EXT-X-DEFINE tags define the same variable. Players must refuse the playlist. |
| `DEPRECATED_TAG` | WARNING, INFO | RFC 8216 §7 | The tag was removed in protocol version 7 and clients ignore it. WARNING when the playlist declares version 7 or later, else INFO. |
| `DISCONTINUITY_SEQUENCE_DUPLICATE` | ERROR | RFC 8216 §4.3.3.3 | EXT-X-DISCONTINUITY-SEQUENCE appears more than once. |
| `DISCONTINUITY_SEQUENCE_INVALID` | ERROR | RFC 8216 §4.3.3.3 | EXT-X-DISCONTINUITY-SEQUENCE must be a decimal integer. |
| `DISCONTINUITY_SEQUENCE_MISPLACED` | ERROR | RFC 8216 §4.3.3.3 | EXT-X-DISCONTINUITY-SEQUENCE must appear before the first segment and before any EXT-X-DISCONTINUITY. |
| `ENDLIST_DUPLICATE` | WARNING | RFC 8216 §4.3.3.4 | EXT-X-ENDLIST appears more than once. |
| `EXTINF_EXCEEDS_TARGET` | ERROR | RFC 8216 §4.3.3.1 | A segment is longer than EXT-X-TARGETDURATION. Each EXTINF, rounded to the nearest integer, must be at most the target duration. |
| `EXTINF_INVALID` | ERROR | RFC 8216 §4.3.2.1 | The EXTINF duration is not a decimal number of seconds. |
| `EXTINF_MISSING` | ERROR | RFC 8216 §4.3.2.1 | A segment has no EXTINF tag. |
| `EXTINF_WITHOUT_URI` | ERROR | RFC 8216 §4.3.2.1 | EXTINF is not followed by a segment URI. |
| `FRAME_RATE_INVALID` | ERROR | RFC 8216 §4.3.4.2 | FRAME-RATE must be a decimal number. |
| `GROUP_NOT_FOUND` | ERROR | RFC 8216 §4.3.4.2 | AUDIO/VIDEO/SUBTITLES/CLOSED-CAPTIONS refers to a GROUP-ID no EXT-X-MEDIA of that TYPE has. |
| `HDCP_LEVEL_INVALID` | ERROR | RFC 8216 §4.3.4.2 | HDCP-LEVEL must be TYPE-0 or NONE (TYPE-1 from RFC 8216bis is also accepted). |
| `IFRAME_BANDWIDTH_MISSING` | ERROR | RFC 8216 §4.3.4.3 | EXT-X-I-FRAME-STREAM-INF requires BANDWIDTH. |
| `IFRAME_URI_MISSING` | ERROR | RFC 8216 §4.3.4.3 | EXT-X-I-FRAME-STREAM-INF requires URI. |
| `INVALID_URI` | ERROR | RFC 8216 §4.1 | Not a valid URI (characters such as spaces must be percent-encoded). |
| `KEY_INVALID_IV` | ERROR | RFC 8216 §4.3.2.4 | IV must be a 128-bit hexadecimal-sequence (0x + 32 hex digits). |
| `KEY_INVALID_METHOD` | ERROR | RFC 8216 §4.3.2.4 | METHOD must be NONE, AES-128 or SAMPLE-AES, or SAMPLE-AES-CTR or AES-256-GCM from RFC 8216bis. |
| `KEY_IV_NOT_ALLOWED` | ERROR | RFC 8216bis, EXT-X-KEY | EXT-X-KEY / EXT-X-SESSION-KEY with METHOD SAMPLE-AES-CTR or AES-256-GCM must not have an IV attribute. |
| `KEY_MISSING_METHOD` | ERROR | RFC 8216 §4.3.2.4 | EXT-X-KEY / EXT-X-SESSION-KEY requires METHOD. |
| `KEY_MISSING_URI` | ERROR | RFC 8216 §4.3.2.4 | EXT-X-KEY with METHOD AES-128 or SAMPLE-AES requires URI. |
| `KEY_NONE_WITH_ATTRIBUTES` | ERROR | RFC 8216 §4.3.2.4 | When METHOD is NONE, no other attributes may be present. |
| `LIVE_WINDOW_TOO_SHORT` | WARNING | RFC 8216 §6.2.2 | A live playlist holds less than 3 x the target duration of media; servers must not shrink it below that. |
| `LL_BLOCKING_RELOAD_MISSING` | WARNING | RFC 8216bis, EXT-X-SERVER-CONTROL | A Low-Latency playlist doesn't set CAN-BLOCK-RELOAD=YES, so clients can't use blocking playlist reloads. |
| `LL_CAN_SKIP_DATERANGES_WITHOUT_SKIP` | WARNING | RFC 8216bis, EXT-X-SERVER-CONTROL | CAN-SKIP-DATERANGES only means something together with CAN-SKIP-UNTIL. |
| `LL_CAN_SKIP_UNTIL_TOO_SMALL` | ERROR | RFC 8216bis, EXT-X-SERVER-CONTROL | CAN-SKIP-UNTIL must be at least 6 x the target duration. |
| `LL_HOLD_BACK_TOO_LONG` | WARNING | RFC 8216bis, EXT-X-SERVER-CONTROL | HOLD-BACK or PART-HOLD-BACK is longer than the live playlist, for example because it is in milliseconds. |
| `LL_HOLD_BACK_TOO_SMALL` | ERROR | RFC 8216bis, EXT-X-SERVER-CONTROL | HOLD-BACK must be at least 3 x the target duration. |
| `LL_PARTS_DURATION_MISMATCH` | WARNING | RFC 8216bis, EXT-X-PART | The partial segments of a segment don't add up to its EXTINF duration. |
| `LL_PARTS_OUT_OF_ORDER` | WARNING | RFC 8216bis, EXT-X-PART | The partial segments of a segment are in another order than their numbers or their byte ranges. Only names that differ in one number, without a gap, are compared. |
| `LL_PART_EXCEEDS_TARGET` | ERROR | RFC 8216bis, EXT-X-PART | A partial segment is longer than PART-TARGET. |
| `LL_PART_HOLD_BACK_LOW` | WARNING | RFC 8216bis, EXT-X-SERVER-CONTROL | PART-HOLD-BACK should be at least 3 x PART-TARGET. |
| `LL_PART_HOLD_BACK_MISSING` | ERROR | RFC 8216bis, EXT-X-SERVER-CONTROL | EXT-X-SERVER-CONTROL must include PART-HOLD-BACK when the playlist has EXT-X-PART-INF. |
| `LL_PART_HOLD_BACK_TOO_SMALL` | ERROR | RFC 8216bis, EXT-X-SERVER-CONTROL | PART-HOLD-BACK must be at least 2 x PART-TARGET. |
| `LL_PART_INF_DUPLICATE` | ERROR | RFC 8216bis, EXT-X-PART-INF | EXT-X-PART-INF appears more than once. |
| `LL_PART_INF_MISSING` | ERROR | RFC 8216bis, EXT-X-PART-INF | The playlist has EXT-X-PART tags but no EXT-X-PART-INF, which must declare PART-TARGET. |
| `LL_PART_INVALID_ATTRIBUTE` | ERROR | RFC 8216bis, EXT-X-PART | INDEPENDENT and GAP on EXT-X-PART may only be YES. |
| `LL_PART_INVALID_BYTERANGE` | ERROR | RFC 8216bis, EXT-X-PART | EXT-X-PART BYTERANGE must be `<n>[@<o>]`. |
| `LL_PART_INVALID_DURATION` | ERROR | RFC 8216bis, EXT-X-PART | EXT-X-PART requires DURATION, a decimal number of seconds. |
| `LL_PART_MISSING_URI` | ERROR | RFC 8216bis, EXT-X-PART | EXT-X-PART requires URI. |
| `LL_PART_TARGET_INVALID` | ERROR | RFC 8216bis, EXT-X-PART-INF | EXT-X-PART-INF requires PART-TARGET, a decimal number of seconds. |
| `LL_PART_TARGET_TOO_LARGE` | WARNING | RFC 8216bis, EXT-X-PART-INF | PART-TARGET is not shorter than EXT-X-TARGETDURATION. |
| `LL_PART_TOO_SHORT` | WARNING | RFC 8216bis, EXT-X-PART | A partial segment is shorter than 85% of PART-TARGET, or has no duration at all. The last one of its parent may be short, and so may one with INDEPENDENT=YES, a gap and the one before a gap. |
| `LL_PRELOAD_HINT_DUPLICATE` | WARNING | RFC 8216bis, EXT-X-PRELOAD-HINT | The playlist has more than one EXT-X-PRELOAD-HINT of the same TYPE, or for a key of the same KEYFORMAT. |
| `LL_PRELOAD_HINT_INVALID_BYTERANGE` | ERROR / WARNING | RFC 8216bis, EXT-X-PRELOAD-HINT | BYTERANGE-START and BYTERANGE-LENGTH on EXT-X-PRELOAD-HINT must be decimal integers. A warning when the hinted part starts inside the last part of the same file, or far behind it. |
| `LL_PRELOAD_HINT_INVALID_DATE` | WARNING | RFC 8216bis, June 2026 preview, EXT-X-PRELOAD-HINT | DATE-OF-FIRST-USE on EXT-X-PRELOAD-HINT is not an ISO 8601 date-time with a time zone. |
| `LL_PRELOAD_HINT_INVALID_KEY` | ERROR | RFC 8216bis, June 2026 preview, EXT-X-PRELOAD-HINT | A hint for a key (TYPE=KEY) has no METHOD or one that needs no key, or another hint has METHOD, KEYFORMAT or KEYFORMATVERSIONS. |
| `LL_PRELOAD_HINT_INVALID_TYPE` | ERROR | RFC 8216bis, EXT-X-PRELOAD-HINT | TYPE on EXT-X-PRELOAD-HINT must be PART, MAP or KEY. |
| `LL_PRELOAD_HINT_MISSING_URI` | ERROR | RFC 8216bis, EXT-X-PRELOAD-HINT | EXT-X-PRELOAD-HINT requires URI. |
| `LL_PROGRAM_DATE_TIME_MISSING` | WARNING | RFC 8216bis, Appendix B.1 | A Low-Latency playlist has no EXT-X-PROGRAM-DATE-TIME. The profile for low latency asks for it in every media playlist, and players that check the profile play with the normal delay. |
| `LL_RENDITION_REPORT_INVALID` | ERROR | RFC 8216bis, EXT-X-RENDITION-REPORT | LAST-MSN and LAST-PART on EXT-X-RENDITION-REPORT must be decimal integers. |
| `LL_RENDITION_REPORT_MISSING_URI` | ERROR | RFC 8216bis, EXT-X-RENDITION-REPORT | EXT-X-RENDITION-REPORT requires URI. |
| `LL_SERVER_CONTROL_DUPLICATE` | ERROR | RFC 8216bis, EXT-X-SERVER-CONTROL | EXT-X-SERVER-CONTROL appears more than once. |
| `LL_SERVER_CONTROL_INVALID` | ERROR / WARNING | RFC 8216bis, EXT-X-SERVER-CONTROL | An EXT-X-SERVER-CONTROL attribute has an invalid value: CAN-BLOCK-RELOAD and CAN-SKIP-DATERANGES may only be YES, and the others must be non-negative numbers of seconds. A warning when it has no attribute at all. |
| `LL_SERVER_CONTROL_MISSING` | WARNING | RFC 8216bis, EXT-X-SERVER-CONTROL | A Low-Latency playlist has no EXT-X-SERVER-CONTROL; clients need CAN-BLOCK-RELOAD=YES and PART-HOLD-BACK to play it at low latency. |
| `LL_SKIP_DUPLICATE` | ERROR | RFC 8216bis, EXT-X-SKIP | EXT-X-SKIP appears more than once. |
| `LL_SKIP_INVALID` | ERROR | RFC 8216bis, EXT-X-SKIP | EXT-X-SKIP requires SKIPPED-SEGMENTS, a decimal integer. |
| `LL_SKIP_MISPLACED` | WARNING | RFC 8216bis, EXT-X-SKIP | EXT-X-SKIP should come before the first segment, in place of the segments it skips. |
| `LL_SKIP_WITHIN_BOUNDARY` | ERROR | RFC 8216bis §6.2.5.1 | A playlist delta update leaves out segments that are closer to the end than CAN-SKIP-UNTIL. Players may not have them yet, so they must stay in the playlist. |
| `LL_SKIP_WITHOUT_CAN_SKIP` | WARNING | RFC 8216bis, EXT-X-SKIP | EXT-X-SKIP is used, but EXT-X-SERVER-CONTROL doesn't advertise CAN-SKIP-UNTIL. |
| `MAP_INVALID_BYTERANGE` | ERROR | RFC 8216 §4.3.2.5 | EXT-X-MAP BYTERANGE must be `<n>[@<o>]`. |
| `MAP_MISSING` | WARNING | RFC 8216 §3.3 | The segments have names of fragmented MP4, such as .m4s, but no EXT-X-MAP applies to them. Players can't decode them without the init section. |
| `MAP_MISSING_URI` | ERROR | RFC 8216 §4.3.2.5 | EXT-X-MAP requires URI. |
| `MEDIA_CLOSED_CAPTIONS_WITH_URI` | ERROR | RFC 8216 §4.3.4.1 | CLOSED-CAPTIONS renditions must not have a URI. |
| `MEDIA_DEFAULT_WITHOUT_AUTOSELECT` | ERROR | RFC 8216 §4.3.4.1 | When DEFAULT=YES, AUTOSELECT (if present) must be YES. |
| `MEDIA_DUPLICATE_NAME` | ERROR | RFC 8216 §4.3.4.1.1 | Two members of a rendition group have the same NAME. |
| `MEDIA_FORCED_NOT_SUBTITLES` | ERROR | RFC 8216 §4.3.4.1 | FORCED is only allowed when TYPE is SUBTITLES. |
| `MEDIA_INSTREAM_ID_NOT_CC` | ERROR | RFC 8216 §4.3.4.1 | INSTREAM-ID is only allowed when TYPE is CLOSED-CAPTIONS, or from EXT-X-VERSION 13 on. |
| `MEDIA_INVALID_AUTOSELECT` | ERROR | RFC 8216 §4.3.4.1 | AUTOSELECT must be YES or NO. |
| `MEDIA_INVALID_DEFAULT` | ERROR | RFC 8216 §4.3.4.1 | DEFAULT must be YES or NO. |
| `MEDIA_INVALID_FORCED` | ERROR | RFC 8216 §4.3.4.1 | FORCED must be YES or NO. |
| `MEDIA_INVALID_INSTREAM_ID` | ERROR | RFC 8216 §4.3.4.1 | INSTREAM-ID must be CC1 to CC4 or SERVICE1 to SERVICE63. |
| `MEDIA_INVALID_TYPE` | ERROR | RFC 8216 §4.3.4.1 | TYPE must be AUDIO, VIDEO, SUBTITLES or CLOSED-CAPTIONS. |
| `MEDIA_MISSING_GROUP_ID` | ERROR | RFC 8216 §4.3.4.1 | EXT-X-MEDIA requires GROUP-ID. |
| `MEDIA_MISSING_INSTREAM_ID` | ERROR | RFC 8216 §4.3.4.1 | CLOSED-CAPTIONS renditions require INSTREAM-ID. |
| `MEDIA_MISSING_NAME` | ERROR | RFC 8216 §4.3.4.1 | EXT-X-MEDIA requires NAME. |
| `MEDIA_MISSING_TYPE` | ERROR | RFC 8216 §4.3.4.1 | EXT-X-MEDIA requires TYPE. |
| `MEDIA_MULTIPLE_DEFAULTS` | ERROR | RFC 8216 §4.3.4.1.1 | More than one member of a rendition group has DEFAULT=YES. |
| `MEDIA_SEQUENCE_AFTER_SEGMENT` | ERROR | RFC 8216 §4.3.3.2 | EXT-X-MEDIA-SEQUENCE must appear before the first segment. |
| `MEDIA_SEQUENCE_DUPLICATE` | ERROR | RFC 8216 §4.3.3.2 | EXT-X-MEDIA-SEQUENCE appears more than once. |
| `MEDIA_SEQUENCE_INVALID` | ERROR | RFC 8216 §4.3.3.2 | EXT-X-MEDIA-SEQUENCE must be a decimal integer. |
| `MEDIA_SUBTITLES_WITHOUT_URI` | ERROR | RFC 8216 §4.3.4.1 | SUBTITLES renditions require URI. |
| `MISSING_EXTM3U` | ERROR | RFC 8216 §4.3.1.1 | The first line must be #EXTM3U. |
| `MIXED_PLAYLIST` | ERROR | RFC 8216 §4.3.3, §4.3.4 | The playlist contains both master playlist tags (variants, renditions) and media playlist tags (segments, target duration). It must be one or the other. |
| `NOT_A_PLAYLIST` | ERROR | RFC 8216 §4 | No master or media playlist tags and no segment URIs were found. |
| `NO_SEGMENTS` | WARNING | RFC 8216 §4.3.2 | Media playlist contains no segments. |
| `NO_VARIANTS` | WARNING | RFC 8216 §4.3.4.2 | Master playlist has no EXT-X-STREAM-INF variants. |
| `PLAYLIST_TYPE_DUPLICATE` | ERROR | RFC 8216 §4.3.3.5 | EXT-X-PLAYLIST-TYPE appears more than once. |
| `PLAYLIST_TYPE_INVALID` | ERROR | RFC 8216 §4.3.3.5 | EXT-X-PLAYLIST-TYPE must be EVENT or VOD. |
| `PRELOAD_RANGE_INVALID` | ERROR | RFC 8216bis, Appendix F | A date range that tells players to load something early (`com.apple.hls.preload`) lacks its address, its target or its duration, or has CUE or END-ON-NEXT. |
| `PRELOAD_RANGE_USELESS` | WARNING | RFC 8216bis, Appendix F | What players load early isn't what the target date range uses: its CLASS or its address is another one. |
| `PROGRAM_DATE_TIME_DRIFT` | WARNING |  | EXT-X-PROGRAM-DATE-TIME jumps relative to the segment durations in between, without an EXT-X-DISCONTINUITY (a heuristic). |
| `PROGRAM_DATE_TIME_INVALID` | WARNING | RFC 8216 §4.3.2.6 | EXT-X-PROGRAM-DATE-TIME is not an ISO 8601 date and time with a time zone. |
| `PROGRAM_ID_REMOVED` | WARNING | RFC 8216 §7 | PROGRAM-ID was removed in protocol version 6. |
| `RESERVED_QUERY_PARAMETER` | WARNING | RFC 8216bis, Delivery Directives Interface | An address has a query parameter of its own whose name begins with `_HLS_`. These names are reserved for the specification. |
| `RESOLUTION_INVALID` | ERROR | RFC 8216 §4.3.4.2 | RESOLUTION must be `<width>x<height>`. |
| `RESOLUTION_MISSING` | WARNING | RFC 8216 §4.3.4.2 | Video variant should include RESOLUTION. |
| `SCHEDULE_URI_INVALID` | ERROR | RFC 8216bis, June 2026 preview, Appendix H | A Date Range Schedule (`com.apple.hls.daterange-schedule`) has no X-URI, or one that isn't a quoted, valid address. |
| `SCORE_INVALID` | ERROR | RFC 8216bis, EXT-X-STREAM-INF | SCORE must be a positive decimal number. |
| `SCTE35_CANCELED` | WARNING | RFC 8216 §4.3.2.7.1 | SCTE35-OUT, SCTE35-IN or SCTE35-CMD contains a message that cancels an ad break. A canceled break should not be in the playlist. |
| `SCTE35_CHECKSUM_WRONG` | WARNING | ANSI/SCTE 35 | The checksum (CRC_32) of an SCTE-35 message is wrong: it was changed or cut, or its checksum was never set. Ad servers may reject it. |
| `SCTE35_DURATION_MISMATCH` | WARNING | RFC 8216 §4.3.2.7.1 | PLANNED-DURATION differs by more than a second from the duration that the message in SCTE35-OUT announces. |
| `SCTE35_END_WITHOUT_DURATION` | ERROR | RFC 8216 §4.3.2.7.1 | A date range with SCTE35-IN has neither DURATION nor END-DATE, so players don't know how long the ad break was. |
| `SCTE35_INVALID` | ERROR | RFC 8216 §4.3.2.7.1 | SCTE35-OUT, SCTE35-IN or SCTE35-CMD is not a complete SCTE-35 message written as a hexadecimal number: it is quoted, Base64, cut or doesn't have the length it declares. |
| `SCTE35_PAIR_SPLIT` | WARNING | RFC 8216 §4.3.2.7.1 | The start and the end of the same ad break are in date ranges with different IDs, so players can't tell that they belong together. |
| `SCTE35_WRONG_DIRECTION` | ERROR | RFC 8216 §4.3.2.7.1 | SCTE35-OUT contains a message that ends an ad break, or SCTE35-IN one that starts it. |
| `SEGMENT_TAG_DUPLICATE` | WARNING | RFC 8216 §4.3.2.2, §4.3.2.6 | EXT-X-BYTERANGE or EXT-X-PROGRAM-DATE-TIME is there twice for the same segment. |
| `SESSION_DATA_DUPLICATE` | ERROR | RFC 8216 §4.3.4.4 | Two EXT-X-SESSION-DATA tags have the same DATA-ID and LANGUAGE. |
| `SESSION_DATA_MISSING_DATA_ID` | ERROR | RFC 8216 §4.3.4.4 | EXT-X-SESSION-DATA requires DATA-ID. |
| `SESSION_DATA_VALUE_XOR_URI` | ERROR | RFC 8216 §4.3.4.4 | EXT-X-SESSION-DATA must have exactly one of VALUE or URI. |
| `SESSION_KEY_DUPLICATE` | ERROR | RFC 8216 §4.3.4.5 | Two EXT-X-SESSION-KEY tags have the same METHOD, URI, IV, KEYFORMAT and KEYFORMATVERSIONS. |
| `SESSION_KEY_METHOD_NONE` | ERROR | RFC 8216 §4.3.4.5 | EXT-X-SESSION-KEY METHOD must not be NONE. |
| `START_INVALID_PRECISE` | ERROR | RFC 8216 §4.3.5.2 | PRECISE must be YES or NO. |
| `START_INVALID_TIME_OFFSET` | ERROR | RFC 8216 §4.3.5.2 | TIME-OFFSET must be a signed decimal number. |
| `START_MISSING_TIME_OFFSET` | ERROR | RFC 8216 §4.3.5.2 | EXT-X-START requires TIME-OFFSET. |
| `START_NEAR_LIVE_EDGE` | WARNING | RFC 8216 §4.3.5.2 | In a live playlist, EXT-X-START starts playback less than 3 x the target duration before the end, so there is little to load ahead. |
| `START_OUTSIDE_PLAYLIST` | WARNING | RFC 8216 §4.3.5.2 | TIME-OFFSET of EXT-X-START is longer than the playlist, so playback starts at its end or its beginning. |
| `STRAY_URI` | ERROR | RFC 8216 §4.3.4.2 | URI line in a master playlist that does not follow EXT-X-STREAM-INF. |
| `STREAM_INF_TAGS_BEFORE_URI` | WARNING | RFC 8216 §4.3.4.2 | Other tags appear between EXT-X-STREAM-INF and its URI. |
| `STREAM_INF_WITHOUT_URI` | ERROR | RFC 8216 §4.3.4.2 | EXT-X-STREAM-INF is not followed by a URI line. |
| `TAB_CHARACTER` | INFO | RFC 8216 §4.1 | A line contains a tab character, for example as an empty EXTINF title. The RFC disallows control characters, but common segmenters write this and players accept it. |
| `TAG_DUPLICATE` | ERROR / WARNING | RFC 8216 §4.3.5 | EXT-X-START, EXT-X-INDEPENDENT-SEGMENTS or EXT-X-I-FRAMES-ONLY appears more than once. A warning for a second #EXTM3U, which looks like two playlists in one file, and for the same I-frame variant, partial segment or rendition report twice. |
| `TARGETDURATION_DUPLICATE` | ERROR | RFC 8216 §4.3.3.1 | EXT-X-TARGETDURATION must appear exactly once. |
| `TARGETDURATION_INVALID` | ERROR | RFC 8216 §4.3.3.1 | EXT-X-TARGETDURATION must be a decimal integer number of seconds. |
| `TARGETDURATION_MISSING` | ERROR | RFC 8216 §4.3.3.1 | Media playlists must contain EXT-X-TARGETDURATION. |
| `TARGETDURATION_TOO_LONG` | WARNING / INFO | RFC 8216 §4.3.3.1 | EXT-X-TARGETDURATION is at least 5 times as long as the longest segment. In a live stream, players look for new segments too rarely and stay far behind. |
| `UNDEFINED_VARIABLE` | ERROR | RFC 8216bis, EXT-X-DEFINE | `{$name}` is used, but no EXT-X-DEFINE before it defines it, or its definition refers to a variable or query parameter that doesn't exist. Players must refuse the playlist. |
| `UNKNOWN_TAG` | INFO | RFC 8216 §4.1 | A tag is not in the specification; standard clients ignore it. |
| `VALUE_IMPLAUSIBLE` | WARNING | RFC 8216 §4.3.4.2 | BANDWIDTH or AVERAGE-BANDWIDTH is under 1,000 bits per second, which looks like kilobits, or more than uncompressed video of this RESOLUTION has, or FRAME-RATE is under 1 or over 300. Also an I-frame playlist with more than ten times the BANDWIDTH of the video in the same RESOLUTION, and a byte range of more than 500 Mbit/s. |
| `VARIABLE_NOT_AVAILABLE` | INFO | RFC 8216bis, EXT-X-DEFINE | A variable comes from the master playlist or the playlist's URL, which this analysis doesn't have. URIs that use it were not checked. |
| `VERSION_DUPLICATE` | ERROR | RFC 8216 §4.3.1.2 | EXT-X-VERSION appears more than once. |
| `VERSION_INVALID` | ERROR | RFC 8216 §4.3.1.2 | EXT-X-VERSION must be a decimal integer. |
| `VERSION_TOO_LOW` | ERROR | RFC 8216 §7 | The playlist uses features that need a higher EXT-X-VERSION than it declares. |
| `VERSION_UNKNOWN` | WARNING | RFC 8216bis §8 | EXT-X-VERSION is higher than the newest version in the specification, 13. Players must not play a version that they don't know. |
| `VIDEO_RANGE_INVALID` | ERROR | RFC 8216bis, EXT-X-STREAM-INF | VIDEO-RANGE must be SDR, HLG or PQ. Players leave out a variant whose value they don't know, such as HDR. |
| `VOD_WITHOUT_ENDLIST` | WARNING | RFC 8216 §4.3.3.4, §4.3.3.5 | EXT-X-PLAYLIST-TYPE is VOD but there is no EXT-X-ENDLIST, so players keep reloading it like a live playlist. |
| `WHITESPACE` | WARNING | RFC 8216 §4.1 | A line has leading or trailing spaces; whitespace is only allowed where a tag explicitly permits it. |

## Across playlists

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `CAPTIONS_EMPTY` | INFO |  | The declared closed captions have data, but no text in three or more checked segments. |
| `CAPTIONS_MISSING` | WARNING / INFO | RFC 8216 §4.3.4.2 | The playlist promises closed captions, but the video has none. A hint when fewer than three segments were checked. |
| `CAPTIONS_NOT_DECLARED` | WARNING | RFC 8216 §4.3.4.2 | The video has closed captions that the playlist doesn't declare, or it says CLOSED-CAPTIONS=NONE. |
| `CAPTIONS_NOT_IN_ALL_QUALITIES` | WARNING | RFC 8216 §4.3.4.2 | Some qualities have closed captions and others don't, in the same segment. They disappear when the player switches. |
| `IFRAME_PLAYLIST_NOT_IFRAMES_ONLY` | ERROR | RFC 8216 §4.3.4.3 | EXT-X-I-FRAME-STREAM-INF points to a playlist without EXT-X-I-FRAMES-ONLY. |
| `IMSC_CODECS_MISSING` | WARNING | RFC 8216 §4.3.4.2 | The subtitles are IMSC, but CODECS of the variants doesn't have `stpp`. |
| `LIVE_PLAYLIST_CACHED` | WARNING | RFC 8216bis, Appendix B.1 | Caches may keep a live playlist for longer than the target duration (`Cache-Control`), or a cache delivered a copy that was already too old (`Age`). Players then see new segments too late and stall. |
| `MEDIA_SELECTION_INVALID` | ERROR | RFC 8216bis, Appendix G | The file that describes the menu for audio and subtitles (`_hls.media-presentation-settings`) has entries that players can't use. |
| `MEDIA_SELECTION_NOT_TRANSLATED` | WARNING | RFC 8216bis, Appendix G | Some entries of that menu have no name in a language that others have. |
| `MEDIA_SELECTION_UNUSED` | WARNING | RFC 8216bis, Appendix G | That menu offers a characteristic that no rendition has. |
| `NOT_A_PLAYLIST_RESPONSE` | ERROR | RFC 8216 §4.3.1.1 | A playlist URI did not return an HLS playlist (no #EXTM3U on the first line). |
| `PLAYLIST_CONTENT_TYPE` | WARNING | RFC 8216 §4 | The playlist URI doesn't end in .m3u8 and its Content-Type isn't one for HLS. |
| `PLAYLIST_UNREACHABLE` | ERROR |  | A playlist could not be fetched. |
| `RENDITION_DURATION_MISMATCH` | WARNING | RFC 8216 §6.2.4 | The audio or the subtitle playlist of a VOD stream is longer or shorter than the video by more than a target duration. |
| `RENDITION_NAMES_INVALID` | ERROR | RFC 8216bis, Appendix E | The file with the translated names of audio and subtitles (`_hls.localized-rendition-names`) isn't an object with a name for each language. |
| `RENDITION_NAMES_UNUSED` | WARNING | RFC 8216bis, Appendix E | There are translations for a NAME that no EXT-X-MEDIA has. |
| `SESSION_DATA_NOT_JSON` | ERROR | RFC 8216bis, EXT-X-SESSION-DATA | A file of EXT-X-SESSION-DATA isn't JSON, and FORMAT=RAW is missing. |
| `SESSION_DATA_UNREACHABLE` | WARNING | RFC 8216bis, EXT-X-SESSION-DATA | A file of EXT-X-SESSION-DATA can't be loaded. |
| `SUBTITLES_OUT_OF_SYNC` | WARNING | RFC 8216 §3.5 | The subtitles of a segment belong to another time than the one at which the segment plays. Usually X-TIMESTAMP-MAP ignores that the video doesn't start at 0 on the media timeline. |
| `VARIANTS_LIVE_MISMATCH` | WARNING | RFC 8216 §4.3.4.2 | Some variant playlists are live (no EXT-X-ENDLIST) while the others are not. |
| `VARIANT_DATERANGES_DIFFER` | WARNING | RFC 8216bis §6.2.4 | Variant playlists have different date ranges, the same one with different attributes, or simultaneous interstitials in another order. A player that switches variants may miss an ad or play it twice. |
| `VARIANT_DISCONTINUITIES_DIFFER` | WARNING | RFC 8216 §6.2.4 | Variant playlists have different numbers of discontinuities; matching content in every variant must have matching discontinuity sequence numbers. |
| `VARIANT_DURATION_MISMATCH` | WARNING | RFC 8216 §4.3.4.2 | Variants have different total durations; every variant must present the same content. |
| `VARIANT_NOT_MEDIA_PLAYLIST` | ERROR | RFC 8216 §4.3.4.2 | A variant or rendition URI must point to a media playlist, but it points to a master playlist. Also reported for the variants of an interstitial. |
| `VARIANT_TARGET_DURATIONS_DIFFER` | INFO |  | Variant playlists use different target durations; matching segment boundaries make switching smoother. |
| `VARIANT_TIMESTAMPS_DIFFER` | WARNING | RFC 8216 §6.2.4 | The first segments of the variants start at different media timestamps (more than 0.5 s apart). Matching content must have matching timestamps, or players jump when they change the quality. Only for complete playlists. |

## Segments (downloaded, decrypted when AES-128, probed)

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `AUDIO_FRAMES_BROKEN` | WARNING | RFC 8216 §3.4 | A packed audio segment with AAC ends in the middle of a frame, or has something between the frames. |
| `AUDIO_TIMESTAMP_INVALID` | ERROR | RFC 8216 §3.4 | The timestamp in the ID3 tag of a packed audio segment isn't a 33-bit number in 8 bytes. |
| `AUDIO_TIMESTAMP_MISSING` | WARNING | RFC 8216 §3.4 | A packed audio segment (AAC, MP3, AC-3) doesn't begin with the ID3 tag that says when it plays, so players can't match it with the video. |
| `AV_START_OFFSET` | WARNING |  | Audio and video start more than 1 s apart in a segment; players may stall at the gap or play out of sync. |
| `BANDWIDTH_EXCEEDED` | WARNING | RFC 8216 §4.3.4.2 | A segment's bitrate is more than 10% above the variant's BANDWIDTH, which must be at least the peak segment bitrate. |
| `BYTERANGE_IGNORED` | WARNING | RFC 8216 §4.3.2.2 | The server ignored the Range request and returned the whole resource; byte-range playlists need servers that honour Range. |
| `CHANNELS_MISMATCH` | WARNING | RFC 8216bis, EXT-X-MEDIA | The sound has more channels than CHANNELS declares, or fewer in all checked segments of a stream without discontinuities. |
| `CODECS_MISMATCH` | WARNING | RFC 8216 §4.3.4.2 | A segment contains a codec that the variant's CODECS attribute doesn't list. |
| `DECRYPTION_FAILED` | ERROR | RFC 8216 §5.2 | A segment could not be decrypted with its AES-128 key and IV (wrong key, wrong IV or bad padding). |
| `FMP4_ADDRESSING_INVALID` | ERROR | RFC 8216 §3.3 | The positions of the samples aren't relative to their fragment: 'tfhd' has a base-data-offset, or a fragment with several tracks lacks default-base-is-moof. Browsers refuse such segments. |
| `FMP4_BOX_BROKEN` | ERROR | ISO/IEC 14496-12 §4.2 | A box in an fMP4 segment or initialization section is larger than the file, or there is something between the boxes. Usually the file was cut off. |
| `FMP4_BRAND_MISSING` | WARNING | RFC 8216 §3.3 | The initialization section has no 'ftyp' box, or one without the brand 'iso6' or a later one. |
| `FMP4_DURATION_NOT_ZERO` | INFO | RFC 8216 §3.3 | The initialization section gives a duration in 'mvhd' or 'tkhd', which must be 0. |
| `FMP4_ENCRYPTION_DATA_MISSING` | ERROR | ISO/IEC 23001-7 §7 | Samples are encrypted, but the segment has no initialization vectors for them ('senc', or 'saiz' and 'saio'). |
| `FMP4_INIT_INVALID` | ERROR | RFC 8216 §3.3 | The initialization section lacks 'moov', a track, 'mvex' or 'trex', or it has samples of its own or refers to another file. |
| `FMP4_KEY_FRAME_FLAG_WRONG` | WARNING | ISO/IEC 14496-12 §8.8.3 | The container marks pictures as key frames that aren't, or doesn't mark the one at the beginning. Only for H.264 and HEVC that isn't encrypted. |
| `FMP4_NAL_LENGTHS_WRONG` | ERROR | ISO/IEC 14496-15 | The lengths inside an H.264 or HEVC picture don't add up to its size, for example because it still has the start codes of MPEG-TS. |
| `FMP4_NO_FRAGMENT` | ERROR | RFC 8216 §3.3 | A segment has no 'moof' box, or one without a track. Often it is a whole MP4 file. |
| `FMP4_PARAMETER_SETS_MISSING` | ERROR | ISO/IEC 14496-15 | Neither the initialization section nor the first picture has the parameter sets of H.264 or HEVC, so a decoder can't start. |
| `FMP4_SAMPLES_OUTSIDE` | ERROR | ISO/IEC 14496-12 §8.8.8 | 'trun' places samples outside the media data of the segment. |
| `FMP4_SDTP_EMPTY` | ERROR | AVPlayer, macOS 26.5 | The initialization section has an 'sdtp' box without entries. Neither Safari nor an app on an Apple device opens the stream because of it, while Chrome plays the same files. FFmpeg writes it for HEVC from x265 and AV1 from SVT-AV1, before versions 8.0, 7.1.6, 6.1.7, 5.1.11 and 4.4.9. |
| `FMP4_TIME_GAP` | WARNING | RFC 8216 §3 | A fragment or segment starts more than 2 ms before or after the one before it ends, by its 'tfdt' and the durations of the samples. Between segments only up to 0.5 s, because `TIMESTAMPS_JUMP` reports the rest, and only with `--segments 2` or more. |
| `FMP4_TIME_MISSING` | ERROR | RFC 8216 §3.3 | A fragment has no 'tfdt' box, which says when it plays. |
| `FMP4_TRACK_UNKNOWN` | ERROR | RFC 8216 §3.3 | A segment has samples for a track that the initialization section doesn't describe. |
| `FMP4_WITHOUT_MAP` | ERROR | RFC 8216 §3.3 | A segment is fMP4, whatever its name is, but no EXT-X-MAP applies to it. |
| `FRAME_RATE_MISMATCH` | WARNING / INFO | RFC 8216 §4.3.4.2 | The video has more pictures per second than FRAME-RATE, which must be the highest rate in the variant. INFO when it has fewer in a stream without discontinuities. |
| `FRAME_RATE_MISSING` | WARNING | RFC 8216 §4.3.4.2 | The video has more than 30 pictures per second, but the variant has no FRAME-RATE. |
| `IMSC_IMAGE_PROFILE` | WARNING | RFC 8216bis §3.1.5 | IMSC subtitles are pictures. HLS allows only the Text Profile. |
| `IMSC_INVALID` | ERROR | RFC 8216bis §3.1.5 | IMSC subtitles aren't readable: broken XML, not TTML, not UTF-8, or with a document type definition. |
| `IMSC_STYLE_UNDEFINED` | WARNING | RFC 8216bis §3.1.5 | IMSC subtitles use a style or a region that their segment doesn't define. |
| `IMSC_TIMES_OUTSIDE` | WARNING | RFC 8216bis §3.1.5 | The times in IMSC subtitles belong to another part of the stream than their segment. Often they count from the start of the segment. |
| `IMSC_TIME_INVALID` | WARNING | TTML2 §12.3 | A time in IMSC subtitles can't be read. |
| `INDEPENDENT_SEGMENT_NO_KEYFRAME` | ERROR | RFC 8216 §4.3.5.1 | EXT-X-INDEPENDENT-SEGMENTS is declared, but a segment doesn't start with a video key frame, so it can't be decoded on its own. |
| `INIT_SEGMENT_UNREACHABLE` | ERROR | RFC 8216 §4.3.2.5 | The init section named by EXT-X-MAP could not be fetched or is empty. |
| `KEY_NOT_AUTHORIZED` | WARNING |  | The key server refused the request, probably because it needs credentials; encrypted segments were not checked. |
| `KEY_NOT_FETCHED` | INFO |  | The AES-128 key URI uses a scheme the analyzer doesn't fetch; encrypted segments were not checked. |
| `KEY_UNREACHABLE` | ERROR | RFC 8216 §5.2 | The AES-128 key could not be fetched. |
| `KEY_WRONG_LENGTH` | ERROR | RFC 8216 §5.2 | An AES-128 key file must be exactly 16 bytes. |
| `PROBE_FAILED` | WARNING |  | ffprobe could not read the segment. |
| `RESOLUTION_MISMATCH` | WARNING | RFC 8216 §4.3.4.2 | The video in a segment has another size than the variant's RESOLUTION declares. |
| `SEGMENT_DURATION_MISMATCH` | WARNING | RFC 8216 §4.3.2.1 | The media in a segment lasts longer or shorter than its EXTINF says. |
| `SEGMENT_EMPTY` | ERROR |  | Segment is empty (0 bytes). |
| `SEGMENT_ENCRYPTED` | INFO |  | Segments are encrypted. With SAMPLE-AES and SAMPLE-AES-CTR, timing, codecs and key IDs are checked without the key, but not picture and sound. With other methods that the analyzer can't decrypt, only size and delivery are checked. |
| `SEGMENT_NOT_MEDIA` | ERROR |  | The server answered with a web page, JSON, a playlist or an error message instead of a segment, but reported success. |
| `SEGMENT_UNREACHABLE` | ERROR |  | A segment could not be downloaded. |
| `TIMESTAMPS_JUMP` | WARNING | RFC 8216 §4.3.2.3 | The media of a segment starts more than 0.5 s before or after the one before it ends, without EXT-X-DISCONTINUITY between them. Needs `--segments 2` or more. |
| `TS_CUT_OFF` | WARNING | ISO/IEC 13818-1 §2.4.3.2 | The size of an MPEG-TS segment isn't a multiple of 188 bytes, so its end is probably missing. |
| `TS_NO_CLOCK` | WARNING | ISO/IEC 13818-1 §2.7.2 | An MPEG-TS segment has no clock reference (PCR) in the packets that the PMT names for it. |
| `TS_NO_PAT` | ERROR | RFC 8216 §3.2 | A segment contains no PAT (PID 0); every MPEG-TS segment without EXT-X-MAP must carry a PAT and PMT. |
| `TS_NO_PMT` | ERROR | RFC 8216 §3.2 | A segment has a PAT but no PMT, so players don't know which packets are video and which are audio. |
| `TS_PACKETS_DAMAGED` | ERROR | ISO/IEC 13818-1 §2.4.3.3 | Packets are marked as damaged (transport_error_indicator). They were already broken when they reached the packager. |
| `TS_PACKETS_LOST` | WARNING | ISO/IEC 13818-1 §2.4.3.3 | The continuity counter of the audio or video jumps inside a segment, so packets are missing. |
| `TS_PAT_NOT_FIRST` | WARNING | RFC 8216 §3.2 | The first TS packet is not the PAT; the first two packets should be the PAT and PMT so the segment can be decoded on its own. |
| `TS_SCRAMBLED` | ERROR | ISO/IEC 13818-1 §2.4.3.3 | Audio or video is still scrambled by a broadcast system. HLS players have no key for that. |
| `TS_SEVERAL_PROGRAMS` | ERROR | RFC 8216 §3.2 | The PAT of a segment lists more than one program. |
| `TS_STREAM_EMPTY` | WARNING | ISO/IEC 13818-1 §2.4.4.8 | The PMT announces audio or video that the segment doesn't have. Some players wait for it. |
| `TS_STREAM_NOT_ANNOUNCED` | WARNING | ISO/IEC 13818-1 §2.4.4.8 | A segment has audio or video that the PMT doesn't list, so players ignore it. |
| `TS_SYNC_LOST` | ERROR | RFC 8216 §3.2 | A segment doesn't look like MPEG-TS, or stops being it in the middle: packets must be 188 bytes, each starting with sync byte 0x47. |
| `TS_TABLE_CRC_WRONG` | WARNING | ISO/IEC 13818-1 §2.4.4 | The checksum of the PAT or PMT is wrong. Players that check it ignore the table. |
| `TS_TIMESTAMPS_BACKWARDS` | WARNING | ISO/IEC 13818-1 §2.7.5 | The decoding timestamps go back inside a segment. |
| `VIDEO_RANGE_MISMATCH` | ERROR / WARNING | RFC 8216bis, EXT-X-STREAM-INF | The video is HDR (PQ or HLG), but VIDEO-RANGE is missing or has another value. WARNING when HDR is declared and the video of a stream without discontinuities is SDR. |
| `WEBVTT_CUE_INVALID` | ERROR | WebVTT §4.1 | A subtitle has times that players can't read, such as `00:00:01,000` with a comma, or ends before it starts. Players leave it out. |
| `WEBVTT_INVALID` | ERROR | RFC 8216 §3.5 | Subtitle segment does not start with 'WEBVTT'. |
| `WEBVTT_IN_MP4` | WARNING | RFC 8216 §3.5 | The subtitles are WebVTT inside of MP4 (`wvtt`), as in DASH. HLS has WebVTT only as text files, so players can show nothing. |
| `WEBVTT_NOT_UTF8` | ERROR | WebVTT §4.1 | A subtitle segment isn't valid UTF-8, so players show wrong characters. |
| `WEBVTT_NO_TIMESTAMP_MAP` | WARNING | RFC 8216 §3.5 | A WebVTT segment has no X-TIMESTAMP-MAP header, so cue times can't be aligned with the audio and video timestamps. |
| `WEBVTT_TIMESTAMP_MAP_INVALID` | ERROR | RFC 8216 §3.5 | X-TIMESTAMP-MAP lacks LOCAL or MPEGTS, or comes after an empty line, where players don't look for it. |

## CMAF

The Common Media Application Format, ISO/IEC 23000-19, allows less than fMP4 does, so that the same files work in HLS and DASH. The analyzer checks it when the initialization section has the brand `cmfc` or `cmf2`, and for all fMP4 with `--profile cmaf`. These rules come on top of those for fMP4 above. Not checked are the media profiles, such as the allowed H.264 levels and sizes.

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `CMAF_BRAND_MISSING` | WARNING | ISO/IEC 23000-19 §7.2 | The initialization section has neither the brand 'cmfc' nor 'cmf2'. Only with `--profile cmaf`. |
| `CMAF_COMPOSITION_INVALID` | ERROR / WARNING | ISO/IEC 23000-19 §7.5.17, §7.7.3 | The first picture of a segment is shown at another time than its 'tfdt' says (WARNING), or 'trun' has version 0 although the brand is 'cmf2' (ERROR). |
| `CMAF_EDIT_LIST_INVALID` | ERROR / WARNING | ISO/IEC 23000-19 §7.5.13, §7.7.2 | An edit list has more than one entry, a duration or another speed (WARNING), or the video has one although the brand is 'cmf2' (ERROR). |
| `CMAF_ENCRYPTION_INVALID` | ERROR | ISO/IEC 23000-19 §8.2 | A track is encrypted with another scheme than 'cenc' or 'cbcs'. |
| `CMAF_EVENT_TIMESCALE` | WARNING | ISO/IEC 23000-19 §7.4.5 | An event message ('emsg') has another timescale than the track. |
| `CMAF_FRAGMENT_INVALID` | ERROR | ISO/IEC 23000-19 §7.5 | A fragment doesn't have exactly one 'traf' and one 'mdat', or lacks default-base-is-moof or data-offset-present. |
| `CMAF_HEADER_INVALID` | ERROR | ISO/IEC 23000-19 §7.3.2, §7.5.2 | The boxes of the initialization section are in another order than a CMAF header needs, there is more than one 'moov', or metadata is beside it. |
| `CMAF_SEGMENTS_NOT_ALIGNED` | WARNING | ISO/IEC 23000-19 §7.3.4 | The same segment starts at different times in two qualities with the same codec. Only for complete playlists, and differences of more than 2 ms. |
| `CMAF_SEGMENT_NO_KEY_FRAME` | ERROR | ISO/IEC 23000-19 §9.2.8 | A video segment doesn't start with a key frame, or it isn't marked as one. |
| `CMAF_SEVERAL_TRACKS` | ERROR | ISO/IEC 23000-19 §7.3.2 | Audio and video are in the same segments. CMAF has one track in each file. |

## Picture and sound (`--content`, decoded with ffmpeg)

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `LOUDNESS_DIFFERS` | WARNING |  | The sound of one quality is at least 3 LU louder or quieter than that of another, in the same language and with the same channels. It changes suddenly when the player changes the quality. |
| `MEDIA_DAMAGED` | ERROR |  | The decoder finds broken data in a segment. Viewers see blocks or hear clicks. |
| `PICTURE_BLACK` | WARNING / INFO |  | The picture is black from the beginning to the end of a segment. A warning when that is so in all checked segments and there are at least two. |
| `PICTURE_FROZEN` | WARNING / INFO |  | The picture doesn't move from the beginning to the end of a segment. A warning when that is so in all checked segments and there are at least two. |
| `SEGMENT_NOT_DECODED` | INFO |  | ffmpeg could not decode the segment, so picture and sound were not checked. |
| `SOUND_SILENT` | WARNING / INFO |  | The sound is silent from the beginning to the end of a segment. A warning when that is so in all checked segments and there are at least two. |
| `VARIANT_PICTURE_DIFFERS` | ERROR | RFC 8216 §6.2.4 | A quality shows something else than the others at the same time, or is black while they show a picture. |
| `VARIANT_PICTURE_SHIFTED` | ERROR | RFC 8216 §6.2.4 | A quality shows the same picture at least half a second earlier or later than the others, although the timestamps are the same. Viewers see a part again, or miss it, when the player changes the quality. |

## Quality ladder (`--quality`, compared with ffmpeg)

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `QUALITY_GAIN_SMALL` | INFO |  | A quality uses at least 25% more bandwidth than the one below it and gains less than 3 points of VMAF, which few viewers will notice. Only with VMAF. |
| `QUALITY_NOT_BETTER` | WARNING / INFO |  | A quality uses at least 15% more bandwidth than another one with the same codec and doesn't look better. A hint when fewer than three segments were compared. |

## DRM and sample encryption

FairPlay, Widevine and PlayReady. These checks need no license and no key: they compare what the playlist tells each system with the containers of the segments, which stay readable.

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `DRM_CTR_NEEDS_FMP4` | ERROR | RFC 8216bis, EXT-X-KEY | SAMPLE-AES-CTR is used for segments without EXT-X-MAP. It is only defined for fMP4. |
| `DRM_DATA_INVALID` | ERROR | RFC 8216bis, EXT-X-KEY; PlayReady Header Specification | The Widevine or PlayReady data in a key's URI can't be read: broken Base64, a pssh box that is cut off, or data for another system. |
| `DRM_DATA_SCHEME_MISMATCH` | WARNING | RFC 8216bis, EXT-X-KEY; PlayReady Header Specification | The Widevine or PlayReady data in a key is for another encryption scheme than METHOD: SAMPLE-AES means cbcs, SAMPLE-AES-CTR means cenc. |
| `DRM_KEY_IDS_DIFFER` | ERROR | RFC 8216bis, EXT-X-KEY | The keys for the same segments name different key IDs: in Widevine data, in a PlayReady header or in KEYID. All systems have to get the same key. |
| `DRM_KEY_ID_MISMATCH` | ERROR | RFC 8216bis, EXT-X-KEY | A segment is encrypted with another key than the playlist names. |
| `DRM_KEY_MISSING` | ERROR | RFC 8216bis, EXT-X-KEY | A segment is encrypted, but the playlist has no EXT-X-KEY for it. |
| `DRM_MEDIA_NOT_ENCRYPTED` | WARNING | RFC 8216bis, EXT-X-KEY | The playlist announces SAMPLE-AES or SAMPLE-AES-CTR, but the audio and video of a segment aren't encrypted, so anybody can play it. A clear beginning that the initialization section prepares for isn't reported. |
| `DRM_METHODS_DIFFER` | ERROR | RFC 8216bis, EXT-X-KEY | The keys for the same segments have different methods, such as SAMPLE-AES for FairPlay and SAMPLE-AES-CTR for Widevine. |
| `DRM_SCHEME_MISMATCH` | ERROR | RFC 8216bis, EXT-X-KEY | A segment is encrypted with another scheme than METHOD means: cbcs for SAMPLE-AES, cenc for SAMPLE-AES-CTR. |

## Content steering

A master playlist can group its variants into pathways, usually one per CDN, and name a steering server that tells players which one to use (`EXT-X-CONTENT-STEERING`). The analyzer loads the steering manifest once, and one playlist of each pathway that exists only in the manifest.

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `STEERING_CLONE_UNREACHABLE` | ERROR | RFC 8216bis §7 | The steering manifest adds a pathway (PATHWAY-CLONES), but the playlist of its first variant can't be loaded. Players that are sent there fail. |
| `STEERING_INVALID` | ERROR | RFC 8216bis §4.4.6.6 | EXT-X-CONTENT-STEERING has no valid SERVER-URI or appears more than once. |
| `STEERING_MANIFEST_INVALID` | ERROR | RFC 8216bis §7 | The steering manifest isn't a JSON object, or VERSION, TTL, PATHWAY-PRIORITY, RELOAD-URI or PATHWAY-CLONES is missing or wrong. |
| `STEERING_ONE_PATHWAY` | INFO | RFC 8216bis §7 | The playlist uses content steering, but all variants are in one pathway. |
| `STEERING_PATHWAYS_DIFFER` | WARNING | RFC 8216bis §7 | A pathway lacks variants that another one has, so players that are moved there change the quality. |
| `STEERING_PATHWAY_UNKNOWN` | ERROR | RFC 8216bis §4.4.6.6 | PATHWAY-ID in EXT-X-CONTENT-STEERING names a pathway that no variant belongs to. |
| `STEERING_PRIORITY_UNKNOWN` | ERROR / WARNING | RFC 8216bis §7 | PATHWAY-PRIORITY in the steering manifest names pathways that the master playlist doesn't have. ERROR when it has none of them, so that steering has no effect. |
| `STEERING_SERVER_UNREACHABLE` | WARNING | RFC 8216bis §7 | The steering manifest can't be loaded. Players stay on the pathway they start with. |

## Playback (`--simulate`)

A model of a player plays the stream on the given connections. Only a connection that never changes can say something about the stream, because one that comes and goes stops any stream.

| Code | Severity | Reference | What it means |
|---|---|---|---|
| `PLAYBACK_STALLS` | WARNING | RFC 8216 §4.3.4.2 | The connection is steady and faster than the lowest quality declares, but playback stops. Some segments are much larger than the declared `BANDWIDTH`, or much longer than the buffer allows. |
| `CONNECTION_TOO_SLOW` | INFO |  | Playback stops because even the lowest quality needs more than the connection has. |
| `STARTUP_SLOW` | INFO |  | The first picture takes more than 3 seconds, and another first variant would save at least 2 of them. Many players start with the first variant in the playlist. |

## Players (`--players`)

What the makers of eight players write about them, compared with the stream: [Where a stream plays](players.md). Only players that you name can have a finding, because nobody wants a stream for all of them. `--players all` shows the table without findings.

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `PLAYER_CANNOT_PLAY` | ERROR | Documentation of the player | A player that you named can't play any quality of the stream. The message says why, such as a container, a codec, a kind of encryption or an HLS version that it doesn't know. |
| `PLAYER_LEAVES_OUT` | WARNING | Documentation of the player | A player that you named plays the stream, but not all of its qualities, sound tracks or subtitles. |

## Web pages (`--origin`)

A player on a web page can only load what the servers allow (CORS). The analyzer asks for one file of each kind from each server, the way a browser does. Apps don't need this permission, and neither does Safari when it plays HLS itself.

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `CORS_BLOCKED` | ERROR | Fetch standard, CORS check | Browsers don't let the page load a part of the stream. The server sends no `Access-Control-Allow-Origin`, sends it twice, allows another page, or refuses requests that come from a page. |
| `CORS_VARY_MISSING` | INFO | Fetch standard, CORS protocol and HTTP caches | The server answers each page differently, but without `Vary: Origin`. A cache can then give a page the answer for another one, and browsers block the stream. |
| `MIXED_CONTENT_BLOCKED` | ERROR | W3C Mixed Content | The page is encrypted (`https`), and a part of the stream is not (`http`). Browsers don't let players load it. |

## Loudness of the ads (`--loudness`, measured with ffmpeg)

The integrated loudness of the program and of each ad, by ITU-R BS.1770. It covers up to 10 minutes of the program, spread over the playlist, and up to 5 ad breaks. This is a measurement for your own tests, not a proof that a law is met.

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `AD_LOUDER` | WARNING | ITU-R BS.1770, EBU R 128 | An ad break, or one of its ads, is more than 2 LU louder than the program that it interrupts. |

## Subtitles (`--subtitles`)

Reads the text of all subtitles, WebVTT and IMSC, up to 300 files of each playlist. The language is recognized without AI and without the network.

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `SUBTITLES_DOUBLED` | WARNING |  | At least 3 texts are there again, with other times, before they have ended. Viewers see them twice. |
| `SUBTITLES_INCOMPLETE` | WARNING |  | For at least 3 minutes, this language has no text, and the other languages have 20 or more. |
| `SUBTITLES_LANGUAGE_DIFFERS` | WARNING |  | The text is in another language than `LANGUAGE` says. When two of them were swapped, the message says so. |
| `SUBTITLES_TEXT_BROKEN` | WARNING |  | Texts have characters or codes that viewers shouldn't see, such as `Ã©` instead of `é`, `&amp;` instead of `&`, or `{\an8}`. |
| `SUBTITLES_TOO_FAST` | INFO |  | More than a tenth of the texts are gone before most people have read them: more than 25 characters a second. |

## Live streams (`--watch`)

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `BLOCKING_RELOAD_FAILED` | ERROR | RFC 8216bis, EXT-X-SERVER-CONTROL | The playlist has CAN-BLOCK-RELOAD=YES, but a blocking reload (`_HLS_msn`) returned an HTTP error. |
| `BLOCKING_RELOAD_IGNORED` | ERROR | RFC 8216bis, EXT-X-SERVER-CONTROL | The playlist has CAN-BLOCK-RELOAD=YES, but the server answered a blocking reload before the playlist had the requested segment or part. |
| `DATERANGE_CHANGED` | ERROR | RFC 8216bis §4.4.5.1 | An attribute of a date range, such as the length of an ad break, changed between reloads. An update can only add attributes. |
| `DELTA_UPDATE_MISSING` | WARNING | RFC 8216bis §6.2.5.1 | The playlist has CAN-SKIP-UNTIL, but the answer to `_HLS_skip=YES` leaves nothing out or is an error. |
| `DELTA_UPDATE_WRONG` | ERROR | RFC 8216bis §6.2.5.1 | A playlist delta update doesn't fit the full playlist: a wrong SKIPPED-SEGMENTS, another segment, or a date range that is missing. |
| `DISCONTINUITY_SEQUENCE_REGRESSED` | ERROR | RFC 8216 §4.3.3.3 | EXT-X-DISCONTINUITY-SEQUENCE went backwards between reloads. |
| `DISCONTINUITY_SEQUENCE_WRONG` | ERROR | RFC 8216 §4.3.3.3 | EXT-X-DISCONTINUITY-SEQUENCE doesn't match the number of discontinuity tags removed between reloads. |
| `KEY_HINT_WRONG` | WARNING | RFC 8216bis, June 2026 preview, EXT-X-PRELOAD-HINT | EXT-X-PRELOAD-HINT announced another key than the one that came, or another METHOD. |
| `MEDIA_SEQUENCE_REGRESSED` | ERROR | RFC 8216 §6.2.2 | EXT-X-MEDIA-SEQUENCE went backwards between reloads. |
| `PART_CHANGED` | ERROR | RFC 8216bis §6.2.1 | A part that was already published got another address, byte range or duration between reloads. |
| `PART_REMOVED` | ERROR | RFC 8216bis §6.2.2 | Parts of the segment in production disappeared between reloads. |
| `PLAYLIST_FALLS_BEHIND` | ERROR | RFC 8216 §6.2.2 | While watching, one playlist of the stream got at least two segments less of new media than another, for at least one target duration. Playback stops when the player changes to it, or when its sound or subtitles run out. |
| `PLAYLIST_RELOAD_FAILED` | WARNING |  | Some reloads of the playlist failed. |
| `PRELOAD_HINT_WRONG` | ERROR | RFC 8216bis §4.4.5.3 | EXT-X-PRELOAD-HINT announced another part than the one that came, three times in a row. |
| `PROGRAM_DATE_TIME_CHANGED` | WARNING | RFC 8216bis §6.2.1 | The date of a segment that was already published moved by half a second or more between reloads. |
| `SEGMENTS_REMOVED_FROM_END` | ERROR | RFC 8216 §6.2.2 | The playlist got shorter at the end between reloads. |
| `SEGMENT_CHANGED` | ERROR | RFC 8216 §6.2.2 | A segment that was already published changed between reloads. |
| `SEGMENT_REMOVED_OUT_OF_ORDER` | ERROR | RFC 8216 §6.2.2 | A segment disappeared from the middle of the playlist; segments may only be removed from the start. |
| `STREAM_ENDED` | INFO | RFC 8216 §4.3.3.4 | EXT-X-ENDLIST appeared while watching, so the stream ended. |
| `STREAM_STALLED` | WARNING |  | No new segment appeared for much longer than the target duration. |
| `TARGETDURATION_CHANGED` | ERROR | RFC 8216 §6.2.2 | EXT-X-TARGETDURATION changed in a live playlist. |
| `WATCH_NOT_LIVE` | INFO |  | The playlist has EXT-X-ENDLIST, so there was nothing to watch. |

## Recordings (`.har` files)

A recording shows what a player really got. The reloads of live playlists in it are checked like with `--watch`.

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `RECORDED_REQUEST_FAILED` | ERROR | | The player's requests for segments, parts, keys or init sections failed with an HTTP error or got no answer. |
| `RECORDED_SEGMENTS_SLOW` | WARNING | | Several segments took longer to download than to play. That empties the player's buffer, and then playback stops. |

## Interstitials (ads and other content that is inserted with EXT-X-DATERANGE)

The analyzer loads the first 3 interstitials of a recording, or the last 3 of a live playlist. `--interstitials N` changes that, and `0` sends no requests to the ad server.

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `INTERSTITIAL_ASSET_MISSING` | ERROR | RFC 8216bis, Appendix D | An interstitial has neither X-ASSET-URI nor X-ASSET-LIST, or it has both. |
| `INTERSTITIAL_DURATION_MISMATCH` | WARNING | RFC 8216bis, Appendix D | The DURATION of an interstitial, in its tag or in the asset list, differs from what its playlist lasts by more than a second. |
| `INTERSTITIAL_INVALID_ATTRIBUTE` | ERROR / WARNING | RFC 8216bis, Appendix D | An X- attribute of an interstitial has an invalid value: a number in quotes, a relative X-ASSET-URI, a malformed label. A value that players ignore, such as an unknown X-RESTRICT item, is a warning. |
| `INTERSTITIAL_LIST_EMPTY` | INFO | RFC 8216bis, Appendix D | The asset list is empty, so nothing is played. That is normal when the ad server has no ad to show. |
| `INTERSTITIAL_LIST_INVALID` | ERROR | RFC 8216bis, Appendix D | The asset list is not a JSON object with an ASSETS array, an asset lacks an absolute URI or a DURATION, or SKIP-CONTROL has an invalid value. |
| `INTERSTITIAL_LIST_LONG` | INFO | RFC 8216bis, Appendix D | The asset list has more assets than the analyzer loads, or is larger than 1 MB. |
| `INTERSTITIAL_NESTED` | WARNING | RFC 8216bis, Appendix D | An interstitial schedules interstitials of its own, which players ignore. |
| `INTERSTITIAL_NOT_A_PLAYLIST` | ERROR | RFC 8216bis, Appendix D | The URI of an interstitial's asset returned something other than an HLS playlist. |
| `INTERSTITIAL_NOT_VOD` | ERROR | RFC 8216bis, Appendix D | The playlist of an interstitial has no EXT-X-ENDLIST. A player would wait for more and not return to the content. |
| `INTERSTITIAL_OUTSIDE_PLAYLIST` | WARNING | RFC 8216bis, Appendix D | An interstitial of a recording is scheduled before its start or after its end, so it is never played there. CUE="PRE" and CUE="POST" exist for that. |
| `INTERSTITIAL_REPLACES_CONTENT` | INFO | RFC 8216bis, Appendix D | An interstitial in a recording has no X-RESUME-OFFSET, so viewers miss as much of the content as the interstitial is long. X-RESUME-OFFSET=0 inserts it without skipping anything. |
| `INTERSTITIAL_UNREACHABLE` | ERROR | RFC 8216bis, Appendix D | The asset list or a playlist of an interstitial could not be fetched. |
| `SCHEDULE_CUE_MISMATCH` | ERROR | RFC 8216bis, June 2026 preview, Appendix H | A date range in a schedule plays before the content (CUE=PRE) but the schedule doesn't, or the schedule is for after the content (CUE=POST) and the date range isn't. |
| `SCHEDULE_DUPLICATE_ID` | ERROR | RFC 8216bis, June 2026 preview, Appendix H | A date range in a schedule has the ID of another one in the playlist or in a schedule. |
| `SCHEDULE_INVALID` | ERROR | RFC 8216bis, June 2026 preview, Appendix H | A Date Range Schedule isn't a JSON object with DATERANGES, or an entry lacks its CLASS or has not exactly one of START-DATE and X-SCHEDULE-OFFSET. |
| `SCHEDULE_LONG` | INFO | RFC 8216bis, June 2026 preview, Appendix H | A schedule has more than 200 date ranges, more than 10 problems or more than 1 MB, and only the first ones are listed. |
| `SCHEDULE_NESTED_TOO_DEEP` | WARNING | RFC 8216bis, June 2026 preview, Appendix H | Schedules are nested more than three levels deep. |
| `SCHEDULE_OUTSIDE` | WARNING | RFC 8216bis, June 2026 preview, Appendix H | A date range starts before or after the schedule that it is in, so players ignore it. |
| `SCHEDULE_UNREACHABLE` | ERROR | RFC 8216bis, June 2026 preview, Appendix H | A Date Range Schedule can't be loaded, so nothing in it is played. |

## Apple devices (`--profile apple`)

Only with `--profile apple`. These rules come from Apple's [HLS authoring specification](https://developer.apple.com/streaming/hls-authoring-specification-for-apple-devices.html), and the reference is the number of the rule there. What Apple requires is an ERROR, and what it recommends is a WARNING. A requirement that depends on something a stream doesn't tell is a WARNING or an INFO.

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `APPLE_AC3_MISSING` | WARNING | Apple 2.6 | There is Dolby Digital Plus audio but no Dolby Digital. Devices that support only the older one need both. |
| `APPLE_ACCESSIBILITY_NOT_SELECTED` | ERROR | Apple 2.13, 4.6 | An audio description, or subtitles for people who are deaf or hard of hearing, without AUTOSELECT=YES. Players then don't choose it for the people who need it. |
| `APPLE_ASPECT_RATIOS_DIFFER` | WARNING | Apple 1.33 | The variants have different aspect ratios, so the picture changes its shape when the quality changes. |
| `APPLE_ATTRIBUTE_MISSING` | ERROR | Apple 9.14, 9.15 | A variant has no AVERAGE-BANDWIDTH, or a video variant has no FRAME-RATE. |
| `APPLE_AUDIO_ONLY_VARIANT` | WARNING | Apple 9.20 (tvOS) | A stream with video has variants with only audio. Apple TV requires that there are none. |
| `APPLE_AUDIO_TRACKS` | ERROR | Apple 2.17 | A segment has more than one audio track. |
| `APPLE_BANDWIDTH_INACCURATE` | ERROR | Apple 1.26, 1.27 | In a VOD stream, the bitrate of the segments differs by more than 10% from BANDWIDTH (the peak) or AVERAGE-BANDWIDTH. Checked for all segments when they are byte ranges, whose sizes are in the playlist. |
| `APPLE_CAPTIONS_MISSING` | WARNING | Apple 4.1, 4.4 | A stream with video declares neither subtitles nor closed captions. |
| `APPLE_CELLULAR_VARIANT_MISSING` | INFO | Apple 9.21 (iOS) | No variant has a BANDWIDTH of 192 kbit/s or less, which Apple requires for delivery over cellular networks. |
| `APPLE_CONTENT_TYPE` | WARNING | Apple 10.4 | The server sends playlists or segments with a Content-Type that Apple doesn't recommend, such as application/octet-stream. |
| `APPLE_DELTA_UPDATES_MISSING` | WARNING | Apple 14.4 | A Low-Latency playlist is longer than two minutes but offers no delta updates (CAN-SKIP-UNTIL). |
| `APPLE_DISCONTINUITY_SEQUENCE_MISSING` | ERROR | Apple 8.17 | A live playlist has EXT-X-DISCONTINUITY but no EXT-X-DISCONTINUITY-SEQUENCE. |
| `APPLE_FAIRPLAY_IV` | WARNING | Apple 13.4 | A FairPlay key has an IV attribute. The key server sends the IV. |
| `APPLE_FAIRPLAY_METHOD` | ERROR | Apple 13.2 | A FairPlay key has a METHOD other than SAMPLE-AES. |
| `APPLE_FIRST_VARIANT` | INFO | Apple 1.32 | The first variant is far from 2000 kbit/s although a closer one exists. Players start with the first one. |
| `APPLE_FMP4_REQUIRED` | ERROR | Apple 1.5, 1.39, 2.25, 8.20 | HEVC, Dolby Vision, AV1, FLAC, Apple Lossless, xHE-AAC or APAC in segments without EXT-X-MAP. Apple devices play them in fragmented MP4 only. |
| `APPLE_FORCED_NOT_SELECTED` | WARNING | Apple 5.11 | Forced subtitles without AUTOSELECT=YES. |
| `APPLE_FRAME_RATE_TOO_HIGH` | ERROR | Apple 1.19 | A variant has more than 60 frames per second. |
| `APPLE_H264_MISSING` | WARNING | Apple 1.12, 6.14 | No variant, or no I-frame playlist, has H.264 video, which older devices need. |
| `APPLE_HDCP_LEVEL` | WARNING | Apple 13.5, 13.6 | A variant that is protected with FairPlay has no HDCP-LEVEL or a low one: TYPE-0 for HD, TYPE-1 for anything larger. |
| `APPLE_HDR_FRAME_RATE` | WARNING | Apple 1.20 | Every HDR variant has more than 30 frames per second. |
| `APPLE_IFRAMES_MISSING` | ERROR | Apple 6.1 | There are no I-frame playlists, so players can't show pictures while the viewer seeks. |
| `APPLE_IFRAMES_ONE_BITRATE` | WARNING | Apple 6.6 | There is only one I-frame playlist. |
| `APPLE_IFRAME_ATTRIBUTE_MISSING` | ERROR | Apple 9.3, 9.4 | EXT-X-I-FRAME-STREAM-INF has no CODECS or no RESOLUTION. |
| `APPLE_INDEPENDENT_SEGMENTS_MISSING` | ERROR / WARNING | Apple 9.11, 9.12 | EXT-X-INDEPENDENT-SEGMENTS is neither in the master playlist nor in all video playlists (ERROR), or only in the video playlists (WARNING). |
| `APPLE_KEY_FRAMES_RARE` | WARNING | Apple 1.13 | More than two seconds between key frames, measured in the segments. |
| `APPLE_LANGUAGE_MISSING` | ERROR | Apple 8.10 | An audio, subtitle or closed-caption rendition has no LANGUAGE. |
| `APPLE_LEVEL_ONLY_HIGH` | WARNING | Apple 1.3, 1.6 | All H.264 variants are above level 4.1, or all HEVC variants above level 4.0 in the Main tier, so some devices can't play any. |
| `APPLE_LEVEL_TOO_HIGH` | ERROR | Apple 1.3, 1.6, 1.9, 1.37 | A codec has a profile or level above what Apple devices support, such as H.264 above level 5.2 or HEVC above 5.1. |
| `APPLE_LIVE_DATE_MISSING` | ERROR | Apple 8.4 | A live playlist has no EXT-X-PROGRAM-DATE-TIME. |
| `APPLE_LIVE_WINDOW_SHORT` | ERROR / WARNING | Apple 8.11, 8.12 | A live playlist has fewer than six segments (ERROR) or less than 15 minutes (WARNING). |
| `APPLE_NO_USABLE_KEY` | ERROR | Apple 13.1, 13.2, 13.11 | An encrypted playlist has no key that Apple devices can use: only SAMPLE-AES-CTR, Widevine or PlayReady, for example. |
| `APPLE_ONE_BITRATE` | ERROR | Apple 9.9 | There is only one bitrate of video. |
| `APPLE_PARAMETER_SETS_IN_SAMPLES` | WARNING | Apple 1.10 | The codec is avc3, hev1 or dvhe. Use avc1, hvc1 or dvh1. |
| `APPLE_PEAK_TOO_HIGH` | WARNING | Apple 1.30 | In a VOD stream, BANDWIDTH is more than twice AVERAGE-BANDWIDTH. |
| `APPLE_PLAYLIST_NOT_COMPRESSED` | ERROR | Apple 10.1 | The server doesn't compress playlists. The analyzer requests the largest one again with Accept-Encoding: gzip. |
| `APPLE_PLAYLIST_TYPE_MISSING` | WARNING | Apple 8.6, 8.8 | A playlist has an end but no EXT-X-PLAYLIST-TYPE (VOD or EVENT). |
| `APPLE_REDIRECT` | ERROR | Apple 8.18 | The server redirects requests for playlists or segments. |
| `APPLE_SCORE_PARTIAL` | ERROR | Apple 9.19 | SCORE is on some variants but not on all, so players ignore it. |
| `APPLE_SDH_INCOMPLETE` | ERROR | Apple 4.5 | Subtitles have only one of the two CHARACTERISTICS for people who are deaf or hard of hearing. |
| `APPLE_SDR_MISSING` | ERROR | Apple 1.24, 6.16 | All variants, or all I-frame playlists, are HDR. |
| `APPLE_SEGMENT_START` | ERROR | Apple 7.4 | A video segment doesn't start with a key frame. |
| `APPLE_SKIP_DATERANGES_MISSING` | WARNING | Apple 14.5 | A playlist with delta updates and EXT-X-DATERANGE tags has no CAN-SKIP-DATERANGES=YES. |
| `APPLE_STABLE_IDS_MISSING` | INFO | Apple Content steering | With content steering, variants or renditions have no STABLE-VARIANT-ID or STABLE-RENDITION-ID, which downloads need. |
| `APPLE_STEERING_PATHWAY_MISSING` | WARNING | Apple 9.18 | EXT-X-CONTENT-STEERING has no PATHWAY-ID. |
| `APPLE_STEREO_AAC_MISSING` | ERROR | Apple 2.3 | The stream has audio but none in AAC, which every Apple device can play. |
| `APPLE_SURROUND_WITH_VIDEO` | ERROR | Apple 9.6 | Multichannel audio is in the same segments as the video. |
| `APPLE_TARGET_DURATION` | WARNING | Apple 7.5 | The target duration isn't 6 seconds. |
| `APPLE_TARGET_DURATIONS_DIFFER` | ERROR | Apple 5.6, 6.11, 8.2 | Audio and video playlists, or any playlists of a live stream, have different target durations. |
| `APPLE_TOP_RESOLUTION_ONCE` | WARNING | Apple 9.10 | An HD stream has only one variant in the highest resolution. |
| `APPLE_UHD_BITRATE` | WARNING | Apple 1.34 | All UHD variants need more than 15 Mbit/s. |
| `APPLE_VIDEO_CODEC` | ERROR | Apple 1.1 | The video codec isn't one that Apple devices play in HLS, such as VP9. |
| `APPLE_VIDEO_RANGE_MISSING` | ERROR | Apple 9.16 | The stream has HDR video, but not every variant and I-frame playlist has VIDEO-RANGE. |

## Security

These checks are passive: they only look at the playlists, keys and responses the analysis fetches anyway. They never send extra requests, try credentials or attack the server. Messages never repeat a secret they found.

| Code | Severity | Reference | Meaning |
|---|---|---|---|
| `SEC_CERT_EXPIRES_SOON` | WARNING |  | The TLS certificate expires within 14 days. |
| `SEC_COOKIE_NOT_PROTECTED` | WARNING |  | An access cookie (CloudFront-*, hdntl, a token) is set without Secure or HttpOnly. |
| `SEC_CORS_WILDCARD_CREDENTIALS` | WARNING |  | Access-Control-Allow-Origin: * is sent together with Access-Control-Allow-Credentials: true, which browsers reject. |
| `SEC_DANGEROUS_SCHEME` | WARNING | RFC 8216 §10 | A remote playlist uses file:, concat:, javascript: or a similar scheme, which makes players and media servers read local files or reach internal services. |
| `SEC_KEY_CACHEABLE` | INFO | RFC 8216 §10 | The decryption key is served without Cache-Control: no-store, so shared caches may keep it. |
| `SEC_KEY_IN_PLAYLIST` | WARNING | RFC 8216 §10 | The decryption key is embedded in the playlist as a data: URI. |
| `SEC_KEY_IV_REUSED` | INFO | RFC 8216 §5.2 | Several AES-128 segments share one key and one IV, so equal beginnings give equal ciphertext. |
| `SEC_KEY_OVER_HTTP` | WARNING | RFC 8216 §10 | A decryption key is delivered over plain http. |
| `SEC_KEY_PUBLIC` | WARNING | RFC 8216 §10 | The decryption key can be downloaded without a token or cookie. |
| `SEC_MIXED_CONTENT` | WARNING |  | An https playlist references http URIs, which browsers block. |
| `SEC_PARTLY_ENCRYPTED` | INFO |  | Some segments are not encrypted while others are. Normal for ads. |
| `SEC_PASSWORD_IN_URL` | WARNING |  | A URI contains user:password@. |
| `SEC_PLAYLIST_OVER_HTTP` | WARNING |  | A public playlist is served over plain http. |
| `SEC_PRIVATE_ADDRESS` | WARNING |  | A public playlist points at a private, loopback or internal host. |
| `SEC_REDIRECT_TO_HTTP` | WARNING |  | An https URL redirects to plain http. |
| `SEC_SECRET_IN_PLAYLIST` | WARNING |  | A line contains what looks like a private key, an API key or a password. |
| `SEC_TOKEN_EXPIRED` | WARNING |  | Signed URIs in the playlist have already expired. |
| `SEC_TOKEN_LONG_LIVED` | INFO |  | Signed URIs stay valid for more than 7 days. |
| `SEC_TOKEN_NOT_ENFORCED` | WARNING |  | The token in a URL has expired, but the server still returned the content. |
| `SEC_VARIANTS_PARTLY_ENCRYPTED` | WARNING |  | Some variants are encrypted and others are not, so the protection can be avoided. |

## What `--fix` corrects

`--fix DIR` writes corrected copies of playlists to a folder. It only touches a mistake that has one sensible correction: a line in the wrong place, a missing quote, a version that is too low. What takes a decision or a look at the media, such as a missing BANDWIDTH, stays in the report for you. In a live playlist, the target duration stays too, because it mustn't change. Each correction is checked: the playlist is validated again, and a correction that would bring a new problem is dropped.

These codes can be corrected, where the line leaves no doubt: `ATTRIBUTE_NOT_QUOTED`, `ATTRIBUTE_QUOTED`, `BOM`, `DEPRECATED_TAG`, `DISCONTINUITY_SEQUENCE_DUPLICATE`, `DISCONTINUITY_SEQUENCE_MISPLACED`, `ENDLIST_DUPLICATE`, `EXTINF_EXCEEDS_TARGET`, `INVALID_URI`, `KEY_INVALID_METHOD`, `KEY_NONE_WITH_ATTRIBUTES`, `LL_PART_INF_DUPLICATE`, `LL_SERVER_CONTROL_DUPLICATE`, `MEDIA_CLOSED_CAPTIONS_WITH_URI`, `MEDIA_DEFAULT_WITHOUT_AUTOSELECT`, `MEDIA_INVALID_AUTOSELECT`, `MEDIA_INVALID_DEFAULT`, `MEDIA_INVALID_FORCED`, `MEDIA_INVALID_TYPE`, `MEDIA_SEQUENCE_AFTER_SEGMENT`, `MEDIA_SEQUENCE_DUPLICATE`, `MISSING_EXTM3U`, `PLAYLIST_TYPE_DUPLICATE`, `PLAYLIST_TYPE_INVALID`, `PROGRAM_ID_REMOVED`, `START_INVALID_PRECISE`, `TARGETDURATION_DUPLICATE`, `TARGETDURATION_INVALID`, `TARGETDURATION_MISSING`, `VERSION_DUPLICATE`, `VERSION_INVALID`, `VERSION_TOO_LOW`, `VOD_WITHOUT_ENDLIST`, `WHITESPACE`.
