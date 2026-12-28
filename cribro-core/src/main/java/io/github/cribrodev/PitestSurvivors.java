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
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Renders the mutants a PIT run left alive, grouped by source file and line.
 *
 * <p>A mutant is live when its status is {@code SURVIVED} or {@code NO_COVERAGE}: the tests that
 * reached its line passed anyway, or no test reached it. {@code KILLED}, {@code TIMED_OUT}, and
 * {@code MEMORY_ERROR} mean the tests noticed the mutant and are counted as killed, and the count
 * names how many of them timed out or ran out of memory. Any other status, such as {@code
 * NON_VIABLE} for a mutant the JVM would not load, says nothing about the tests and is counted
 * under its own name.
 *
 * <p>The list of live mutants prints each line once, with its source text, the live mutants on it
 * that no marker acknowledges, the number of tests PIT recorded as reaching them, and the few of
 * those tests that reach the most live mutants of the report.
 * A parameterized or dynamic test counts as one test, and its name lists the invocations that
 * reach the line, such as {@code CoreQuidemTest.test[1-3, 33]}. The mutants and their tests come
 * from the {@link MutantsFile} the PIT listener writes.
 *
 * <p>A live mutant that an {@link EquivalentMarkers equivalent marker} on its changed line names is
 * counted as it is and listed apart, with the reason, rather than among the live mutants. A marker
 * on a changed line that does not parse, or has an id that names no live mutant of the line, is
 * listed too.
 *
 * <p>A {@code diff-coverage: ignore} marker states that the behavior of its line needs no test, so a
 * live mutant on a changed line with that marker, whether it survived or no test reached it, is
 * counted as it is and listed apart, with the line that gives the reason, unless an equivalent
 * marker names it.
 */
public final class PitestSurvivors {

  /**
   * What the reader of a report with live mutants does with each of them.
   *
   * <p>The report carries it rather than the instructions every session loads, since only the
   * reader of a report needs it.
   */
  static final String WHAT_TO_DO =
      "For each live mutant, decide which case it is:\n"
          + "  - the tests miss behavior the change defines: add or strengthen a test,"
          + " next to the tests named for its line\n"
          + "  - no caller can observe the difference, making the mutant's change in the source would"
          + " simplify it, and the code serves no other purpose, such as speed, a deliberate guard, or"
          + " releasing a resource: simplify the source that way\n"
          + "  - no caller can observe the difference, but the previous case does not apply, so the"
          + " mutant is equivalent: add // mutant: equivalent <id> -- <reason> to its line, where"
          + " <id> is the text in brackets after the mutant, and say so in the pull request; if the"
          + " code serves such a purpose, the reason names it\n"
          + "  - you cannot tell: report it as unresolved";

  /**
   * What a run in which no test reached any changed line means.
   *
   * <p>Code no test of the module runs and code whose tests fail under PIT produce the same report,
   * so the reader is told both and where PIT records a test that failed.
   */
  static final String NOTHING_REACHED =
      "No test reached any of the changed lines. Either no test of this module exercises this code,"
          + " or the tests that do failed under PIT, which leaves them out silently; pit.log beside"
          + " the report names each test that failed.";

  /**
   * What the reader of a report with a marker to correct does with it.
   *
   * <p>A marker records a verdict on the code its line held when the marker was written, so a
   * marker the run cannot match asks for the line to be judged again rather than for the marker to
   * be deleted unread.
   */
  static final String MARKERS_TO_CORRECT =
      "For each marker listed, judge the mutants of its line again against the code as it is now:"
          + " correct an id that names no mutant, remove an id whose mutant is not live, and complete"
          + " a marker that does not parse. An id of a mutator this run did not use, such as"
          + " RemoveConditionalMutator_EQUAL_ELSE in a run with DEFAULTS, names no mutant here:"
          + " keep it, and check it in a run with the mutator group it was written for.";

  /**
   * Why a changed line can have no mutant, for a reader who expected one.
   *
   * <p>It reflects PIT's default {@code avoidCallsTo} list, which the pitestDiff task keeps.
   */
  static final String AVOIDED_CALLS =
      "PIT generates no mutant on a line that calls a logging library.";

  /** How many of the tests reaching a line are named. */
  static final int TESTS_SHOWN = 3;

  private static final Pattern DESCRIPTION_SUFFIX = Pattern.compile("\\s+for \\S+::\\S+$");

  private static final Pattern LAMBDA = Pattern.compile("lambda\\$(.+)\\$\\d+");

  /** One live mutant, as the report prints it. */
  private static final class Mutant {
    private final String description;
    private final String method;
    private final String id;
    private final String reason;
    private final Map<String, NavigableSet<List<Integer>>> tests;

    /**
     * @param id the id that names the mutant in a marker, as {@link PitestSurvivors#ids} returns it
     * @param reason the reason the marker on its line gives, or null where no marker names it
     * @param tests the short name of each test that reaches the mutant, with the invocations of
     *     it PIT named; the set is empty for a test PIT names with no invocation
     */
    Mutant(
        String description,
        String method,
        String id,
        String reason,
        Map<String, NavigableSet<List<Integer>>> tests) {
      this.description = description;
      this.method = method;
      this.id = id;
      this.reason = reason;
      this.tests = tests;
    }

    String description() {
      return description;
    }

    String method() {
      return method;
    }

    String id() {
      return id;
    }

    String reason() {
      return reason;
    }

    Map<String, NavigableSet<List<Integer>>> tests() {
      return tests;
    }
  }

  /**
   * One changed line of the report: its live mutants and the tests that reach them, the live
   * mutants a marker acknowledges, and what is wrong with the markers on it.
   */
  private static final class Line {
    private final int number;
    private final String source;
    private final String text;
    private final List<Mutant> mutants;
    private final List<Mutant> acknowledged;
    private final List<Mutant> ignored;
    private final int unreachedOnMarkedLine;
    private final List<String> markerProblems;
    private final Map<String, NavigableSet<List<Integer>>> tests;

