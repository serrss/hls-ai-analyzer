package ai.hlsanalyzer.probe;

import ai.hlsanalyzer.probe.Mp4Samples.Sample;
import ai.hlsanalyzer.probe.Mp4Samples.Track;
import ai.hlsanalyzer.validate.Finding;
import ai.hlsanalyzer.validate.Severity;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/** Checks IMSC subtitles: TTML documents in fragmented MP4 (RFC 8216bis §3.1.5, MPEG-4 part 30). */
final class Imsc {

  static final String FORMAT = "imsc";
  private static final String REFERENCE = "RFC 8216bis §3.1.5";
  private static final String TT = "http://www.w3.org/ns/ttml";
  private static final String PARAMETER = TT + "#parameter";
  private static final String SMPTE = "http://www.smpte-ra.org/schemas/2052-1/";
  private static final String XML = "http://www.w3.org/XML/1998/namespace";
  /** Documents to read in one segment. Most have one. */
  private static final int MAX_DOCUMENTS = 50;
  /** Of names in one message. */
  private static final int MAX_NAMES = 5;
  /** Times are rounded in the file and in its container, in seconds. */
  private static final double ROUNDING = 0.1;
  private static final Pattern CLOCK = Pattern.compile("(\\d{2,9}):([0-5]\\d):([0-5]\\d|60)(?:(\\.\\d{1,9})|:(\\d{2,9})(?:\\.\\d{1,9})?)?");
  private static final Pattern OFFSET = Pattern.compile("(\\d{1,15}(?:\\.\\d{1,9})?)(h|ms|m|s|f|t)");

  /** When an element is shown, in seconds. A document that says nothing is shown for as long as its sample. */
  private record Span(double from, double to) {
    static final Span ALWAYS = new Span(0, Double.POSITIVE_INFINITY);
  }

  /** Something is wrong with the document as a whole. */
  private static final class Unusable extends Exception {
    private static final long serialVersionUID = 1L;

    Unusable(String message) {
      super(message);
    }
  }

  private final Set<String> defined = new HashSet<>();
  private final Set<String> used = new LinkedHashSet<>();
  private final List<Span> texts = new ArrayList<>();
  /** What each of {@link #texts} says. */
  private final List<String> words = new ArrayList<>();
  private double frameRate = 30;
  private double tickRate;
  private boolean pictures;
  /** Whether a time can't be read, or depends on the element before it. */
  private boolean unknownTimes;
  private String wrongTime;

  private Imsc() {}

  /** The track with the subtitles, or null when the file has none of this kind. */
  static Track track(byte[] init) {
    return init == null ? null : new Mp4Samples(init, new byte[0]).tracks().stream().filter(t -> t.format().equals("stpp")).findFirst().orElse(null);
  }

  /** Returns when the subtitles are shown on the timeline of the media, or null when there are none or it isn't known. */
  static WebVtt.Cues check(byte[] init, byte[] data, String uri, List<Finding> findings) {
    Mp4Samples file = new Mp4Samples(init, data);
    Track track = track(init);
    int count = 0;
    double first = Double.MAX_VALUE;
    double last = 0;
    boolean known = true;
    Set<String> reported = new HashSet<>();
    for (Sample s : file.of(track).stream().filter(s -> s.to() > s.from()).limit(MAX_DOCUMENTS).toList()) {
      double from = s.shown() / (double) track.timescale();
      double to = from + s.duration() / (double) track.timescale();
      Imsc document = new Imsc();
      try {
        document.read(Arrays.copyOfRange(data, s.from(), s.to()));
      } catch (Unusable | XMLStreamException e) {
        if (reported.add("IMSC_INVALID")) {
          findings.add(new Finding(Severity.ERROR, "IMSC_INVALID", "Players can't read these IMSC subtitles: " + (e instanceof XMLStreamException x
              ? "the XML is broken" + (x.getLocation() == null ? "" : " in line " + x.getLocation().getLineNumber()) : e.getMessage()) + ".", uri, null, REFERENCE));
        }
        known = false;
        continue;
      }
      document.report(uri, reported, findings);
      if (document.unknownTimes) {
        known = false;
        continue;
      }
      if (!document.fits(from, to, uri, reported, findings)) {
        known = false;
      }
      for (Span t : document.texts) {
        count++;
        first = Math.min(first, Math.max(from, t.from()));
        last = Math.max(last, Math.min(to, t.to()));
      }
    }
    return count == 0 || !known || last < first ? null : new WebVtt.Cues(count, first, last, FORMAT);
  }

