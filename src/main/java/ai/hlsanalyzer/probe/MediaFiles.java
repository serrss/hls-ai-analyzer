package ai.hlsanalyzer.probe;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Keeps the checked segments until all qualities are there, because their pictures are compared with each other. */
public final class MediaFiles implements AutoCloseable {

  private record Key(URI playlist, long sequence) {}

  private final Map<Key, Path> files = new ConcurrentHashMap<>();
  private Path folder;

  /** Takes {@code file} away from where it is. */
  synchronized void keep(URI playlist, long sequence, Path file) throws IOException {
    if (playlist == null) {
      return;
    }
    if (folder == null) {
      folder = Files.createTempDirectory("hls-analyzer-media");
      folder.toFile().deleteOnExit(); // when the user cancels
    }
    Path kept = Files.move(file, folder.resolve("s" + files.size()), StandardCopyOption.REPLACE_EXISTING);
    kept.toFile().deleteOnExit();
    Path old = files.putIfAbsent(new Key(playlist, sequence), kept);
    if (old != null) {
      Files.deleteIfExists(kept);
    }
  }

  /** Null when it wasn't kept, for example because it is encrypted or has no picture. */
  public Path get(URI playlist, long sequence) {
    return playlist == null ? null : files.get(new Key(playlist, sequence));
  }

  @Override
  public synchronized void close() {
    files.clear();
    Ffmpeg.delete(folder);
    folder = null;
  }
}