    /**
     * @param source the line without its {@code mutant: equivalent} markers, as the lists of
     *     mutants quote it
     * @param text the line as written, as the list of markers to correct quotes it
     * @param acknowledged the live mutants a {@code mutant: equivalent} marker names
     * @param ignored the other live mutants, where the line carries a {@code diff-coverage: ignore}
     *     marker
     * @param unreachedOnMarkedLine the number of mutants no test reaches, where the line carries a
     *     {@code diff-coverage: ignore} marker, and 0 elsewhere
     */
    Line(
        int number,
        String source,
        String text,
        List<Mutant> mutants,
        List<Mutant> acknowledged,
        List<Mutant> ignored,
        int unreachedOnMarkedLine,
        List<String> markerProblems,
        Map<String, NavigableSet<List<Integer>>> tests) {
      this.number = number;
      this.source = source;
      this.text = text;
      this.mutants = mutants;
      this.acknowledged = acknowledged;
      this.ignored = ignored;
      this.unreachedOnMarkedLine = unreachedOnMarkedLine;
      this.markerProblems = markerProblems;
      this.tests = tests;
    }

    int number() {
      return number;
    }

    String source() {
      return source;
    }

    String text() {
      return text;
    }

    /** Returns the live mutants no marker acknowledges. */
    List<Mutant> mutants() {
      return mutants;
    }

    List<Mutant> acknowledged() {
      return acknowledged;
    }

    List<Mutant> ignored() {
      return ignored;
    }

    int unreachedOnMarkedLine() {
      return unreachedOnMarkedLine;
    }

    List<String> markerProblems() {
      return markerProblems;
    }

    /** Returns the tests that reach the mutants {@link #mutants()} returns. */
    Map<String, NavigableSet<List<Integer>>> tests() {
      return tests;
    }
  }

  /** The lines of one source file that one part of the report lists. */
  private static final class FileMutants {
    private final String path;
    private final List<Line> lines;
    private final int mutantCount;

    FileMutants(String path, List<Line> lines) {
      this.path = path;
      this.lines = lines;
      this.mutantCount = lines.stream().mapToInt(line -> line.mutants().size()).sum();
    }

    String path() {
      return path;
    }

    List<Line> lines() {
      return lines;
    }

    /** Returns the number of live mutants no marker acknowledges. */
    int mutantCount() {
      return mutantCount;
    }
  }

  private final String scope;
  private final Comparator<String> testOrder;
  private final Map<String, Integer> statusCounts;
  private final int total;
  private final int mutatedLines;
  private final int linesWithBytecode;
  private final int acknowledgedCount;
  private final int ignoredCount;
  private final int markedUnreachedCount;
  private final List<FileMutants> files;
  private final List<FileMutants> acknowledgedFiles;
  private final List<FileMutants> ignoredFiles;
  private final List<FileMutants> markerProblemFiles;

  /**
   * @param mutatedLines the number of changed lines that carry at least one mutant
   * @param linesWithBytecode the number of changed lines with bytecode, or -1 where the run did not
   *     record them
   * @param files the files with live mutants no marker acknowledges, each with those lines alone
   * @param acknowledgedFiles the files with live mutants a {@code mutant: equivalent} marker
   *     acknowledges, each with those lines alone
   * @param ignoredFiles the files with live mutants a {@code diff-coverage: ignore} marker
   *     acknowledges, each with those lines alone
   * @param markerProblemFiles the files with a marker that does not parse or has an id naming no
   *     live mutant of its line, each with those lines alone
   * @param markedUnreachedCount the number of mutants no test reaches on a line with a {@code
   *     diff-coverage: ignore} marker, those a {@code mutant: equivalent} marker names included
   */
  private PitestSurvivors(
      String scope,
      Comparator<String> testOrder,
      Map<String, Integer> statusCounts,
      int total,
      int mutatedLines,
      int linesWithBytecode,
      List<FileMutants> files,
      List<FileMutants> acknowledgedFiles,
      List<FileMutants> ignoredFiles,
      List<FileMutants> markerProblemFiles,
      int markedUnreachedCount) {
    this.scope = scope;
    this.testOrder = testOrder;
    this.statusCounts = statusCounts;
    this.total = total;
    this.mutatedLines = mutatedLines;
    this.linesWithBytecode = linesWithBytecode;
    this.markedUnreachedCount = markedUnreachedCount;
    this.files = files;
    this.acknowledgedFiles = acknowledgedFiles;
    this.ignoredFiles = ignoredFiles;
    this.markerProblemFiles = markerProblemFiles;
    this.acknowledgedCount =
        acknowledgedFiles.stream()
            .flatMap(file -> file.lines().stream())
            .mapToInt(line -> line.acknowledged().size())
            .sum();
    this.ignoredCount =
        ignoredFiles.stream()
            .flatMap(file -> file.lines().stream())
            .mapToInt(line -> line.ignored().size())
            .sum();
  }

