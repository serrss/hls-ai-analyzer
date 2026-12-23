package ai.hlsanalyzer.playlist;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Parses RFC 8216 playlists. Never throws on malformed input: structural problems are recorded on
 * the returned {@link Playlist} so {@code PlaylistValidator} can report them with line numbers.
 */
public final class PlaylistParser {

  private PlaylistParser() {}

  public static Playlist parse(String text, URI uri) {
    return parse(text, uri, null);
  }

  /**
   * @param imported the variables of the master playlist this one was found in, for EXT-X-DEFINE:IMPORT;
   *                 null when it was read on its own
   */
  public static Playlist parse(String text, URI uri, Map<String, String> imported) {
    String body = text == null ? "" : text;
    boolean bom = body.startsWith("﻿");
    if (bom) {
      body = body.substring(1);
    }
    List<String> lines = new ArrayList<>(Arrays.asList(body.split("\r?\n", -1)));
    if (!lines.isEmpty() && lines.get(lines.size() - 1).isEmpty()) {
      lines.remove(lines.size() - 1); // trailing newline
    }

    Playlist p = new Playlist(uri, lines);
    p.bom = bom;
    p.startsWithExtM3u = !lines.isEmpty() && Text.strip(lines.get(0)).equals("#EXTM3U");

    long mediaSequence = preScanMediaSequence(lines);
    Variables variables = new Variables(uri, imported);

    // Per-segment state (applies to the next URI only).
    Tag pendingExtinf = null;
    String pendingByteRange = null;
    int pendingByteRangeLine = 0;
    boolean pendingDiscontinuity = false;
    boolean pendingGap = false;
    String pendingProgramDateTime = null;
    // State that stays in effect until replaced.
    Key currentKey = null;
    List<Key> currentKeys = List.of();
    InitSection currentMap = null;
    // Byte-range continuation.
    String prevSegmentUri = null;
    Long prevRangeEnd = null;
    // Low-Latency HLS partial segments waiting for their parent segment's URI.
    List<Part> pendingParts = new ArrayList<>();
    // Master state.
    Tag pendingStreamInf = null;
    boolean tagsSinceStreamInf = false;

    boolean sawMasterTag = false;
    boolean sawMediaTag = false;
    long index = 0;

    for (int i = 0; i < lines.size(); i++) {
      int lineNo = i + 1;
      String raw = lines.get(i);
      if (hasControlChars(raw)) {
        p.controlCharLines.add(lineNo);
      }
      if (raw.indexOf('\t') >= 0) {
        p.tabLines.add(lineNo);
      }
      String line = Text.strip(raw);
      if (line.isEmpty()) {
        continue;
      }
      if (raw.startsWith(" ") || raw.endsWith(" ")) {
        p.whitespaceLines.add(lineNo);
      }

      if (line.startsWith("#EXT")) {
        int colon = line.indexOf(':');
        String name = colon < 0 ? line.substring(1) : line.substring(1, colon);
        String value = colon < 0 ? null : line.substring(colon + 1);
        if (value != null && !name.equals("EXTINF") && Playlist.isKnownTag(name)) {
          value = variables.substitute(value, lineNo);
        }
        Tag tag = new Tag(name, value, lineNo);
        p.tags.add(tag);
        if (Playlist.MASTER_TAGS.contains(name)) {
          sawMasterTag = true;
        }
        if (Playlist.MEDIA_TAGS.contains(name)) {
          sawMediaTag = true;
        }
        if (pendingStreamInf != null && !name.equals("EXT-X-STREAM-INF")) {
          tagsSinceStreamInf = true;
        }

        switch (name) {
          case "EXTINF" -> {
            if (pendingExtinf != null) {
              p.danglingExtinfLines.add(pendingExtinf.line());
            }
            pendingExtinf = tag;
          }
          case "EXT-X-DEFINE" -> variables.define(tag.attributes(), lineNo);
          case "EXT-X-BYTERANGE" -> {
            pendingByteRange = value;
            pendingByteRangeLine = lineNo;
          }
          case "EXT-X-DISCONTINUITY" -> pendingDiscontinuity = true;
          case "EXT-X-GAP" -> pendingGap = true;
          case "EXT-X-PROGRAM-DATE-TIME" -> pendingProgramDateTime = value;
          case "EXT-X-KEY" -> {
            currentKey = new Key(tag.attributes(), lineNo);
            currentKeys = inEffect(currentKeys, currentKey);
          }
          case "EXT-X-MAP" -> {
            AttributeList a = tag.attributes();
            String mapUri = a.getOrNull("URI");
            URI resolved = Uris.resolve(uri, mapUri);
            if (mapUri != null && resolved == null) {
              p.invalidUriLines.add(lineNo);
            }
            ByteRange br = a.get("BYTERANGE").flatMap(ByteRange::parse)
                .map(r -> r.offset() == null ? r.withResolvedOffset(0L) : r).orElse(null);
            currentMap = new InitSection(a, mapUri, resolved, br, lineNo, currentKey);
          }
          case "EXT-X-STREAM-INF" -> {
            if (pendingStreamInf != null) {
              p.danglingStreamInfLines.add(pendingStreamInf.line());
            }
            pendingStreamInf = tag;
            tagsSinceStreamInf = false;
          }
          case "EXT-X-I-FRAME-STREAM-INF" -> {
            AttributeList a = tag.attributes();
            URI resolved = Uris.resolve(uri, a.getOrNull("URI"));
            if (a.has("URI") && resolved == null) {
              p.invalidUriLines.add(lineNo);
            }
            p.iFrameVariants.add(new IFrameVariant(a, lineNo, resolved));
          }
          case "EXT-X-MEDIA" -> {
            AttributeList a = tag.attributes();
            URI resolved = Uris.resolve(uri, a.getOrNull("URI"));
            if (a.has("URI") && resolved == null) {
              p.invalidUriLines.add(lineNo);
            }
            p.renditions.add(new Rendition(a, lineNo, resolved));
          }
          case "EXT-X-SESSION-KEY" -> p.sessionKeys.add(new Key(tag.attributes(), lineNo));
          case "EXT-X-PART" -> {
            AttributeList a = tag.attributes();
            String partUri = a.getOrNull("URI");
            URI resolved = Uris.resolve(uri, partUri);
            if (partUri != null && resolved == null) {
              p.invalidUriLines.add(lineNo);
            }
            Double duration = a.get("DURATION").map(PlaylistParser::parseDuration).orElse(null);
            pendingParts.add(new Part(a, lineNo, partUri, resolved, duration, "YES".equals(a.getOrNull("INDEPENDENT")),
                "YES".equals(a.getOrNull("GAP")), null));
          }
          case "EXT-X-PRELOAD-HINT", "EXT-X-RENDITION-REPORT" -> {
            String hintUri = tag.attributes().getOrNull("URI");
            if (hintUri != null && Uris.resolve(uri, hintUri) == null) {
              p.invalidUriLines.add(lineNo);
            }
          }
          case "EXT-X-SKIP" -> {
            // A delta update replaces the oldest segments with EXT-X-SKIP; the segments that follow
            // keep their real media sequence numbers.
            Long skipped = Playlist.parseLong(tag.attributes().getOrNull("SKIPPED-SEGMENTS"));
            if (skipped != null && skipped >= 0) {
              p.skippedSegments += skipped;
              index += skipped;
            }
          }
          default -> {
            // other tags are only recorded
          }
        }
        continue;
      }
      if (line.startsWith("#")) {
        continue; // comment
      }

      // A URI line.
      line = variables.substitute(line, lineNo);
      URI resolved = Uris.resolve(uri, line);
      if (resolved == null) {
        p.invalidUriLines.add(lineNo);
      }
      if (pendingStreamInf != null) {
        p.variants.add(new Variant(pendingStreamInf.attributes(), pendingStreamInf.line(), line, resolved,
            lineNo, tagsSinceStreamInf));
        pendingStreamInf = null;
        tagsSinceStreamInf = false;
        continue;
      }

      Double duration = null;
      String durationText = null;
      String title = null;
      Integer extinfLine = null;
      if (pendingExtinf != null) {
        extinfLine = pendingExtinf.line();
        String v = pendingExtinf.value() == null ? "" : pendingExtinf.value();
        int comma = v.indexOf(',');
        durationText = Text.strip(comma < 0 ? v : v.substring(0, comma));
        title = comma < 0 ? null : v.substring(comma + 1);
        duration = parseDuration(durationText);
      }

      ByteRange byteRange = null;
      if (pendingByteRange != null) {
        byteRange = ByteRange.parse(pendingByteRange).orElse(null);
        if (byteRange != null && byteRange.offset() == null) {
          Long continued = line.equals(prevSegmentUri) ? prevRangeEnd : null;
          byteRange = byteRange.withResolvedOffset(continued);
        }
      }
      prevSegmentUri = line;
      prevRangeEnd = byteRange != null && byteRange.resolvedOffset() != null
          ? byteRange.resolvedOffset() + byteRange.length() : null;

      if (p.firstSegmentLine == null) {
        p.firstSegmentLine = lineNo;
      }
      int segmentIndex = p.segments.size();
      for (Part part : pendingParts) {
        p.parts.add(part.withParent(segmentIndex));
      }
      pendingParts.clear();
      p.segments.add(new MediaSegment(mediaSequence + index++, lineNo, line, resolved, duration, durationText,
          extinfLine, title, byteRange, pendingDiscontinuity, pendingGap, currentKey, currentMap,
          pendingProgramDateTime, currentKeys));
      pendingExtinf = null;
      pendingByteRange = null;
      pendingDiscontinuity = false;
      pendingGap = false;
      pendingProgramDateTime = null;
    }

    if (pendingExtinf != null) {
      p.danglingExtinfLines.add(pendingExtinf.line());
    } else if (pendingByteRange != null) {
      p.danglingByteRangeLine = pendingByteRangeLine;
    }
    p.parts.addAll(pendingParts); // parts of the segment still being produced
    if (pendingStreamInf != null) {
      p.danglingStreamInfLines.add(pendingStreamInf.line());
    }

    p.setVariables(variables);

    if (sawMasterTag) {
      p.type = Playlist.Type.MASTER;
      p.mixed = sawMediaTag;
      // URI lines not owned by an EXT-X-STREAM-INF are stray in a master playlist.
      p.segments.forEach(s -> p.strayUriLines.add(s.line()));
      p.segments.clear();
      p.parts.clear();
      p.firstSegmentLine = null;
    } else if (sawMediaTag || !p.segments.isEmpty()) {
      p.type = Playlist.Type.MEDIA;
    }
    return p;
  }