  /** What the subtitles of a segment say, and when. */
  static SubtitleText text(byte[] init, byte[] data) {
    List<SubtitleText.Cue> cues = new ArrayList<>();
    String problem = null;
    Track track = track(init);
    for (Sample s : new Mp4Samples(init, data).of(track).stream().filter(s -> s.to() > s.from()).limit(MAX_DOCUMENTS).toList()) {
      double from = s.shown() / (double) track.timescale();
      double to = from + s.duration() / (double) track.timescale();
      Imsc document = new Imsc();
      try {
        document.read(Arrays.copyOfRange(data, s.from(), s.to()));
      } catch (Unusable | XMLStreamException e) {
        continue; // players can't read it, either
      }
      if (document.pictures && document.texts.isEmpty()) {
        problem = "they are pictures";
      } else if (document.unknownTimes && !document.texts.isEmpty()) {
        problem = "their times are written in a way that isn't supported here";
      }
      for (int i = 0; i < document.texts.size() && !document.unknownTimes; i++) {
        double start = Math.max(from, document.texts.get(i).from());
        double end = Math.min(to, document.texts.get(i).to());
        if (end > start) {
          cues.add(new SubtitleText.Cue(start, end, document.words.get(i)));
        }
      }
    }
    return new SubtitleText(0.0, cues, problem);
  }

  private void report(String uri, Set<String> reported, List<Finding> findings) {
    if (pictures && reported.add("IMSC_IMAGE_PROFILE")) {
      findings.add(new Finding(Severity.WARNING, "IMSC_IMAGE_PROFILE", "These subtitles are pictures (the IMSC Image Profile). HLS allows only the Text "
          + "Profile, and players that follow it show nothing.", uri, null, REFERENCE));
    }
    if (wrongTime != null && reported.add("IMSC_TIME_INVALID")) {
      findings.add(new Finding(Severity.WARNING, "IMSC_TIME_INVALID", "\"" + wrongTime + "\" is not a time in TTML. It must look like 00:01:02.500, 62.5s or "
          + "1860f. Players show the text at the wrong time or not at all.", uri, null, "TTML2 §12.3"));
    }
    List<String> missing = used.stream().filter(n -> !defined.contains(n)).toList();
    if (!missing.isEmpty() && reported.add("IMSC_STYLE_UNDEFINED")) {
      findings.add(new Finding(Severity.WARNING, "IMSC_STYLE_UNDEFINED", "The subtitles use " + (missing.size() == 1 ? "a style or region that this "
          + "segment doesn't define: " : missing.size() + " styles or regions that this segment doesn't define: ") + String.join(", ", missing.stream()
          .limit(MAX_NAMES).map(Imsc::shorten).toList()) + (missing.size() > MAX_NAMES ? " and more" : "") + ". Each segment must have all that it uses, because players can "
          + "start with any of them.", uri, null, REFERENCE));
    }
  }

  /** Text that belongs to another time than its sample is never shown. */
  private boolean fits(double from, double to, String uri, Set<String> reported, List<Finding> findings) {
    if (texts.isEmpty() || to <= from || texts.stream().anyMatch(t -> t.to() > from - ROUNDING && t.from() < to + ROUNDING)) {
      return true;
    }
    if (reported.add("IMSC_TIMES_OUTSIDE")) {
      double a = texts.stream().mapToDouble(Span::from).min().orElse(0);
      double b = texts.stream().mapToDouble(Span::to).max().orElse(0);
      boolean relative = a >= 0 && b <= to - from + ROUNDING;
      findings.add(new Finding(Severity.WARNING, "IMSC_TIMES_OUTSIDE", String.format(Locale.ROOT, "This part of the subtitles plays from %.1fs to %.1fs on the "
          + "media timeline, but the times in it are %.1fs to %.1fs%s. Players that follow the specification show nothing.", from, to, a, b, relative
          ? ", as if the timeline started with the segment" : ""), uri, null, REFERENCE));
    }
    return false;
  }

  // ---------------------------------------------------------------- the document

  private void read(byte[] document) throws Unusable, XMLStreamException {
    XMLInputFactory factory = XMLInputFactory.newFactory();
    // The file comes from anywhere: it must not make this program load anything or grow without end.
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    XMLStreamReader x = factory.createXMLStreamReader(new StringReader(text(document)));
    String encoding = x.getCharacterEncodingScheme();
    if (encoding != null && !encoding.equalsIgnoreCase("UTF-8") && !encoding.equalsIgnoreCase("US-ASCII")) {
      throw new Unusable("the text is not UTF-8");
    }
    Deque<Span> times = new ArrayDeque<>(List.of(Span.ALWAYS));
    int paragraph = 0; // how deep the reader is inside of a paragraph
    Span shown = null;
    StringBuilder text = new StringBuilder();
    boolean root = true;
    while (x.hasNext()) {
      int event = x.next();
      if (event == XMLStreamConstants.DTD) {
        throw new Unusable("it has a document type definition, which TTML doesn't allow");
      }
      if (event == XMLStreamConstants.START_ELEMENT) {
        boolean tt = TT.equals(x.getNamespaceURI());
        if (root) {
          if (!tt || !x.getLocalName().equals("tt")) {
            throw new Unusable("the document is not TTML, but <" + shorten(x.getLocalName()) + ">" + (x.getLocalName().equals("tt")
                ? " in another namespace than " + TT : ""));
          }
          root = false;
          parameters(x);
        }
        element(x, tt);
        times.push(tt ? time(x, times.peek()) : times.peek());
        paragraph += paragraph > 0 || tt && x.getLocalName().equals("p") ? 1 : 0;
        text.append(tt && paragraph > 0 && x.getLocalName().equals("br") ? "\n" : "");
      } else if (event == XMLStreamConstants.END_ELEMENT) {
        times.pop();
        if (paragraph > 0 && --paragraph == 0 && shown != null) {
          texts.add(shown);
          words.add(text.toString().lines().map(String::strip).filter(l -> !l.isEmpty()).collect(Collectors.joining("\n")));
          shown = null;
        }
        if (paragraph == 0) {
          text.setLength(0);
        }
      } else if ((event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA) && paragraph > 0) {
        if (!x.getText().isBlank()) {
          Span now = times.peek();
          shown = shown == null ? now : new Span(Math.min(shown.from(), now.from()), Math.max(shown.to(), now.to()));
        }
        text.append(x.getText().replaceAll("\\s+", " ")); // also the space between two spans
      }
    }
  }