  /**
   * Reads a PIT run.
   *
   * @param scope what the run measured against, printed in the first line
   * @param mutantsFile the {@link MutantsFile} the run wrote, or a missing file where PIT generated
   *     no mutant on the changed lines and wrote no report
   * @param repository the directory the printed paths are relative to
   * @param sourceRoots absolute source directories, searched in order for a mutated file that
   *     {@code paths} does not name or names at a path that no longer exists
   * @param paths the repository-relative path of each changed file, keyed by {@link
   *     SourceFileKey}, as the {@link ChangedLinesFile} of the run records them; a Kotlin file may
   *     lie in a directory that does not follow its package, so its key alone finds no file
   * @param changedLines the changed lines, keyed by {@link SourceFileKey}, as the {@link
   *     ChangedLinesFile} of the run records them; a {@code mutant: equivalent} or {@code
   *     diff-coverage: ignore} marker is read only on these lines
   * @param linesWithBytecode the changed lines with bytecode that hold code, as {@link
   *     CodeLines#holdsCode} decides, keyed by {@link SourceFileKey}, as the run records them in
   *     the file {@link ChangedLinesFile#WITH_BYTECODE} names, or null
   *     where the run wrote no such file; the report then counts the lines that carry a mutant
   *     and gives no total
   */
  public static PitestSurvivors read(
      String scope,
      File mutantsFile,
      File repository,
      List<File> sourceRoots,
      Map<String, String> paths,
      Map<String, ? extends Set<Integer>> changedLines,
      Map<String, ? extends Set<Integer>> linesWithBytecode)
      throws IOException {
    Set<String> withBytecode = new HashSet<>();
    if (linesWithBytecode != null) {
      linesWithBytecode.forEach(
          (key, lines) -> lines.forEach(line -> withBytecode.add(key + ":" + line)));
    }
    List<MutantsFile.Mutant> reported =
        mutantsFile.isFile() ? MutantsFile.read(mutantsFile.toPath()) : List.of();
    Set<String> mutated = new HashSet<>();
    Map<String, Integer> statusCounts = new LinkedHashMap<>();
    // Every mutant of the run, whatever its status, since a marker may name a killed one.
    Map<String, TreeMap<Integer, List<MutantsFile.Mutant>>> byFile = new HashMap<>();
    for (MutantsFile.Mutant mutant : reported) {
      statusCounts.merge(mutant.status(), 1, Integer::sum);
      int packageEnd = mutant.mutatedClass().lastIndexOf('.');
      String relative =
          SourceFileKey.of(
              packageEnd < 0 ? "" : mutant.mutatedClass().substring(0, packageEnd).replace('.', '/'),
              mutant.sourceFile());
      mutated.add(relative + ":" + mutant.lineNumber());
      byFile
          .computeIfAbsent(relative, unused -> new TreeMap<>())
          .computeIfAbsent(mutant.lineNumber(), unused -> new ArrayList<>())
          .add(mutant);
    }
    // A marker on a changed line that carries no mutant names no mutant, and the report says so.
    changedLines.forEach(
        (key, lines) -> {
          TreeMap<Integer, List<MutantsFile.Mutant>> file =
              byFile.computeIfAbsent(key, unused -> new TreeMap<>());
          lines.forEach(line -> file.computeIfAbsent(line, unused -> new ArrayList<>()));
        });
    // Every mutant of a line names the tests that reach the line, so the same test names repeat
    // once per mutant, and each is shortened once.
    Map<String, TestName> shortTestNames = new HashMap<>();
    SourceLines sourceLines = SourceLines.under(repository);
    List<FileMutants> files = new ArrayList<>();
    List<FileMutants> acknowledgedFiles = new ArrayList<>();
    List<FileMutants> ignoredFiles = new ArrayList<>();
    List<FileMutants> markerProblemFiles = new ArrayList<>();
    int markedUnreached = 0;
    for (Map.Entry<String, TreeMap<Integer, List<MutantsFile.Mutant>>> file : byFile.entrySet()) {
      String known = paths.get(file.getKey());
      File source =
          known != null && new File(repository, known).isFile()
              ? new File(repository, known)
              : locate(sourceRoots, file.getKey());
      String path =
          source == null ? file.getKey() : SourceLines.relativize(repository, source);
      List<EquivalentMarkers> markers =
          EquivalentMarkers.parse(
              source == null ? List.of() : sourceLines.lines(path),
              path.endsWith(".kt"));
      List<Line> lines = new ArrayList<>();
      for (Map.Entry<Integer, List<MutantsFile.Mutant>> line : file.getValue().entrySet()) {
        int number = line.getKey();
        Line read =
            readLine(
                number,
                number >= 1 && number <= markers.size()
                    ? markers.get(number - 1)
                    : EquivalentMarkers.parse("", false),
                line.getValue(),
                shortTestNames);
        if (read != null) {
          lines.add(read);
          markedUnreached += read.unreachedOnMarkedLine();
        }
      }
      addLines(files, path, lines, line -> !line.mutants().isEmpty());
      addLines(acknowledgedFiles, path, lines, line -> !line.acknowledged().isEmpty());
      addLines(ignoredFiles, path, lines, line -> !line.ignored().isEmpty());
      addLines(markerProblemFiles, path, lines, line -> !line.markerProblems().isEmpty());
    }
    Comparator<FileMutants> byPath = Comparator.comparing(FileMutants::path);
    files.sort(Comparator.comparingInt(FileMutants::mutantCount).reversed().thenComparing(byPath));
    acknowledgedFiles.sort(byPath);
    ignoredFiles.sort(byPath);
    markerProblemFiles.sort(byPath);
    // A line most of the suite reaches is reached by tests unrelated to the change, so the tests
    // named for it are the ones that reach the most live mutants of the whole report.
    Map<String, Integer> liveMutantsReached = new HashMap<>();
    for (FileMutants file : files) {
      for (Line line : file.lines()) {
        for (Mutant mutant : line.mutants()) {
          mutant.tests().keySet().forEach(test -> liveMutantsReached.merge(test, 1, Integer::sum));
        }
      }
    }
    Comparator<String> testOrder =
        Comparator.<String>comparingInt(test -> liveMutantsReached.getOrDefault(test, 0))
            .reversed()
            .thenComparing(Comparator.naturalOrder());
    // A line that carries a mutant has bytecode, so the total counts it whether the run recorded
    // the line or not.
    withBytecode.addAll(mutated);
    return new PitestSurvivors(
        scope,
        testOrder,
        statusCounts,
        reported.size(),
        mutated.size(),
        linesWithBytecode == null ? -1 : withBytecode.size(),
        files,
        acknowledgedFiles,
        ignoredFiles,
        markerProblemFiles,
        markedUnreached);
  }