  /** Keys for the same segments, each for another system. Real streams have three or four. */
  private static final int MAX_KEYS = 32;

  /** RFC 8216 §4.3.2.4: a key applies until the next one with the same KEYFORMAT, or until METHOD=NONE. */
  private static List<Key> inEffect(List<Key> before, Key key) {
    if ("NONE".equals(key.method())) {
      return List.of();
    }
    String format = key.attributes().get("KEYFORMAT").orElse("identity");
    List<Key> out = new ArrayList<>();
    for (Key k : before) {
      if (!k.attributes().get("KEYFORMAT").orElse("identity").equals(format)) {
        out.add(k);
      }
    }
    out.add(key);
    return List.copyOf(out.subList(Math.max(0, out.size() - MAX_KEYS), out.size()));
  }

  private static long preScanMediaSequence(List<String> lines) {
    for (String l : lines) {
      String s = Text.strip(l);
      if (s.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
        String v = Text.strip(s.substring("#EXT-X-MEDIA-SEQUENCE:".length()));
        if (AttributeList.isDecimalInteger(v)) {
          try {
            return Long.parseLong(v);
          } catch (NumberFormatException e) {
            return 0;
          }
        }
        return 0;
      }
    }
    return 0;
  }

  /** Parses an EXTINF duration (decimal-integer or decimal-floating-point); null when malformed. */
  static Double parseDuration(String text) {
    if (text == null || !text.matches("\\d+(\\.\\d+)?")) {
      return null;
    }
    try {
      return Double.parseDouble(text);
    } catch (NumberFormatException e) {
      return null;
    }
  }

  /** RFC 8216 §4.1: no control characters other than CR and LF. TAB is tracked separately. */
  private static boolean hasControlChars(String s) {
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if ((c <= 0x1F && c != '\r' && c != '\n' && c != '\t') || (c >= 0x7F && c <= 0x9F)) {
        return true;
      }
    }
    return false;
  }
}