  /** The parser would print its own message about bytes that aren't UTF-8. */
  private static String text(byte[] document) throws Unusable {
    try {
      String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(document)).toString();
      if (text.indexOf('\0') < 0) {
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
      }
    } catch (CharacterCodingException e) {
      // the same as UTF-16, which is full of zeros
    }
    throw new Unusable("the text is not UTF-8");
  }

  private void parameters(XMLStreamReader x) {
    Double rate = number(x.getAttributeValue(PARAMETER, "frameRate"));
    frameRate = rate == null ? 30 : rate;
    String multiplier = x.getAttributeValue(PARAMETER, "frameRateMultiplier");
    if (multiplier != null) {
      String[] parts = multiplier.strip().split("[ :]+");
      Double a = number(parts[0]);
      Double b = parts.length > 1 ? number(parts[1]) : Double.valueOf(1);
      frameRate *= a == null || b == null ? 1 : a / b;
    }
    Double ticks = number(x.getAttributeValue(PARAMETER, "tickRate"));
    tickRate = ticks != null ? ticks : rate == null ? 1 : frameRate;
    String profile = x.getAttributeValue(PARAMETER, "profile") + " " + x.getAttributeValue(PARAMETER, "contentProfiles");
    pictures = profile.contains("/image");
  }

  /** A number above 0, or null. */
  private static Double number(String s) {
    return s == null || !s.strip().matches("\\d{1,9}(\\.\\d{1,9})?") || Double.parseDouble(s.strip()) == 0 ? null : (Double) Double.parseDouble(s.strip());
  }

  private void element(XMLStreamReader x, boolean tt) {
    for (int i = 0; i < x.getAttributeCount(); i++) {
      String space = x.getAttributeNamespace(i);
      String name = x.getAttributeLocalName(i);
      if (XML.equals(space) && name.equals("id")) {
        defined.add(x.getAttributeValue(i));
      } else if (space != null && space.startsWith(SMPTE) && name.equals("backgroundImage")) {
        pictures = true;
      } else if (tt && (space == null || space.isEmpty()) && (name.equals("style") || name.equals("region"))) {
        Arrays.stream(x.getAttributeValue(i).strip().split("\\s+")).filter(n -> !n.isEmpty()).forEach(used::add);
      }
    }
  }

  private Span time(XMLStreamReader x, Span parent) {
    if (Set.of("region", "style", "set", "metadata").contains(x.getLocalName())) {
      return parent; // when these change says nothing about the text
    }
    unknownTimes |= "seq".equals(x.getAttributeValue(null, "timeContainer"));
    Double begin = seconds(x.getAttributeValue(null, "begin"));
    Double end = seconds(x.getAttributeValue(null, "end"));
    Double duration = seconds(x.getAttributeValue(null, "dur"));
    double from = parent.from() + (begin == null ? 0 : begin);
    double to = Math.min(parent.to(), Math.min(end == null ? Double.POSITIVE_INFINITY : parent.from() + end, duration == null ? Double.POSITIVE_INFINITY
        : from + duration));
    return new Span(from, to);
  }

  private Double seconds(String time) {
    if (time == null) {
      return null;
    }
    String t = time.strip();
    Matcher clock = CLOCK.matcher(t);
    if (clock.matches()) {
      return Long.parseLong(clock.group(1)) * 3600.0 + Integer.parseInt(clock.group(2)) * 60 + Integer.parseInt(clock.group(3))
          + (clock.group(4) != null ? Double.parseDouble("0" + clock.group(4)) : clock.group(5) != null ? Long.parseLong(clock.group(5)) / frameRate : 0);
    }
    Matcher offset = OFFSET.matcher(t);
    if (offset.matches()) {
      double n = Double.parseDouble(offset.group(1));
      return switch (offset.group(2)) {
        case "h" -> n * 3600;
        case "m" -> n * 60;
        case "s" -> n;
        case "ms" -> n / 1000;
        case "f" -> n / frameRate;
        default -> n / tickRate;
      };
    }
    unknownTimes = true;
    wrongTime = wrongTime == null ? shorten(t) : wrongTime;
    return null;
  }

  private static String shorten(String s) {
    return s.length() <= 60 ? s : s.substring(0, 57) + "...";
  }
}