  /**
   * Returns one line of the report, or null where the line has no live mutant and no marker.
   *
   * @param markers the markers of the line, read from the working tree, and none where the working
   *     tree cannot show the line
   * @param mutants every mutant PIT reported on the line, whatever its status
   */
  private static Line readLine(
      int number,
      EquivalentMarkers markers,
      List<MutantsFile.Mutant> mutants,
      Map<String, TestName> shortTestNames) {
    Map<MutantsFile.Mutant, String> ids = ids(mutants);
    Map<String, MutantsFile.Mutant> byId = new HashMap<>();
    ids.forEach((mutant, id) -> byId.put(id, mutant));
    List<Mutant> live = new ArrayList<>();
    List<Mutant> acknowledged = new ArrayList<>();
    List<Mutant> ignored = new ArrayList<>();
    boolean ignoreMarker = DiffCoverageReport.hasIgnoreMarker(markers.text());
    int unreachedOnMarkedLine = 0;
    for (MutantsFile.Mutant mutant : mutants) {
      if (!isLive(mutant.status())) {
        continue;
      }
      if (ignoreMarker && mutant.status().equals("NO_COVERAGE")) {
        unreachedOnMarkedLine++;
      }
      String id = ids.get(mutant);
      String reason = markers.reasons().get(id);
      Mutant row =
          new Mutant(
              (mutant.status().equals("NO_COVERAGE") ? "no test reaches it: " : "survived: ")
                  + DESCRIPTION_SUFFIX.matcher(mutant.description()).replaceFirst(""),
              readableMethod(mutant.method()),
              id,
              reason,
              tests(mutant, shortTestNames));
      if (reason != null) {
        acknowledged.add(row);
      } else if (ignoreMarker) {
        ignored.add(row);
      } else {
        live.add(row);
      }
    }
    List<String> problems = new ArrayList<>(markers.problems());
    for (String id : markers.reasons().keySet()) {
      MutantsFile.Mutant named = byId.get(id);
      if (named == null) {
        problems.add(id + ": no mutant on the line has this id");
      } else if (named.status().equals("KILLED")) {
        problems.add(id + ": the tests kill this mutant, so it is not equivalent");
      } else if (!isLive(named.status())) {
        problems.add(id + ": PIT reports this mutant as " + named.status());
      }
    }
    if (!problems.isEmpty()) {
      // The reader corrects the marker from the report alone, so the line's ids follow its
      // problems, killed ones included, since the report lists those nowhere else.
      problems.add(
          ids.isEmpty()
              ? "PIT generated no mutant on the line"
              : "the line has "
                  + ids.entrySet().stream()
                      .map(
                          entry ->
                              entry.getValue()
                                  + " ("
                                  + entry.getKey().status()
                                  + ")")
                      .collect(Collectors.joining(", ")));
    }
    if (live.isEmpty() && acknowledged.isEmpty() && ignored.isEmpty() && problems.isEmpty()) {
      return null;
    }
    Map<String, NavigableSet<List<Integer>>> tests = new TreeMap<>();
    for (Mutant mutant : live) {
      mutant
          .tests()
          .forEach(
              (name, invocations) ->
                  tests
                      .computeIfAbsent(name, unused -> new TreeSet<>(INVOCATION_ORDER))
                      .addAll(invocations));
    }
    return new Line(
        number,
        markers.code(),
        markers.text(),
        live,
        acknowledged,
        ignored,
        unreachedOnMarkedLine,
        problems,
        tests);
  }

  /**
   * Returns the short name of each test PIT recorded as covering the mutant, with the invocations
   * of it PIT named.
   */
  private static Map<String, NavigableSet<List<Integer>>> tests(
      MutantsFile.Mutant mutant, Map<String, TestName> shortTestNames) {
    Map<String, NavigableSet<List<Integer>>> tests = new TreeMap<>();
    for (String test : mutant.tests()) {
      TestName name = shortTestNames.computeIfAbsent(test, PitestSurvivors::shortTestName);
      NavigableSet<List<Integer>> invocations =
          tests.computeIfAbsent(name.name(), unused -> new TreeSet<>(INVOCATION_ORDER));
      if (!name.invocation().isEmpty()) {
        invocations.add(name.invocation());
      }
    }
    return tests;
  }

  /** Adds a file with the lines that pass the filter, where any does. */
  private static void addLines(
      List<FileMutants> files, String path, List<Line> lines, Predicate<Line> filter) {
    List<Line> kept = lines.stream().filter(filter).collect(Collectors.toList());
    if (!kept.isEmpty()) {
      files.add(new FileMutants(path, kept));
    }
  }

