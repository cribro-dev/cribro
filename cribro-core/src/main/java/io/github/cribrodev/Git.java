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

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * Runs git as a child process in one repository, once per argument list.
 *
 * <p>Every command and every diff is kept for the life of the instance, so that the reports of one
 * build can share that snapshot across modules. Gradle reports share a build service and Maven
 * goals share the instance in the session's data. Instances are safe for concurrent use.
 */
public final class Git {

  private static final Pattern HEAD_SIGNATURE =
      Pattern.compile("ref:[\\t\\n\\x0B\\f\\r ]*refs/|[0-9a-fA-F]{40}");

  private static final long DISCOVERY_TIMEOUT_SECONDS = 5;
  private static final Set<String> REPOSITORY_SELECTORS = Set.of(
      "GIT_DIR", "GIT_WORK_TREE", "GIT_COMMON_DIR", "GIT_INDEX_FILE", "GIT_OBJECT_DIRECTORY",
      "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_SHALLOW_FILE", "GIT_NAMESPACE",
      "GIT_GRAFT_FILE", "GIT_REPLACE_REF_BASE", "GIT_NO_REPLACE_OBJECTS",
      "GIT_IMPLICIT_WORK_TREE", "GIT_PREFIX",
      "GIT_CEILING_DIRECTORIES", "GIT_DISCOVERY_ACROSS_FILESYSTEM",
      "GIT_CONFIG", "GIT_CONFIG_COUNT", "GIT_CONFIG_PARAMETERS");
  private static final Pattern CORE_SECTION = Pattern.compile("(?i)\\[core]\\s*(?:[#;].*)?");
  private static final Pattern BARE_SETTING =
      Pattern.compile("(?i)bare(?:\\s*=\\s*(\"[^\"]*\"|[^\\s#;]*))?\\s*(?:[#;].*)?");

  /** What one git command printed. */
  private static final class Output {
    /** The trimmed standard output, or null where git reported failure. */
    final String value;

    final String stdout;

    /** The trimmed standard error, which is what a failure has to report. */
    final String error;

    Output(boolean success, String stdout, String error) {
      this.value = success ? stdout : null;
      this.stdout = stdout;
      this.error = error;
    }
  }

  private final File commandDirectory;
  private final File repositoryRoot;
  private final Map<String, String> environment;
  private final String discoveryFailure;
  private final Map<List<String>, Output> outputs = new ConcurrentHashMap<>();
  private final Map<Optional<String>, Optional<ChangedLines>> diffs = new ConcurrentHashMap<>();

  /** Runs git with the environment {@link System#getenv()} returns when the instance is built. */
  public Git(File repositoryRoot) {
    this(repositoryRoot, System.getenv());
  }

  /**
   * Runs git with the given environment variables and no others, whatever the native environment
   * of this process holds.
   */
  Git(File repositoryRoot, Map<String, String> environment) {
    this(repositoryRoot, repositoryRoot, environment, null);
  }

  /** Runs Git in the selected command directory and reads changed files from its work tree. */
  public Git(WorkTree workTree) {
    this(workTree, System.getenv());
  }

  Git(WorkTree workTree, Map<String, String> environment) {
    this(workTree.commandDirectory(), workTree.root(), checkoutEnvironment(environment),
        workTree.discoveryFailure);
  }

  private Git(File commandDirectory, File repositoryRoot, Map<String, String> environment,
      String discoveryFailure) {
    this.commandDirectory = commandDirectory;
    this.repositoryRoot = repositoryRoot;
    this.environment = Map.copyOf(environment);
    this.discoveryFailure = discoveryFailure;
  }

  /**
   * Returns the first directory at or above {@code start} that holds {@code .git}, or null
   * where none does. Use {@link #selectWorkTree} to check whether Git can use the marker.
   */
  public static File findRepositoryRoot(File start) {
    for (File dir = start.getAbsoluteFile(); dir != null; dir = dir.getParentFile()) {
      if (new File(dir, ".git").exists()) {
        return dir;
      }
    }
    return null;
  }

  /** The directory for Git commands and the root used to match changed paths. */
  public static final class WorkTree implements Serializable {
    private static final long serialVersionUID = 1L;

    private final File commandDirectory;
    private final File root;
    private final String discoveryFailure;

    /** Creates a work tree with the directory for commands and the root for changed paths. */
    public WorkTree(File commandDirectory, File root) {
      this(commandDirectory, root, null);
    }

    private WorkTree(File commandDirectory, File root, String discoveryFailure) {
      this.commandDirectory = commandDirectory;
      this.root = root;
      this.discoveryFailure = discoveryFailure;
    }

    /** Returns the build directory from which Git discovers the checkout and runs diffs. */
    public File commandDirectory() {
      return commandDirectory;
    }

    /** Returns the Git-reported root, or an unconfirmed candidate if discovery failed. */
    public File root() {
      return root;
    }

    @Override
    public boolean equals(Object other) {
      if (!(other instanceof WorkTree)) {
        return false;
      }
      WorkTree tree = (WorkTree) other;
      return commandDirectory.equals(tree.commandDirectory)
          && root.equals(tree.root)
          && Objects.equals(discoveryFailure, tree.discoveryFailure);
    }

