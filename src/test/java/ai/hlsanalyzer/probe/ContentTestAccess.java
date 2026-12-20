package ai.hlsanalyzer.probe;

/** Makes a {@link Content} from what ffmpeg would leave behind, for tests in other packages. */
public final class ContentTestAccess {

  private ContentTestAccess() {}

  /**
   * @param log    what ffmpeg printed
   * @param pixels its small gray pictures, or null when there is no video
   * @param audio  whether there is sound
   */
  public static Content decoded(String log, byte[] pixels, boolean audio) {
    return Ffmpeg.content(log, pixels == null ? new byte[0] : pixels, new byte[0], audio, false);
  }
}