  /**
   * Returns the id of each mutant of one line: the simple name of its mutator, such as {@code
   * RemoveConditionalMutator_EQUAL_ELSE}, followed by {@code #} and a number where the mutator
   * made more than one mutant on the line.
   *
   * <p>The numbers count the mutants of that mutator from 1, by method name and descriptor, then by
   * the class that declares the method, then by the first instruction each changes, then by its
   * description. A run of digits in a method or class name compares as a number, so
   * {@code lambda$run$9} comes before {@code lambda$run$10}, and a lambda added earlier in the
   * class, which renumbers the later ones, leaves their order as it was. javac emits the jumps of
   * {@code a || b} in source order, so on such a line {@code #1} is a mutant of {@code a} and
   * {@code #2} one of {@code b}. The numbers count mutants of every status, so an id stays the
   * same when a test starts killing another mutant of the line. The map iterates in the order of
   * the mutator names and then of the numbers.
   */
  static Map<MutantsFile.Mutant, String> ids(List<MutantsFile.Mutant> mutants) {
    Map<String, List<MutantsFile.Mutant>> byMutator = new TreeMap<>();
    for (MutantsFile.Mutant mutant : mutants) {
      byMutator
          .computeIfAbsent(simpleMutatorName(mutant.mutator()), unused -> new ArrayList<>())
          .add(mutant);
    }
    // A mutant is a key by identity: the class does not override equals.
    Map<MutantsFile.Mutant, String> ids = new LinkedHashMap<>();
    byMutator.forEach(
        (mutator, same) -> {
          if (same.size() == 1) {
            ids.put(same.get(0), mutator);
            return;
          }
          same.sort(
              Comparator.comparing(MutantsFile.Mutant::method, PitestSurvivors::compareNames)
                  .thenComparing(MutantsFile.Mutant::methodDescriptor)
                  .thenComparing(MutantsFile.Mutant::mutatedClass, PitestSurvivors::compareNames)
                  .thenComparingInt(MutantsFile.Mutant::firstIndex)
                  .thenComparing(MutantsFile.Mutant::description));
          for (int i = 0; i < same.size(); i++) {
            ids.put(same.get(i), mutator + "#" + (i + 1));
          }
        });
    return ids;
  }

  /**
   * Compares two names character by character, except that a run of ASCII digits in both compares
   * first by its length and then by its digits, so {@code a$9} sorts before {@code a$10}.
   */
  private static int compareNames(String a, String b) {
    int i = 0;
    int j = 0;
    while (i < a.length() && j < b.length()) {
      if (isDigit(a.charAt(i)) && isDigit(b.charAt(j))) {
        int iEnd = digitsEnd(a, i);
        int jEnd = digitsEnd(b, j);
        int byLength = Integer.compare(iEnd - i, jEnd - j);
        if (byLength != 0) {
          return byLength;
        }
        int byDigits = a.substring(i, iEnd).compareTo(b.substring(j, jEnd));
        if (byDigits != 0) {
          return byDigits;
        }
        i = iEnd;
        j = jEnd;
      } else if (a.charAt(i) != b.charAt(j)) {
        return Character.compare(a.charAt(i), b.charAt(j));
      } else {
        i++;
        j++;
      }
    }
    return Integer.compare(a.length() - i, b.length() - j);
  }

  private static boolean isDigit(char c) {
    return c >= '0' && c <= '9';
  }

  /** Returns the index after the run of ASCII digits that starts at {@code at}. */
  private static int digitsEnd(String text, int at) {
    while (at < text.length() && isDigit(text.charAt(at))) {
      at++;
    }
    return at;
  }

  /** Returns the mutator name without its package, as an id names it. */
  private static String simpleMutatorName(String mutator) {
    return mutator.substring(mutator.lastIndexOf('.') + 1);
  }

  /**
   * Writes the whole report to a file and returns the text to print, cut to the limits.
   *
   * <p>The printed text ends with the path of that file and of each path in {@code otherPaths}, so
   * that a reader of a cut report knows where the rest is.
   *
   * @param outputFile the file the whole report is written to
   * @param otherPaths further files to name after the report, relative to the repository; a path
   *     that names no file is not printed
   */
  public String writeAndRender(
      File repository,
      File outputFile,
      int maxFiles,
      int maxLinesPerFile,
      int maxLines,
      boolean showAll,
      List<String> otherPaths)
      throws IOException {
    List<String> paths = new ArrayList<>();
    paths.add(SourceLines.relativize(repository, outputFile));
    // A run that analyzed no mutant leaves no HTML report, and a path that names no file is left out.
    otherPaths =
        otherPaths.stream()
            .filter(path -> new File(repository, path).exists())
            .collect(Collectors.toUnmodifiableList());
    paths.addAll(otherPaths);
    Files.createDirectories(outputFile.toPath().getParent());
    Files.writeString(
        outputFile.toPath(), render(DiffCoverageReport.Limits.NONE, otherPaths) + "\n");
    return render(
        showAll
            ? DiffCoverageReport.Limits.NONE
            : new DiffCoverageReport.Limits(maxFiles, maxLinesPerFile, maxLines),
        paths);
  }

  /** Returns whether a mutant with this status went unnoticed by the tests. */
  private static boolean isLive(String status) {
    return status.equals("SURVIVED") || status.equals("NO_COVERAGE");
  }