    @Override
    public int hashCode() {
      return Objects.hash(commandDirectory, root, discoveryFailure);
    }
  }

  /**
   * Checks for standard checkout metadata above the build directory without starting Git.
   *
   * <p>This is a hint for builds that cannot run Git or do not need a diff. Use {@link
   * #selectWorkTree} to ask Git where its changed paths start.
   */
  public static boolean hasWorkTreeMetadata(File start) {
    return metadataRoot(start) != null;
  }

  /**
   * Selects the work tree Git discovers from the build directory, or null outside a work tree.
   * A checkout whose Git probe fails retains the build directory so an explicit diff request
   * can report the failure.
   */
  public static WorkTree selectWorkTree(File start, Map<String, String> environment) {
    File build = start.getAbsoluteFile();
    if (findRepositoryRoot(canonicalPath(build.toPath()).toFile()) == null) {
      return null;
    }
    Map<String, String> commands = checkoutEnvironment(environment);
    Git git = new Git(build, commands);
    Output result;
    try {
      result = git.execute(List.of(WORK_TREE_QUERY), DISCOVERY_TIMEOUT_SECONDS);
    } catch (CribroException unavailable) {
      File root = metadataRoot(build);
      return root == null ? null : new WorkTree(build, root);
    } catch (TimeoutException stalled) {
      File root = metadataRoot(build);
      return root == null ? null : new WorkTree(
          build, root, "git work-tree discovery in " + build + " timed out after "
              + DISCOVERY_TIMEOUT_SECONDS + " seconds");
    }
    if (result.stdout.lines().findFirst().orElse("").equals("false")) {
      return null;
    }
    if (result.value != null && result.value.endsWith("\ntrue")) {
      int rootStart = result.value.indexOf('\n') + 1;
      File root = new File(result.value.substring(rootStart, lastLineBreak(result.value)));
      return new WorkTree(build, root);
    }
    for (String line : result.error.split("\\R")) {
      if (line.startsWith("fatal: not a git repository")
          || line.startsWith("fatal: gitfile does not point to a valid repository: ")) {
        return null;
      }
    }
    return new WorkTree(build, build);
  }

  // The repeated flag brackets the root so trimming cannot remove spaces from the path.
  private static final String[] WORK_TREE_QUERY = {
    "rev-parse", "--is-inside-work-tree", "--show-toplevel", "--is-inside-work-tree"
  };

  private static int lastLineBreak(String value) {
    int end = value.lastIndexOf('\n');
    return File.separatorChar == '\\' && end > 0 && value.charAt(end - 1) == '\r' ? end - 1 : end;
  }

  private static Map<String, String> checkoutEnvironment(Map<String, String> environment) {
    Map<String, String> commands = new HashMap<>(environment);
    commands.keySet().removeIf(name -> REPOSITORY_SELECTORS.contains(name.toUpperCase(Locale.ROOT)));
    // Git uses the same exit status for a discovery miss and a repository error.
    commands.put("LC_ALL", "C");
    return commands;
  }

  private static File metadataRoot(File build) {
    for (Path path = canonicalPath(build.toPath()); path != null; path = path.getParent()) {
      File candidate = path.toFile();
      File marker = new File(candidate, ".git");
      File metadata = metadataDirectory(marker);
      if (metadata != null && hasPlausibleMetadata(metadata)) {
        return isBare(metadata) ? null : candidate;
      }
      if (marker.isFile() || hasPlausibleMetadata(candidate)) {
        return null;
      }
    }
    return null;
  }

  private static Path canonicalPath(Path path) {
    try {
      return path.toRealPath();
    } catch (IOException unavailable) {
      return path.toAbsolutePath().normalize();
    }
  }

  private static boolean hasPlausibleMetadata(File directory) {
    if (!hasPlausibleHead(new File(directory, "HEAD"))) {
      return false;
    }
    File commonMarker = new File(directory, "commondir");
    File common = directory;
    if (commonMarker.exists()) {
      String commonPath = readMetadataPath(commonMarker);
      if (commonPath == null || commonPath.isEmpty()) {
        return false;
      }
      common = resolve(directory, commonPath);
    }
    return new File(common, "objects").isDirectory() && new File(common, "refs").isDirectory();
  }

  private static boolean isBare(File metadata) {
    String config = readMetadataPath(new File(metadata, "config"));
    if (config == null) {
      return false;
    }
    boolean core = false;
    boolean bare = false;
    for (String line : config.split("\\R")) {
      String setting = line.strip();
      if (setting.startsWith("[")) {
        core = CORE_SECTION.matcher(setting).matches();
      } else if (core) {
        var match = BARE_SETTING.matcher(setting);
        if (match.matches()) {
          String value = match.group(1);
          bare = value == null || List.of("true", "yes", "on", "1")
              .contains(value.replace("\"", "").toLowerCase(Locale.ROOT));
        }
      }
    }
    return bare;
  }

