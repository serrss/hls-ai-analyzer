package ai.hlsanalyzer.playlist;

/** An EXT-X-KEY (or EXT-X-SESSION-KEY) tag. */
public record Key(AttributeList attributes, int line) {

  public String method() {
    return attributes.getOrNull("METHOD");
  }

  public String uri() {
    return attributes.getOrNull("URI");
  }
}