  /**
   * Returns the report text.
   *
   * @param limits how much of the report to print; {@link DiffCoverageReport.Limits#NONE} prints
   *     it whole
   * @param fullReportPaths repository-relative paths of the files that hold more, printed last
   */
  String render(DiffCoverageReport.Limits limits, List<String> fullReportPaths) {
    StringBuilder out = new StringBuilder();
    out.append("Mutation testing of changed lines ").append(scope).append('\n');
    if (total == 0) {
      out.append("  no mutant: ");
      if (linesWithBytecode < 0) {
        out.append("PIT generated none on the changed lines");
      } else if (linesWithBytecode == 0) {
        out.append("no changed line has bytecode PIT may mutate");
      } else {
        out.append("PIT generated none on the ")
            .append(linesWithBytecode)
            .append(' ')
            .append(changedLines(linesWithBytecode));
      }
    } else {
      out.append("  ")
          .append(total)
          .append(total == 1 ? " mutant on " : " mutants on ")
          .append(mutatedLines);
      if (linesWithBytecode >= 0) {
        out.append(" of ").append(linesWithBytecode);
      }
      out.append(' ')
          .append(changedLines(linesWithBytecode >= 0 ? linesWithBytecode : mutatedLines))
          .append(": ")
          .append(counts());
      if (acknowledgedCount > 0) {
        out.append("; ")
            .append(acknowledgedCount)
            .append(" of the live ones acknowledged as equivalent");
      }
      if (ignoredCount > 0) {
        out.append("; ")
            .append(ignoredCount)
            .append(" of the live ones on lines marked diff-coverage: ignore");
      }
    }
    int liveLines = files.stream().mapToInt(file -> file.lines().size()).sum();
    if (liveLines > 0) {
      out.append("\n  ordered by live mutants per file, then by line");
    }
    if (total > 0 && statusCounts.getOrDefault("NO_COVERAGE", 0) == total
        && markedUnreachedCount < total) {
      out.append("\n\n").append(NOTHING_REACHED);
    }
    // The console limits hold for the whole report, so the sections spend one budget in turn.
    int[] budget = {limits.files, limits.lines};
    appendFiles(out, files, limits.linesPerFile, budget, this::appendLine);
    if (liveLines > 0) {
      out.append("\n\nLive mutants on ")
          .append(liveLines)
          .append(liveLines == 1 ? " line" : " lines")
          .append(" in ")
          .append(files.size())
          .append(files.size() == 1 ? " file." : " files.")
          .append("\n\n")
          .append(WHAT_TO_DO);
    }
    if (!markerProblemFiles.isEmpty()) {
      out.append("\n\nMarkers to correct:");
      appendFiles(
          out, markerProblemFiles, limits.linesPerFile, budget, PitestSurvivors::appendProblems);
      out.append("\n\n").append(MARKERS_TO_CORRECT);
    }
    if (!acknowledgedFiles.isEmpty()) {
      out.append("\n\nLive mutants acknowledged as equivalent:");
      appendFiles(
          out,
          acknowledgedFiles,
          limits.linesPerFile,
          budget,
          PitestSurvivors::appendAcknowledged);
    }
    if (!ignoredFiles.isEmpty()) {
      out.append("\n\nLive mutants on lines marked diff-coverage: ignore:");
      appendFiles(out, ignoredFiles, limits.linesPerFile, budget, PitestSurvivors::appendIgnored);
    }
    // The note explains a changed line with no mutant. Where the run did not record the lines with
    // bytecode, any changed line may lack one, so the note goes only with a report that already
    // asks the reader to act: a mutant survived, or none was generated.
    boolean unmutatedLine =
        linesWithBytecode < 0 ? liveLines > 0 || total == 0 : mutatedLines < linesWithBytecode;
    if (unmutatedLine) {
      out.append("\n\n").append(AVOIDED_CALLS);
    }
    if (!fullReportPaths.isEmpty()) {
      out.append("\n\nFull report:");
      for (String path : fullReportPaths) {
        out.append("\n  ").append(path);
      }
    }
    return out.toString();
  }

  /** Returns the noun that follows a count of changed lines. */
  private static String changedLines(int count) {
    return count == 1 ? "changed line" : "changed lines";
  }

  /**
   * The statuses that mean a test noticed the mutant, each with the words that name its share of
   * the killed count, or null for {@code KILLED}, whose share is the rest.
   */
  private static final Map<String, String> KILLED = killedStatuses();

  private static Map<String, String> killedStatuses() {
    Map<String, String> statuses = new LinkedHashMap<>();
    statuses.put("KILLED", null);
    statuses.put("TIMED_OUT", "timed out");
    statuses.put("MEMORY_ERROR", "out of memory");
    return statuses;
  }

  /**
   * Returns the status counts, killed first, in the words the report uses. The killed count names
   * how many of its mutants timed out or ran out of memory, where any did.
   */
  private String counts() {
    int killed = 0;
    List<String> shares = new ArrayList<>();
    for (Map.Entry<String, String> status : KILLED.entrySet()) {
      int count = statusCounts.getOrDefault(status.getKey(), 0);
      killed += count;
      if (status.getValue() != null && count > 0) {
        shares.add(count + " " + status.getValue());
      }
    }
    List<String> parts = new ArrayList<>();
    parts.add(
        killed + " killed" + (shares.isEmpty() ? "" : " (" + String.join(", ", shares) + ")"));
    parts.add(statusCounts.getOrDefault("SURVIVED", 0) + " survived");
    parts.add(statusCounts.getOrDefault("NO_COVERAGE", 0) + " not reached by any test");
    for (Map.Entry<String, Integer> entry : statusCounts.entrySet()) {
      if (!isLive(entry.getKey()) && !KILLED.containsKey(entry.getKey())) {
        parts.add(entry.getValue() + " " + entry.getKey());
      }
    }
    return String.join(", ", parts);
  }

  /**
   * Appends the files of one section, as many as the budget allows.
   *
   * @param budget the files and the lines the console may still show, spent by this call
   */
  private static void appendFiles(
      StringBuilder out,
      List<FileMutants> files,
      int linesPerFile,
      int[] budget,
      BiConsumer<StringBuilder, Line> lineWriter) {
    int filesShown = 0;
    for (FileMutants file : files) {
      if (budget[0] == 0 || budget[1] == 0) {
        break;
      }
      budget[0]--;
      filesShown++;
      out.append("\n\n  ").append(file.path());
      int allowed = Math.min(linesPerFile, budget[1]);
      int shown = 0;
      for (Line line : file.lines()) {
        if (shown == allowed) {
          break;
        }
        shown++;
        lineWriter.accept(out, line);
      }
      budget[1] -= shown;
      if (shown < file.lines().size()) {
        int more = file.lines().size() - shown;
        out.append("\n    ").append(more).append(more == 1 ? " more line" : " more lines");
      }
    }
    if (filesShown < files.size()) {
      int more = files.size() - filesShown;
      out.append("\n\n  ").append(more).append(more == 1 ? " more file" : " more files");
    }
  }

  private static void appendProblems(StringBuilder out, Line line) {
    out.append("\n    ").append(line.number()).append(": ").append(line.text());
    for (String problem : line.markerProblems()) {
      out.append("\n        ").append(problem);
    }
  }