  private static File metadataDirectory(File metadata) {
    if (metadata.isDirectory()) {
      return metadata;
    }
    String pointer = readMetadataPath(metadata);
    if (pointer == null || !pointer.startsWith("gitdir: ") || pointer.length() == 8) {
      return null;
    }
    return resolve(metadata.getParentFile(), pointer.substring(8));
  }

  private static boolean hasPlausibleHead(File head) {
    try {
      if (Files.isSymbolicLink(head.toPath())) {
        return Files.readSymbolicLink(head.toPath())
            .toString()
            .replace(File.separatorChar, '/')
            .startsWith("refs/");
      }
      if (!head.isFile()) {
        return false;
      }
      try (InputStream input = Files.newInputStream(head.toPath())) {
        String prefix = new String(input.readNBytes(255), StandardCharsets.UTF_8);
        return HEAD_SIGNATURE.matcher(prefix).lookingAt();
      }
    } catch (NoSuchFileException missing) {
      return false;
    } catch (IOException unreadable) {
      return true;
    }
  }

  private static File resolve(File relativeTo, String name) {
    File path = new File(name);
    return path.isAbsolute() ? path : new File(relativeTo, name);
  }

  private static String readMetadataPath(File file) {
    if (!file.isFile()) {
      return null;
    }
    int maxPointerBytes = 1 << 20;
    try (InputStream input = Files.newInputStream(file.toPath())) {
      byte[] content = input.readNBytes(maxPointerBytes + 1);
      if (content.length > maxPointerBytes) {
        return null;
      }
      int end = content.length;
      while (end > 0 && (content[end - 1] == '\n' || content[end - 1] == '\r')) {
        end--;
      }
      return new String(content, 0, end, StandardCharsets.UTF_8);
    } catch (IOException unreadable) {
      return null;
    }
  }

  /** Returns the work-tree root used to read changed files. */
  public File repositoryRoot() {
    return repositoryRoot;
  }

  /**
   * Returns the trimmed output of a git command.
   *
   * @throws CribroException where git reported failure, with what git printed on standard error,
   *     since empty output means the command succeeded and found nothing, and the two must not read
   *     alike; and where git cannot be started at all
   */
  public String output(String... arguments) {
    Output result = run(arguments);
    if (result.value == null) {
      throw new CribroException("git " + String.join(" ", arguments) + " failed: " + result.error);
    }
    return result.value;
  }

  /**
   * Returns the trimmed output of a git command, or null where git reported failure.
   *
   * @throws CribroException where git cannot be started, which no ref or setting would repair
   */
  public String outputOrNull(String... arguments) {
    return run(arguments).value;
  }

  /**
   * Returns the changes measured on the first call for this base ref, or null if no base resolves.
   *
   * @param baseRef the ref the caller named, or null to try the defaults
   * @throws CribroException where Git cannot start, a diff fails, or the explicit ref does not
   *     resolve
   */
  public ChangedLines changedLines(String baseRef) {
    return diffs
        .computeIfAbsent(
            Optional.ofNullable(baseRef),
            ref -> Optional.ofNullable(ChangedLines.measure(this, ref.orElse(null))))
        .orElse(null);
  }

  private Output run(String... arguments) {
    if (discoveryFailure != null) {
      return new Output(false, "", discoveryFailure);
    }
    return outputs.computeIfAbsent(List.of(arguments), this::execute);
  }

  private Output execute(List<String> arguments) {
    try {
      return execute(arguments, 0);
    } catch (TimeoutException impossible) {
      throw new AssertionError(impossible);
    }
  }

  private Output execute(List<String> arguments, long timeoutSeconds) throws TimeoutException {
    List<String> command = new ArrayList<>();
    command.add("git");
    command.addAll(arguments);
    try {
      ProcessBuilder builder = new ProcessBuilder(command).directory(commandDirectory);
      // A child the environment is never set for gets the native environment of this process, and
      // a reused Gradle daemon on macOS can keep a variable there that System.getenv() reports
      // absent (gradle/gradle#27346). A stale GIT_INDEX_FILE makes every tracked file untracked.
      builder.environment().clear();
      builder.environment().putAll(environment);
      Process process = builder.start();
      try {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        process.getOutputStream().close();
        // Drain both pipes while waiting. A full pipe can block Git before it exits.
        CompletableFuture<String> error =
            CompletableFuture.supplyAsync(() -> read(process.getErrorStream()));
        if (timeoutSeconds == 0) {
          String output = read(process.getInputStream());
          return new Output(process.waitFor() == 0, output, error.join());
        }
        CompletableFuture<String> output =
            CompletableFuture.supplyAsync(() -> read(process.getInputStream()));
        if (!process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
          throw new TimeoutException();
        }
        CompletableFuture.allOf(output, error)
            .get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        return new Output(process.exitValue() == 0, output.join(), error.join());
      } finally {
        if (process.isAlive()) {
          process.destroyForcibly();
        }
      }
    } catch (ExecutionException e) {
      throw new CribroException("cannot read git output in " + commandDirectory, e.getCause());
    } catch (IOException e) {
      throw new CribroException("cannot run git in " + commandDirectory + ": " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Output(false, "", "interrupted");
    }
  }

  private static String read(InputStream in) {
    try (in) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
