/*
 * Copyright (C) 2026 cribro contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.cribrodev;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The text of the working tree's sources, read as UTF-8 and kept, so each file is read on its
 * first lookup only.
 *
 * <p>The report quotes a line beside its counters, so that the reader sees the code to test without
 * opening the file, and reads the same text to decide whether the line carries an ignore marker.
 * Whether a line holds code is decided from its {@link #lenient} text. The build and the PIT
 * process both read the text through this class, so the class depends on nothing but the JDK.
 */
public final class SourceLines {

  private final File repositoryRoot;

  private final Map<String, Text> byPath = new HashMap<>();

  /** The lines of one file, and whether every byte of it decoded as UTF-8. */
  private static final class Text {
    static final Text NONE = new Text(List.of(), false);

    final List<String> lines;
    final boolean decoded;

    Text(List<String> lines, boolean decoded) {
      this.lines = lines;
      this.decoded = decoded;
    }

    String line(int number) {
      return number >= 1 && number <= lines.size() ? lines.get(number - 1) : "";
    }
  }

  private SourceLines(File repositoryRoot) {
    this.repositoryRoot = repositoryRoot;
  }

  /** Returns the text of the files under the given repository, each read as it is asked for. */
  public static SourceLines under(File repositoryRoot) {
    return new SourceLines(repositoryRoot);
  }

  /**
   * Returns one line as the working tree holds it, or an empty string where there is no such line.
   *
   * <p>A file this JVM cannot read or decode, and a number past the end of the file, both give an
   * empty string. The counters beside the quote are the report's subject, so a line that cannot be
   * quoted is still reported, without its text.
   *
   * @param path repository-relative path, as a git diff spells it
   * @param number 1-based line number, as JaCoCo numbers lines
   */
  String get(String path, int number) {
    Text text = text(path);
    return text.decoded ? text.line(number) : "";
  }

  /**
   * Returns every line of a file as the working tree holds it, or no line where the file cannot be
   * read or decoded, as {@link #get} treats it.
   *
   * @param path repository-relative path, as a git diff spells it
   */
  List<String> lines(String path) {
    Text text = text(path);
    return text.decoded ? text.lines : List.of();
  }

  /**
   * Returns one line with each byte sequence that is not UTF-8 replaced by {@code U+FFFD}, or an
   * empty string where the file cannot be read or has no such line.
   *
   * <p>A file in another charset that encodes each ASCII character as its single ASCII byte, such
   * as ISO-8859-1 or windows-1252, keeps its ASCII characters this way, which is all a reader of
   * braces, separators, and keywords needs. A UTF-16 file does not.
   *
   * @param path repository-relative path, as a git diff spells it
   * @param number 1-based line number
   */
  public String lenient(String path, int number) {
    return text(path).line(number);
  }

  private Text text(String path) {
    return byPath.computeIfAbsent(path, this::read);
  }

  private Text read(String path) {
    Path file;
    try {
      file = repositoryRoot.toPath().resolve(path);
    } catch (InvalidPathException e) {
      return Text.NONE;
    }
    try {
      return new Text(Files.readAllLines(file), true);
    } catch (CharacterCodingException e) {
      try (BufferedReader reader =
          new BufferedReader(
              new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8))) {
        return new Text(reader.lines().collect(Collectors.toList()), false);
      } catch (IOException | UncheckedIOException again) {
        return Text.NONE;
      }
    } catch (IOException e) {
      return Text.NONE;
    }
  }

  /**
   * Returns the path as the reader would type it: relative to the repository, with {@code /}
   * between the names on every platform, as git prints paths.
   */
  public static String relativize(File repository, File file) {
    Path relative = relativeTo(repository, file);
    String path =
        relative != null
            ? relative.toString()
            : file.toPath().toAbsolutePath().normalize().toString();
    return path.replace(File.separatorChar, '/');
  }

  /**
   * Returns {@code file} relative to {@code directory}, or null where it lies outside.
   *
   * <p>Where the two paths as given do not nest, their real paths are compared, with symbolic
   * links and, on Windows, short names resolved. On Windows, Maven names each module of a reactor
   * by its canonical path, which spells out a short name such as {@code RUNNER~1} in full, while
   * the directory Maven started in, and the repository found above it, keep the form the shell
   * gave.
   */
  public static Path relativeTo(File directory, File file) {
    Path root = directory.toPath().toAbsolutePath().normalize();
    Path target = file.toPath().toAbsolutePath().normalize();
    if (target.startsWith(root)) {
      return root.relativize(target);
    }
    try {
      Path realRoot = realPath(root);
      Path realTarget = realPath(target);
      return realTarget.startsWith(realRoot) ? realRoot.relativize(realTarget) : null;
    } catch (IOException e) {
      return null;
    }
  }

  /** Returns the real path of {@code path}'s nearest existing ancestor, with the rest appended. */
  private static Path realPath(Path path) throws IOException {
    Path existing = path;
    while (existing != null && !Files.exists(existing)) {
      existing = existing.getParent();
    }
    return existing == null ? path : existing.toRealPath().resolve(existing.relativize(path));
  }
}