  private static void appendAcknowledged(StringBuilder out, Line line) {
    out.append("\n    ").append(line.number()).append(": ").append(line.source());
    for (Mutant mutant : line.acknowledged()) {
      appendMutant(out, mutant);
      out.append("\n          reason: ").append(mutant.reason());
    }
  }

  private static void appendIgnored(StringBuilder out, Line line) {
    out.append("\n    ").append(line.number()).append(": ").append(line.source());
    for (Mutant mutant : line.ignored()) {
      appendMutant(out, mutant);
    }
  }

  private void appendLine(StringBuilder out, Line line) {
    out.append("\n    ").append(line.number()).append(": ").append(line.source());
    for (Mutant mutant : line.mutants()) {
      appendMutant(out, mutant);
    }
    if (!line.tests().isEmpty()) {
      List<String> tests = new ArrayList<>(line.tests().keySet());
      tests.sort(testOrder);
      out.append("\n        reached by ")
          .append(tests.size())
          .append(tests.size() == 1 ? " test" : " tests")
          .append(tests.size() > TESTS_SHOWN ? ", among them:" : ":");
      for (String test : tests.subList(0, Math.min(TESTS_SHOWN, tests.size()))) {
        out.append("\n          ").append(test).append(invocations(line.tests().get(test)));
      }
    }
  }

  private static void appendMutant(StringBuilder out, Mutant mutant) {
    out.append("\n        ")
        .append(mutant.description())
        .append(", in ")
        .append(mutant.method())
        .append(" [")
        .append(mutant.id())
        .append(']');
  }

  /** Returns the method name as a reader finds it in the source. */
  static String readableMethod(String method) {
    if (method.equals("<init>")) {
      return "a constructor";
    }
    if (method.equals("<clinit>")) {
      return "the static initializer";
    }
    Matcher lambda = LAMBDA.matcher(method);
    return lambda.matches() ? "a lambda in " + lambda.group(1) : method;
  }

  /**
   * A test as the report names it: the short name of the test, and the index of the invocation,
   * where the name PIT recorded carries one.
   */
  static final class TestName {
    private final String name;
    private final List<Integer> invocation;

    TestName(String name, List<Integer> invocation) {
      this.name = name;
      this.invocation = invocation;
    }

    String name() {
      return name;
    }

    /**
     * Returns the index of the invocation as the test engine numbers it, one number per level where
     * invocations nest, as dynamic tests in a dynamic container do; empty for a test with no
     * invocation.
     */
    List<Integer> invocation() {
      return invocation;
    }

    /** Returns the name the report prints for this invocation alone, such as {@code T.m[3]}. */
    @Override
    public String toString() {
      return invocation.isEmpty() ? name : name + "[" + index(invocation) + "]";
    }
  }

  /**
   * Returns {@code Class.method} for a test PIT names {@code pkg.Class.method(pkg.Class)}, and
   * {@code Class$Nested.method} for a JUnit Platform test, which PIT names by its unique id, such as
   * {@code pkg.Class.[engine:junit-jupiter]/[class:pkg.Class]/[nested-class:Nested]/[test-template:
   * method(int)]/[test-template-invocation:#3]}.
   *
   * <p>Each segment of a unique id is read after its value is decoded. A class segment, such as
   * {@code class}, {@code class-template}, Vintage's {@code runner}, or Spock's {@code spec},
   * starts the name afresh; a nested class segment adds {@code $Nested}. An index is a number of at
   * most nine digits with no leading zero, the shape {@link #INDEX} matches. A segment whose value
   * is {@code #} and an index is one level of the invocation, outer level first, here {@code 3}, so
   * an invocation of a class template stays in the invocation of the classes nested in it; {@code
   * #} and a number of another shape adds nothing. A segment whose value is an index alone is one
   * level too once a segment has named the method, as Spock's {@code iteration} under its {@code
   * feature} is. After the first class segment, the last segment of any other value names the
   * method, cut at its parameter list: Jupiter's {@code method} or {@code test-template}, Spock's
   * {@code feature}, Kotest's {@code test}, or Vintage's {@code test}, whose value is a JUnit 4
   * description such as {@code method[3](pkg.Class)} and whose index in brackets ends the
   * invocation. Kotest's names are free text read by these shapes: a nested Kotest test is named by
   * its innermost test alone, a test named {@code 404} is named so only where no test above it
   * named the method, and one named {@code #1} reads as an invocation. A JUnit 4 parameterized test
   * that PIT runs itself is named {@code pkg.Class.method[3](pkg.Class)}, with its index in
   * brackets too. A JUnit Platform id with no class segment this method knows is returned whole,
   * since cutting it at dots would produce a name no test has.
   */
  static TestName shortTestName(String name) {
    if (!name.contains("[engine:")) {
      int paren = name.lastIndexOf('(');
      String testClass =
          paren >= 0 && name.endsWith(")") ? name.substring(paren + 1, name.length() - 1) : null;
      if (testClass != null && name.startsWith(testClass + ".")) {
        TestName method = junit4Method(name.substring(testClass.length() + 1, paren));
        return new TestName(
            testClass.substring(testClass.lastIndexOf('.') + 1) + "." + method.name(),
            method.invocation());
      }
      TestName method = junit4Method(paren < 0 ? name : name.substring(0, paren));
      String qualified = method.name();
      int methodStart = qualified.lastIndexOf('.');
      int classStart = qualified.lastIndexOf('.', methodStart - 1);
      return new TestName(qualified.substring(classStart + 1), method.invocation());
    }
    Matcher segment = PLATFORM_SEGMENT.matcher(name);
    StringBuilder shortName = new StringBuilder();
    String method = null;
    List<Integer> invocation = new ArrayList<>();
    while (segment.find()) {
      String type = segment.group(1);
      String value = decode(segment.group(2));
      Matcher index = INVOCATION_INDEX.matcher(value);
      if (CLASS_SEGMENTS.contains(type)) {
        shortName.setLength(0);
        shortName.append(value.substring(value.lastIndexOf('.') + 1));
        method = null;
      } else if (NESTED_CLASS_SEGMENTS.contains(type)) {
        shortName.append('$').append(value);
      } else if (index.matches()
          && (value.startsWith("#") || method != null && index.group(1).matches(INDEX))) {
        if (index.group(1).matches(INDEX)) {
          invocation.add(Integer.valueOf(index.group(1)));
        }
      } else if (shortName.length() > 0) {
        int paren = value.lastIndexOf('(');
        method = paren < 0 ? value : value.substring(0, paren);
      }
    }
    if (shortName.length() == 0) {
      return new TestName(name, List.of());
    }
    if (method == null) {
      return new TestName(shortName.toString(), List.copyOf(invocation));
    }
    TestName junit4 = junit4Method(method);
    invocation.addAll(junit4.invocation());
    return new TestName(shortName + "." + junit4.name(), List.copyOf(invocation));
  }

