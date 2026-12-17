// Small file helpers the Kotlin standard library used to give (readText, writeText, copyTo,
// deleteRecursively): the shell is Java against android.jar alone.
package dev.nodeapk.shell;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

final class Io {
  private Io() {}

  static String read(File file) throws IOException {
    return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
  }

  // not InputStream.readAllBytes: Android has it from API 33 only
  static String read(InputStream input) throws IOException {
    try (InputStream in = input) {
      java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
      byte[] buffer = new byte[16 * 1024];
      for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
      return out.toString("UTF-8");
    }
  }

  static void write(File file, String text) throws IOException {
    Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
  }

  static void copy(InputStream input, File to) throws IOException {
    try (InputStream in = input; OutputStream out = new FileOutputStream(to)) {
      byte[] buffer = new byte[64 * 1024];
      for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
    }
  }

  static void deleteRecursively(File file) {
    File[] children = file.listFiles();
    if (children != null) for (File child : children) deleteRecursively(child);
    file.delete();
  }
}
