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
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The PIT command line for the lines a branch changed, and the reading of what PIT left behind.
 *
 * <p>The Gradle task and the Maven goal each find the classpath, the JVM, and the JVM arguments of
 * their own tests, start {@link #MAIN_CLASS} with them, and hand the result back here, so that PIT
 * sees the same options and the reader the same report from either tool.
 */
public final class PitestRun {

  /** The class to run, with PIT, its test framework plugin, and the cribro jar on the classpath. */
  public static final String MAIN_CLASS =
      "org.pitest.mutationtest.commandline.MutationCoverageReport";

  /**
   * The charset of the classpath file, which is also the {@code file.encoding} the PIT JVM starts
   * with: PIT reads {@code --classPathFile} in its JVM's default charset, which before JDK 18 is
   * the platform's.
   */
  private static final String FILE_ENCODING = "UTF-8";

  /** The file PIT's own output goes to, in the report directory. */
  public static final String LOG = "pit.log";

  /** How many lines of {@link #LOG} a failure prints. */
  private static final int LOG_TAIL = 30;

  /**
   * The {@code targetTests} filter that lets every test kill a mutant, where the caller names none.
   *
   * <p>PIT reads a filter that starts with {@code ~} as a regular expression of the rest, so this
   * is the expression {@code .*}. It is not the glob {@code *} because on Windows the Java launcher
   * expands an argument that is a bare wildcard into the names of the files in the working
   * directory, so PIT would be told to run a test class named {@code .git}. The launcher leaves
   * {@code ~.*} alone unless a file in that directory starts with {@code ~.}. PIT escapes a {@code
   * +} in either form of filter, so {@code ~.+} would match nothing.
   */
  public static final String ALL_TESTS = "~.*";

  /**
   * The PIT mutator group a run uses where the build names none.
   *
   * <p>{@code STRONGER} adds to {@code DEFAULTS} a mutator of switch statements and the mutators
   * that replace an equality or ordering check with {@code true}; a test kills one of the latter
   * only by running the check where it is false. PIT mutates only the changed lines, so the extra
   * mutants add little to the run.
   */
  public static final String DEFAULT_MUTATORS = "STRONGER";

  private List<String> targetClasses = List.of();
  private File reportDir;
  private File changedLines;
  private File repository;
  private String sourceEncoding;
  private String targetTests;
  private List<File> mutableCodePaths = List.of();
  private List<File> sourceDirs = List.of();
  private List<File> classPath = List.of();
  private String jvmArgs = "";
  private String mutators = DEFAULT_MUTATORS;
  private int threads = 1;
  private int timeoutConst = 4000;
  private final Map<String, String> extraOptions = new LinkedHashMap<>();

  /** The classes to mutate, as {@link ChangedLinesFile#targetClasses} names them. */
  public PitestRun targetClasses(List<String> targetClasses) {
    this.targetClasses = List.copyOf(targetClasses);
    return this;
  }

  /** Where PIT writes its reports and the caller writes {@link #LOG}. */
  public PitestRun reportDir(File reportDir) {
    this.reportDir = reportDir;
    return this;
  }

  /** The {@link ChangedLinesFile} PIT's filter reads, which limits the mutants to changed lines. */
  public PitestRun changedLines(File changedLines) {
    this.changedLines = changedLines;
    return this;
  }

  /**
   * The repository the paths of {@link #changedLines} are relative to, where PIT's filter reads the
   * changed files. Required.
   */
  public PitestRun repository(File repository) {
    this.repository = repository;
    return this;
  }

  /** The charset the build compiles the sources in, which PIT reads them in too. Required. */
  public PitestRun sourceEncoding(String sourceEncoding) {
    this.sourceEncoding = sourceEncoding;
    return this;
  }

  /** A PIT glob for the tests allowed to kill a mutant; null lets every test. */
  public PitestRun targetTests(String targetTests) {
    this.targetTests = targetTests;
    return this;
  }

  /**
   * The classpath entries, class directories or jars, that hold the classes PIT may mutate; a glob
   * cannot reach a class outside them.
   */
  public PitestRun mutableCodePaths(List<File> mutableCodePaths) {
    this.mutableCodePaths = List.copyOf(mutableCodePaths);
    return this;
  }

  /** The source directories, where PIT and the report find the text of a mutated line. */
  public PitestRun sourceDirs(List<File> sourceDirs) {
    this.sourceDirs = List.copyOf(sourceDirs);
    return this;
  }

  /** The classpath the tests run with, the classes to mutate included. */
  public PitestRun classPath(List<File> classPath) {
    this.classPath = List.copyOf(classPath);
    return this;
  }

  /** The JVM arguments of the tests, as {@link PitestJvmArgs} joins them. */
  public PitestRun jvmArgs(String jvmArgs) {
    this.jvmArgs = jvmArgs;
    return this;
  }

  public PitestRun mutators(String mutators) {
    this.mutators = mutators;
    return this;
  }

  public PitestRun threads(int threads) {
    this.threads = threads;
    return this;
  }

  /** The constant PIT adds to a test's normal run time before it calls a mutant a timeout. */
  public PitestRun timeoutConst(int timeoutConst) {
    this.timeoutConst = timeoutConst;
    return this;
  }

  /** Sets one more PIT option, such as {@code excludedGroups}, by its command-line name. */
  public PitestRun option(String name, String value) {
    extraOptions.put(name, value);
    return this;
  }

  /**
   * Returns the PIT command line, after writing the test classpath to a file in the report
   * directory, which PIT reads through {@code --classPathFile}.
   *
   * <p>The file keeps the command line short, which Windows limits to 32767 characters, and it
   * carries paths with commas in them, which {@code --classPath} would split.
   */
  public List<String> arguments() throws IOException {
    if (sourceEncoding == null) {
      throw new IllegalStateException("sourceEncoding is not set");
    }
    File classPathFile = new File(reportDir, "classpath.txt");
    Files.createDirectories(reportDir.toPath());
    Files.write(
        classPathFile.toPath(),
        classPath.stream().map(File::getAbsolutePath).collect(Collectors.toList()),
        Charset.forName(FILE_ENCODING));
    Map<String, String> options = new LinkedHashMap<>();
    options.put("reportDir", reportDir.getAbsolutePath());
    options.put("targetClasses", String.join(",", targetClasses));
    options.put("targetTests", targetTests == null ? ALL_TESTS : targetTests);
    // Only these entries are mutated, so a glob cannot reach a test class of the same name.
    options.put("mutableCodePaths", codePathPatterns(mutableCodePaths));
    // PIT splits --sourceDirs at commas, as it does --mutableCodePaths, and has no escape for them.
    // It reads the source directories only for its HTML report and searches each fragment of a path
    // that holds a comma as a directory of its own. That report then shows a mutated file without
    // its source, or with the source of a file of the same name in another directory.
    options.put("sourceDirs", paths(sourceDirs));
    options.put("classPathFile", classPathFile.getAbsolutePath());
    // PIT otherwise puts its own launch classpath (commons-lang3, commons-text, ASM, jopt-simple)
    // before the tests' classpath, and a project with a class of the same name gets PIT's copy
    // mutated and tested. Off, PIT keeps only the jars of its own plugins.
    options.put("includeLaunchClasspath", "false");
    options.put("jvmArgs", jvmArgs);
    options.put("mutators", mutators);
    options.put("threads", Integer.toString(threads));
    options.put("outputFormats", "HTML," + MutantsFile.LISTENER_FORMAT);
    options.put("timestampedReports", "false");
    // A changed line can be a comment or a declaration with no instruction to mutate.
    options.put("failWhenNoMutations", "false");
    options.put("timeoutConst", Integer.toString(timeoutConst));
    // PIT runs every test, including those the build's filter excludes, and refuses to start when
    // one fails before any mutation. A test failing there is left out instead.
    options.put("skipFailingTests", "true");
    // The JVM's default charset is the classpath file's, so the sources need theirs named.
    options.put("inputEncoding", sourceEncoding);
    options.putAll(extraOptions);
    List<String> arguments = new ArrayList<>();
    options.forEach(
        (name, value) -> {
          arguments.add("--" + name);
          arguments.add(value);
        });
    return arguments;
  }

  /**
   * Returns the system properties the PIT JVM starts with: the {@link ChangedLinesFile} and the
   * repository for PIT's filter, and the {@code file.encoding} PIT reads the classpath file of
   * {@link #arguments()} in.
   */
  public Map<String, String> systemProperties() {
    if (changedLines == null) {
      throw new IllegalStateException("changedLines is not set");
    }
    if (repository == null) {
      throw new IllegalStateException("repository is not set");
    }
    Map<String, String> properties = new LinkedHashMap<>();
    properties.put(ChangedLinesFile.PITEST_PROPERTY, changedLines.getAbsolutePath());
    properties.put(ChangedLinesFile.REPOSITORY_PROPERTY, repository.getAbsolutePath());
    properties.put("file.encoding", FILE_ENCODING);
    return properties;
  }

  /**
   * Returns the {@code --mutableCodePaths} value that matches each of the files exactly.
   *
   * <p>PIT splits the value at commas and reads each entry as a glob, or as a regular expression
   * when it starts with {@code ~}. In either form it writes every {@code +} as {@code \+}, which
   * inside a {@link Pattern#quote} literal matches a backslash and then a plus. Each entry is the
   * path as such a literal with its commas and pluses written as {@code \x2C} and {@code \x2B}, so
   * a path matches itself and nothing else, whatever punctuation it holds.
   */
  static String codePathPatterns(List<File> files) {
    return files.stream()
        .map(
            file ->
                "~"
                    + Pattern.quote(file.getAbsolutePath())
                        .replace(",", "\\E\\x2C\\Q")
                        .replace("+", "\\E\\x2B\\Q"))
        .collect(Collectors.joining(","));
  }

  private static String paths(List<File> files) {
    return files.stream().map(File::getAbsolutePath).collect(Collectors.joining(","));
  }

  /**
   * Returns the dependency coordinates of the further PIT plugins a {@code cribro.pitestPlugins}
   * property names, which both build tools put on PIT's classpath: comma-separated, each trimmed,
   * blanks left out. Null, the property unset, names none.
   */
  public static List<String> plugins(String property) {
    List<String> coordinates = new ArrayList<>();
    if (property == null) {
      return coordinates;
    }
    for (String coordinate : property.split(",")) {
      if (!coordinate.isBlank()) {
        coordinates.add(coordinate.trim());
      }
    }
    return coordinates;
  }

  /**
   * Returns the lines naming the JVM arguments PIT ran the tests without, or null where there are
   * none: a line per reason, followed by each of its arguments on a line of its own, indented, so
   * that an argument holding whitespace reads as one. A carriage return or line feed inside an
   * argument is printed as {@code \r} or {@code \n}, so it cannot start the next argument's
   * line; a backslash is printed as it is, as a Windows path holds one.
   *
   * @param leftOut the arguments keyed by why they are left out, such as {@link
   *     PitestJvmArgs#leftOutByReason()} returns
   * @param source what the arguments came from, such as {@code the test task}
   */
  public static String leftOutMessage(Map<String, List<String>> leftOut, String source) {
    if (leftOut.isEmpty()) {
      return null;
    }
    return leftOut.entrySet().stream()
        .map(
            reason ->
                "PIT ran the tests without these JVM arguments of "
                    + source
                    + ", since "
                    + reason.getKey()
                    + ":\n  "
                    + reason.getValue().stream()
                        .map(arg -> arg.replace("\r", "\\r").replace("\n", "\\n"))
                        .collect(Collectors.joining("\n  ")))
        .collect(Collectors.joining("\n"));
  }

  /**
   * Returns the message of a PIT run that failed: its exit code and the end of {@link #LOG}.
   *
   * @param leftOut the lines naming the arguments left out, such as {@link #leftOutMessage}
   *     returns, or null
   */
  public static String failureMessage(int exitCode, File repository, File log, String leftOut)
      throws IOException {
    List<String> lines = Files.readAllLines(log.toPath());
    return "PIT failed with exit code "
        + exitCode
        + ". The end of "
        + SourceLines.relativize(repository, log)
        + ":\n"
        + String.join("\n", lines.subList(Math.max(0, lines.size() - LOG_TAIL), lines.size()))
        + (leftOut == null ? "" : "\n" + leftOut);
  }

  /**
   * Reads the mutants a successful run left in the report directory, writes the whole report to
   * {@code survivors.txt} there, and returns the text to print.
   *
   * @param changedLines the {@link ChangedLinesFile} the run read, whose header names the base and
   *     whose entries name the path of each changed file
   * @param targetTests the glob the run was given, or null
   * @param sourceDirs absolute source directories, searched in order for a mutated file the
   *     changed-lines file does not name or names at a path that no longer exists
   */
  public static String report(
      File changedLines,
      File reportDir,
      String targetTests,
      File repository,
      List<File> sourceDirs,
      int maxFiles,
      int maxLinesPerFile,
      int maxLines,
      boolean showAll)
      throws IOException {
    String header = ChangedLinesFile.readHeader(changedLines.toPath());
    String tests = targetTests != null ? "tests matching " + targetTests : "all tests";
    // PIT before 1.11, which cribro.pitestVersion can select, never calls the interceptor method
    // that writes this file.
    File withBytecode = new File(reportDir, ChangedLinesFile.WITH_BYTECODE);
    PitestSurvivors report =
        PitestSurvivors.read(
            (header == null ? "against an unknown base" : header) + ", " + tests,
            new File(reportDir, MutantsFile.NAME),
            repository,
            sourceDirs,
            ChangedLinesFile.readPaths(changedLines.toPath()),
            ChangedLinesFile.read(changedLines.toPath()),
            withBytecode.isFile() ? ChangedLinesFile.read(withBytecode.toPath()) : null);
    return report.writeAndRender(
        repository,
        new File(reportDir, "survivors.txt"),
        maxFiles,
        maxLinesPerFile,
        maxLines,
        showAll,
        List.of(SourceLines.relativize(repository, new File(reportDir, "index.html"))));
  }
}