  /**
   * Returns a JUnit 4 method name without the index in brackets that ends it, such as {@code m}
   * and {@code 3} for {@code m[3]}; a name with no such index is returned whole.
   */
  private static TestName junit4Method(String method) {
    Matcher index = JUNIT4_INDEX.matcher(method);
    return index.matches()
        ? new TestName(index.group(1), List.of(Integer.valueOf(index.group(2))))
        : new TestName(method, List.of());
  }

  /**
   * Returns the value of a unique-id segment with its {@code %XX} escapes decoded. The JUnit
   * Platform escapes {@code %}, {@code +}, and the characters that delimit segments, so a value
   * holds no other {@code %} and no {@code +}; a value that is not escaped that way is returned as
   * it is.
   */
  private static String decode(String value) {
    try {
      return URLDecoder.decode(value, StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return value;
    }
  }

  /**
   * Returns the invocations of one test in brackets, such as {@code [1-3, 33]}, with each run of
   * consecutive indexes as a range; empty for a test with no invocation.
   */
  static String invocations(NavigableSet<List<Integer>> invocations) {
    if (invocations.isEmpty()) {
      return "";
    }
    List<String> parts = new ArrayList<>();
    List<Integer> first = null;
    List<Integer> last = null;
    for (List<Integer> invocation : invocations) {
      if (last != null && follows(last, invocation)) {
        last = invocation;
        continue;
      }
      if (first != null) {
        parts.add(range(first, last));
      }
      first = invocation;
      last = invocation;
    }
    parts.add(range(first, last));
    return "[" + String.join(", ", parts) + "]";
  }

  /** Returns whether the invocation comes right after the previous one of the same level. */
  private static boolean follows(List<Integer> previous, List<Integer> invocation) {
    int depth = invocation.size();
    return previous.size() == depth
        && previous.subList(0, depth - 1).equals(invocation.subList(0, depth - 1))
        && previous.get(depth - 1) + 1 == invocation.get(depth - 1);
  }

  private static String range(List<Integer> first, List<Integer> last) {
    return first.equals(last) ? index(first) : index(first) + "-" + last.get(last.size() - 1);
  }

  /** Returns the index of an invocation, its levels separated by {@code /}, such as {@code 2/5}. */
  private static String index(List<Integer> invocation) {
    return invocation.stream().map(String::valueOf).collect(Collectors.joining("/"));
  }

  /** Orders invocations by their indexes, as numbers, outer level first. */
  private static final Comparator<List<Integer>> INVOCATION_ORDER =
      (a, b) -> {
        for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
          int order = Integer.compare(a.get(i), b.get(i));
          if (order != 0) {
            return order;
          }
        }
        return Integer.compare(a.size(), b.size());
      };

  /**
   * The digits of an invocation index: a decimal with no leading zero and at most 9 digits, so it
   * always fits an {@code int}. A JUnit 4 name can hold any text in brackets, such as an 11-digit
   * parameter, and the name keeps what does not match.
   */
  private static final String INDEX = "(0|[1-9]\\d{0,8})";

  /**
   * The value of a JUnit Platform segment naming one invocation, such as Jupiter's {@code #3} or
   * Spock's {@code 3} after a feature. A {@code #} number that {@link #INDEX} does not match, such as
   * one too long for an {@code int}, adds no level to the invocation and names no method.
   */
  private static final Pattern INVOCATION_INDEX = Pattern.compile("#?(\\d+)");

  /** A JUnit 4 parameterized test method with its default name, such as {@code pkg.C.m[3]}. */
  private static final Pattern JUNIT4_INDEX = Pattern.compile("(.*)\\[" + INDEX + "\\]");

  private static final Pattern PLATFORM_SEGMENT = Pattern.compile("\\[([a-z-]+):([^\\]]*)\\]");

  /**
   * Segments whose value is the binary name of a test class: Jupiter's, including those of a class
   * template and of a nested class named in full, Vintage's, and Spock's.
   */
  private static final Set<String> CLASS_SEGMENTS =
      Set.of(
          "class",
          "class-template",
          "fq-nested-class",
          "fq-nested-class-template",
          "runner",
          "spec");

  /** Segments whose value is the simple name of a class nested in the class before it. */
  private static final Set<String> NESTED_CLASS_SEGMENTS =
      Set.of("nested-class", "nested-class-template");

  /** Returns the first file under the source roots with this relative path, or null. */
  private static File locate(List<File> sourceRoots, String path) {
    for (File root : sourceRoots) {
      File source = new File(root, path);
      if (source.isFile()) {
        return source;
      }
    }
    return null;
  }

}
