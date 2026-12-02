package ai.hlsanalyzer.playlist;

/** A playlist tag line such as {@code #EXT-X-TARGETDURATION:10}. {@code value} is null when there is no ':'. */
public record Tag(String name, String value, int line) {

  public AttributeList attributes() {
    return AttributeList.parse(value);
  }

  public boolean hasValue() {
    return value != null;
  }
}
