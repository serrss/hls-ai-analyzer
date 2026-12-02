package ai.hlsanalyzer;

/** The tool version, read from the jar manifest (set by the build). */
public final class Version {

  private Version() {}

  public static String get() {
    String v = Version.class.getPackage().getImplementationVersion();
    return v == null ? "dev" : v;
  }
}
