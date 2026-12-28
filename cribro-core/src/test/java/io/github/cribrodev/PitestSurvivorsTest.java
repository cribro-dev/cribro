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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The report prints each live mutant under its file and line, with the line's source text and the
 * tests PIT recorded as reaching it, and counts every other mutant as killed.
 */
class PitestSurvivorsTest {

  /** What a report with live mutants ends with, before the paths of the full report. */
  private static final String LIVE_FOOTER =
      "\n\n"
          + "For each live mutant, decide which case it is:\n"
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

  @TempDir Path repository;

  /**
   * Returns the mutants.tsv line for a mutant in method {@code m} of the given class of package
   * {@code com.x}, covered by the given tests of class {@code com.x.T}. The mutator is named after
   * the description, so {@code negated conditional} is made by {@code NegatedConditional}, and the
   * mutant changes the instruction at index 0.
   */
  private static String mutation(
      String status, String className, String file, int line, String description, String... tests) {
    return mutation(status, className, file, line, mutatorOf(description), 0, description, tests);
  }

  /**
   * Returns the mutants.tsv line for a mutant in method {@code m} of the given class of package
   * {@code com.x}, made by a mutator of package {@code org.pitest.mutators} that changes the
   * instruction at the given index, and covered by the given tests of class {@code com.x.T}.
   */
  private static String mutation(
      String status,
      String className,
      String file,
      int line,
      String mutator,
      int index,
      String description,
      String... tests) {
    StringBuilder out =
        new StringBuilder(
            status + "\tcom.x." + className + "\tm\t()V\t" + file + "\t" + line
                + "\torg.pitest.mutators." + mutator + "\t" + index + "\t" + description
                + " for com/x/" + className + "::m");
    for (String test : tests) {
      out.append("\tcom.x.").append(test).append("(com.x.T)");
    }
    return out.toString();
  }

  /** Returns the mutator name the one-argument {@code mutation} gives a description. */
  private static String mutatorOf(String description) {
    StringBuilder name = new StringBuilder();
    for (String word : description.split(" ")) {
      name.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
    }
    return name.toString();
  }

  /** Writes the mutants to mutants.tsv and returns the path. */
  private Path mutantsFile(String... mutations) throws IOException {
    Path file = repository.resolve("mutants.tsv");
    Files.writeString(file, String.join("\n", mutations) + "\n");
    return file;
  }

  /**
   * Reads a run whose sources are com/x/A.java and com/x/B.java, each with five lines, and whose
   * changed lines with bytecode are the lines of its mutants.
   */
  private PitestSurvivors run(String... mutations) throws IOException {
    return read(Map.of(), Map.of(), mutations);
  }

  /**
   * Reads a run whose sources are com/x/A.java and com/x/B.java, each with five lines, under the
   * root {@code src}, with the changed-lines file naming the given path for each key.
   */
  private PitestSurvivors run(Map<String, String> paths, String... mutations) throws IOException {
    return read(paths, Map.of(), mutations);
  }

  /**
   * Reads a run whose sources are com/x/A.java and com/x/B.java, each with five lines, and which
   * recorded the given changed lines with bytecode, or wrote no such record where null.
   */
  private PitestSurvivors runRecording(
      Map<String, Set<Integer>> withBytecode, String... mutations) throws IOException {
    return read(Map.of(), withBytecode, mutations);
  }

  /**
   * Reads a run whose sources are com/x/A.java and com/x/B.java, each with five lines, under the
   * root {@code src}.
   */
  private PitestSurvivors read(
      Map<String, String> paths, Map<String, Set<Integer>> withBytecode, String... mutations)
      throws IOException {
    Path sources = repository.resolve("src");
    Files.createDirectories(sources.resolve("com/x"));
    Files.writeString(sources.resolve("com/x/A.java"), "a1\n  a2\na3\na4\na5\n");
    Files.writeString(sources.resolve("com/x/B.java"), "b1\nb2\nb3\nb4\nb5\n");
    return PitestSurvivors.read(
        "against origin/master (abc), all tests",
        mutantsFile(mutations).toFile(),
        repository.toFile(),
        List.of(new File("absent"), sources.toFile()),
        paths,
        Map.of(),
        withBytecode);
  }

  /**
   * Reads a run that wrote no mutants.tsv, as PIT does where it generated no mutant on the changed
   * lines, and which recorded the given changed lines with bytecode.
   */
  private PitestSurvivors runWithoutMutantsFile(Map<String, Set<Integer>> withBytecode)
      throws IOException {
    return PitestSurvivors.read(
        "against origin/master (abc), all tests",
        repository.resolve("absent/mutants.tsv").toFile(),
        repository.toFile(),
        List.of(repository.toFile()),
        Map.of(),
        Map.of(),
        withBytecode);
  }

  /** Writes a file of the repository. */
  private void write(String path, String text) throws IOException {
    Path file = repository.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  @Nested
  class TheQuotedFile {

    /** A Kotlin file may lie in a directory that does not follow its package. */
    @Test
    void aPathTheChangedLinesFileNamesIsQuotedRatherThanTheFileUnderARoot() throws IOException {
      write("gen/A.java", "g1\ng2\n");
      assertEquals(
          "Mutation testing of changed lines against origin/master (abc), all tests\n"
              + "  1 mutant on 1 of 1 changed line: 0 killed, 1 survived, 0 not reached by any test\n"
              + "  ordered by live mutants per file, then by line\n"
              + "\n"
              + "  gen/A.java\n"
              + "    2: g2\n"
              + "        survived: removed call, in m [RemovedCall]\n"
              + "\n"
              + "Live mutants on 1 line in 1 file."
              + LIVE_FOOTER,
          run(
                  Map.of("com/x/A.java", "gen/A.java"),
                  mutation("SURVIVED", "A", "A.java", 2, "removed call"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void aPathTheChangedLinesFileNamesThatNoLongerExistsFallsBackToTheRoots() throws IOException {
      assertEquals(
          "Mutation testing of changed lines against origin/master (abc), all tests\n"
              + "  1 mutant on 1 of 1 changed line: 0 killed, 1 survived, 0 not reached by any test\n"
              + "  ordered by live mutants per file, then by line\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    2: a2\n"
              + "        survived: removed call, in m [RemovedCall]\n"
              + "\n"
              + "Live mutants on 1 line in 1 file."
              + LIVE_FOOTER,
          run(
                  Map.of("com/x/A.java", "gone/A.java"),
                  mutation("SURVIVED", "A", "A.java", 2, "removed call"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void aMutantInTheDefaultPackageIsFoundByItsFileNameUnderARoot() throws IOException {
      write("src/D.java", "d1\n");
      assertEquals(
          "Mutation testing of changed lines against origin/master (abc), all tests\n"
              + "  1 mutant on 1 of 1 changed line: 0 killed, 1 survived, 0 not reached by any test\n"
              + "  ordered by live mutants per file, then by line\n"
              + "\n"
              + "  src/D.java\n"
              + "    1: d1\n"
              + "        survived: removed call, in m [RemovedCall]\n"
              + "\n"
              + "Live mutants on 1 line in 1 file."
              + LIVE_FOOTER,
          run("SURVIVED\tD\tm\t()V\tD.java\t1\tRemovedCall\t0\tremoved call for D::m")
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }
  }

  @Test
  void liveMutantsAreGroupedByFileAndLineWithTheTestsThatReachThem() throws IOException {
    assertEquals(
        "Mutation testing of changed lines against origin/master (abc), all tests\n"
            + "  4 mutants on 3 of 3 changed lines: 1 killed, 2 survived, 1 not reached by any test\n"
            + "  ordered by live mutants per file, then by line\n"
            + "\n"
            + "  src/com/x/A.java\n"
            + "    2: a2\n"
            + "        survived: negated conditional, in m [NegatedConditional]\n"
            + "        survived: removed call, in m [RemovedCall]\n"
            + "        reached by 1 test:\n"
            + "          T.t1\n"
            + "    4: a4\n"
            + "        no test reaches it: replaced return value with null, in m [ReplacedReturnValueWithNull]\n"
            + "\n"
            + "Live mutants on 2 lines in 1 file." + LIVE_FOOTER,
        run(
                mutation("NO_COVERAGE", "A", "A.java", 4, "replaced return value with null"),
                mutation("SURVIVED", "A", "A.java", 2, "negated conditional", "T.t1"),
                mutation("KILLED", "A", "A.java", 3, "removed call", "T.t2"),
                mutation("SURVIVED", "A", "A.java", 2, "removed call", "T.t1"))
            .render(DiffCoverageReport.Limits.NONE, List.of()));
  }

  @Test
  void aTimeoutCountsAsKilledAndANonViableMutantIsCountedApart() throws IOException {
    assertEquals(
        "Mutation testing of changed lines against origin/master (abc), all tests\n"
            + "  3 mutants on 3 of 3 changed lines: 2 killed (1 timed out), 0 survived, 0 not reached by any test,"
            + " 1 NON_VIABLE",
        run(
                mutation("KILLED", "A", "A.java", 1, "removed call"),
                mutation("TIMED_OUT", "A", "A.java", 2, "negated conditional"),
                mutation("NON_VIABLE", "A", "A.java", 3, "negated conditional"))
            .render(DiffCoverageReport.Limits.NONE, List.of()));
  }

  @Test
  void theKilledCountNamesTheTimeoutsAndTheMemoryErrorsAmongIt() throws IOException {
    assertEquals(
        "Mutation testing of changed lines against origin/master (abc), all tests\n"
            + "  4 mutants on 4 of 4 changed lines: 4 killed (2 timed out, 1 out of memory), 0 survived,"
            + " 0 not reached by any test",
        run(
                mutation("MEMORY_ERROR", "A", "A.java", 1, "removed call"),
                mutation("TIMED_OUT", "A", "A.java", 2, "negated conditional"),
                mutation("KILLED", "A", "A.java", 3, "negated conditional"),
                mutation("TIMED_OUT", "A", "A.java", 4, "negated conditional"))
            .render(DiffCoverageReport.Limits.NONE, List.of()));
  }

  @Nested
  class TheChangedLineCount {

    @Test
    void countsTheLinesWithAMutantAmongTheChangedLinesWithBytecode() throws IOException {
      assertEquals(
          "Mutation testing of changed lines against origin/master (abc), all tests\n"
              + "  3 mutants on 2 of 4 changed lines: 3 killed, 0 survived,"
              + " 0 not reached by any test\n"
              + "\n"
              + "PIT generates no mutant on a line that calls a logging library.",
          runRecording(
                  Map.of("com/x/A.java", Set.of(1, 2, 3), "com/x/B.java", Set.of(1)),
                  mutation("KILLED", "A", "A.java", 1, "removed call"),
                  mutation("KILLED", "A", "A.java", 1, "negated conditional"),
                  mutation("KILLED", "B", "B.java", 1, "removed call"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void aMutatedLineTheRunDidNotRecordStillCountsAsALineWithBytecode() throws IOException {
      assertEquals(
          "Mutation testing of changed lines against origin/master (abc), all tests\n"
              + "  1 mutant on 1 of 2 changed lines: 1 killed, 0 survived,"
              + " 0 not reached by any test\n"
              + "\n"
              + "PIT generates no mutant on a line that calls a logging library.",
          runRecording(
                  Map.of("com/x/A.java", Set.of(1)),
                  mutation("KILLED", "A", "A.java", 2, "removed call"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void withoutTheRecordedLinesOnlyTheLinesWithAMutantAreCounted() throws IOException {
      assertEquals(
          "Mutation testing of changed lines against origin/master (abc), all tests\n"
              + "  3 mutants on 2 changed lines: 3 killed, 0 survived, 0 not reached by any test",
          runRecording(
                  null,
                  mutation("KILLED", "A", "A.java", 1, "removed call"),
                  mutation("KILLED", "A", "A.java", 1, "negated conditional"),
                  mutation("KILLED", "A", "A.java", 2, "removed call"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void withoutTheRecordedLinesASurvivorStillGetsTheNoteOnUnmutatedLines() throws IOException {
      String report =
          runRecording(null, mutation("SURVIVED", "A", "A.java", 1, "removed call", "T.p"))
              .render(DiffCoverageReport.Limits.NONE, List.of());
      assertTrue(
          report.endsWith("PIT generates no mutant on a line that calls a logging library."),
          report);
    }

    @Test
    void aRunWithNoMutantCountsTheChangedLinesWithBytecode() throws IOException {
      assertEquals(
          "Mutation testing of changed lines against origin/master (abc), all tests\n"
              + "  no mutant: PIT generated none on the 2 changed lines\n"
              + "\n"
              + "PIT generates no mutant on a line that calls a logging library.",
          runWithoutMutantsFile(Map.of("com/x/A.java", Set.of(1, 2)))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void aRunWhoseChangedLinesHaveNoBytecodeSaysSo() throws IOException {
      assertEquals(
          "Mutation testing of changed lines against origin/master (abc), all tests\n"
              + "  no mutant: no changed line has bytecode PIT may mutate",
          runWithoutMutantsFile(Map.of()).render(DiffCoverageReport.Limits.NONE, List.of()));
    }
  }

  @Test
  void aRunInWhichNoTestReachedAnyLineSaysWhyThatCanHappen() throws IOException {
    assertEquals(
        "Mutation testing of changed lines against origin/master (abc), all tests\n"
            + "  1 mutant on 1 of 1 changed line: 0 killed, 0 survived, 1 not reached by any test\n"
            + "  ordered by live mutants per file, then by line\n"
            + "\n"
            + "No test reached any of the changed lines. Either no test of this module exercises this"
            + " code, or the tests that do failed under PIT, which leaves them out silently;"
            + " pit.log beside the report names each test that failed.\n"
            + "\n"
            + "  src/com/x/A.java\n"
            + "    1: a1\n"
            + "        no test reaches it: removed call, in m [RemovedCall]\n"
            + "\n"
            + "Live mutants on 1 line in 1 file."
            + LIVE_FOOTER,
        run(mutation("NO_COVERAGE", "A", "A.java", 1, "removed call"))
            .render(DiffCoverageReport.Limits.NONE, List.of()));
  }

  @Test
  void theFileWithMoreLiveMutantsComesFirst() throws IOException {
    assertEquals(
        "Mutation testing of changed lines against origin/master (abc), all tests\n"
            + "  3 mutants on 3 of 3 changed lines: 0 killed, 3 survived, 0 not reached by any test\n"
            + "  ordered by live mutants per file, then by line\n"
            + "\n"
            + "  src/com/x/B.java\n"
            + "    1: b1\n"
            + "        survived: removed call, in m [RemovedCall]\n"
            + "    2: b2\n"
            + "        survived: removed call, in m [RemovedCall]\n"
            + "\n"
            + "  src/com/x/A.java\n"
            + "    1: a1\n"
            + "        survived: removed call, in m [RemovedCall]\n"
            + "\n"
            + "Live mutants on 3 lines in 2 files." + LIVE_FOOTER,
        run(
                mutation("SURVIVED", "A", "A.java", 1, "removed call"),
                mutation("SURVIVED", "B", "B.java", 1, "removed call"),
                mutation("SURVIVED", "B", "B.java", 2, "removed call"))
            .render(DiffCoverageReport.Limits.NONE, List.of()));
  }

  @Test
  void theTotalLineLimitEndsTheReportAfterTheLinesItAllows() throws IOException {
    assertEquals(
        "Mutation testing of changed lines against origin/master (abc), all tests\n"
            + "  3 mutants on 3 of 3 changed lines: 0 killed, 3 survived, 0 not reached by any test\n"
            + "  ordered by live mutants per file, then by line\n"
            + "\n"
            + "  src/com/x/B.java\n"
            + "    1: b1\n"
            + "        survived: removed call, in m [RemovedCall]\n"
            + "    1 more line\n"
            + "\n"
            + "  1 more file\n"
            + "\n"
            + "Live mutants on 3 lines in 2 files." + LIVE_FOOTER,
        run(
                mutation("SURVIVED", "A", "A.java", 1, "removed call"),
                mutation("SURVIVED", "B", "B.java", 1, "removed call"),
                mutation("SURVIVED", "B", "B.java", 2, "removed call"))
            .render(new DiffCoverageReport.Limits(10, 10, 1), List.of()));
  }

  @Test
  void theReportFileHoldsWhatTheLimitsCut() throws IOException {
    PitestSurvivors report =
        run(
            mutation("SURVIVED", "A", "A.java", 1, "removed call"),
            mutation("SURVIVED", "B", "B.java", 1, "removed call"));
    Path file = repository.resolve("build/survivors.txt");

    report.writeAndRender(repository.toFile(), file.toFile(), 1, 1, 1, false, List.of());

    assertEquals(
        report.render(DiffCoverageReport.Limits.NONE, List.of()) + "\n", Files.readString(file));
  }

  @Test
  void showAllPrintsTheWholeReport() throws IOException {
    PitestSurvivors report =
        run(
            mutation("SURVIVED", "A", "A.java", 1, "removed call"),
            mutation("SURVIVED", "B", "B.java", 1, "removed call"));

    assertEquals(
        report.render(DiffCoverageReport.Limits.NONE, List.of("build/survivors.txt")),
        report.writeAndRender(
            repository.toFile(),
            repository.resolve("build/survivors.txt").toFile(),
            1,
            1,
            1,
            true,
            List.of()));
  }

  @Test
  void theTestsNamedFirstAreTheOnesReachingTheMostLiveMutants() throws IOException {
    assertEquals(
        "Mutation testing of changed lines against origin/master (abc), all tests\n"
            + "  2 mutants on 2 of 2 changed lines: 0 killed, 2 survived, 0 not reached by any test\n"
            + "  ordered by live mutants per file, then by line\n"
            + "\n"
            + "  src/com/x/A.java\n"
            + "    1: a1\n"
            + "        survived: removed call, in m [RemovedCall]\n"
            + "        reached by 5 tests, among them:\n"
            + "          T.d\n"
            + "          T.e\n"
            + "          T.a\n"
            + "\n"
            + "  src/com/x/B.java\n"
            + "    1: b1\n"
            + "        survived: removed call, in m [RemovedCall]\n"
            + "        reached by 2 tests:\n"
            + "          T.d\n"
            + "          T.e\n"
            + "\n"
            + "Live mutants on 2 lines in 2 files." + LIVE_FOOTER,
        run(
                mutation("SURVIVED", "A", "A.java", 1, "removed call", "T.a", "T.b", "T.c", "T.d", "T.e"),
                mutation("SURVIVED", "B", "B.java", 1, "removed call", "T.d", "T.e"))
            .render(DiffCoverageReport.Limits.NONE, List.of()));
  }

  /**
   * T.p reaches two live mutants through five invocations, and U.q reaches three live mutants, so
   * U.q is named first only where each invocation of T.p does not count as a test of its own.
   */
  @Test
  void theInvocationsOfOneTestShareARowAndCountAsOneTest() throws IOException {
    assertEquals(
        "Mutation testing of changed lines against origin/master (abc), all tests\n"
            + "  3 mutants on 2 of 2 changed lines: 0 killed, 3 survived, 0 not reached by any test\n"
            + "  ordered by live mutants per file, then by line\n"
            + "\n"
            + "  src/com/x/A.java\n"
            + "    1: a1\n"
            + "        survived: removed call, in m [RemovedCall]\n"
            + "        survived: negated conditional, in m [NegatedConditional]\n"
            + "        reached by 2 tests:\n"
            + "          U.q\n"
            + "          T.p[1-3, 10, 33]\n"
            + "\n"
            + "  src/com/x/B.java\n"
            + "    1: b1\n"
            + "        survived: removed call, in m [RemovedCall]\n"
            + "        reached by 1 test:\n"
            + "          U.q\n"
            + "\n"
            + "Live mutants on 2 lines in 2 files." + LIVE_FOOTER,
        run(
                mutation(
                    "SURVIVED", "A", "A.java", 1, "removed call",
                    "T.p[33]", "T.p[2]", "T.p[10]", "T.p[1]", "U.q"),
                mutation("SURVIVED", "A", "A.java", 1, "negated conditional", "T.p[3]", "U.q"),
                mutation("SURVIVED", "B", "B.java", 1, "removed call", "U.q"))
            .render(DiffCoverageReport.Limits.NONE, List.of()));
  }

  /** A range joins the invocations of one container and stops where the container changes. */
  @Test
  void consecutiveNestedInvocationsShareARange() throws IOException {
    String report =
        run(
                mutation(
                    "SURVIVED", "A", "A.java", 1, "removed call",
                    dynamic(2, 5), dynamic(2, 6), dynamic(2, 7), dynamic(3, 1)))
            .render(DiffCoverageReport.Limits.NONE, List.of());
    assertTrue(report.contains("\n          FooTest.cases[2/5-7, 3/1]\n"), report);
  }

  /**
   * A test factory that returns a dynamic test beside a dynamic container gives one test an
   * invocation at each of two levels.
   */
  @Test
  void invocationsAtTwoLevelsAreListedApart() throws IOException {
    String report =
        run(
                mutation(
                    "SURVIVED", "A", "A.java", 1, "removed call",
                    dynamic(2, 1),
                    "com.x.FooTest.[engine:junit-jupiter]/[class:com.x.FooTest]"
                        + "/[test-factory:cases()]/[dynamic-test:#2]"))
            .render(DiffCoverageReport.Limits.NONE, List.of());
    assertTrue(report.contains("\n          FooTest.cases[2, 2/1]\n"), report);
  }

  private static String dynamic(int container, int test) {
    return "com.x.FooTest.[engine:junit-jupiter]/[class:com.x.FooTest]/[test-factory:cases()]"
        + "/[dynamic-container:#" + container + "]/[dynamic-test:#" + test + "]";
  }

  @Test
  void theLimitsCutLinesAndFilesAndTheReportNamesTheFullOne() throws IOException {
    assertEquals(
        "Mutation testing of changed lines against origin/master (abc), all tests\n"
            + "  3 mutants on 3 of 3 changed lines: 0 killed, 3 survived, 0 not reached by any test\n"
            + "  ordered by live mutants per file, then by line\n"
            + "\n"
            + "  src/com/x/A.java\n"
            + "    1: a1\n"
            + "        survived: removed call, in m [RemovedCall]\n"
            + "    1 more line\n"
            + "\n"
            + "  1 more file\n"
            + "\n"
            + "Live mutants on 3 lines in 2 files." + LIVE_FOOTER + "\n"
            + "\n"
            + "Full report:\n"
            + "  build/survivors.txt",
        run(
                mutation("SURVIVED", "A", "A.java", 1, "removed call"),
                mutation("SURVIVED", "A", "A.java", 5, "removed call"),
                mutation("SURVIVED", "B", "B.java", 1, "removed call"))
            .render(new DiffCoverageReport.Limits(1, 1, 50), List.of("build/survivors.txt")));
  }

  @Test
  void aRunThatWroteNoReportSaysNoMutantWasAnalyzed() throws IOException {
    Path build = repository.resolve("build");
    Files.createDirectories(build);
    Files.writeString(build.resolve("pit.log"), "");
    PitestSurvivors report =
        PitestSurvivors.read(
            "against origin/master (abc), all tests",
            build.resolve("mutants.tsv").toFile(),
            repository.toFile(),
            List.of(repository.toFile()),
            Map.of(),
            Map.of(),
            null);

    assertEquals(
        "Mutation testing of changed lines against origin/master (abc), all tests\n"
            + "  no mutant: PIT generated none on the changed lines\n"
            + "\n"
            + "PIT generates no mutant on a line that calls a logging library.\n"
            + "\n"
            + "Full report:\n"
            + "  build/survivors.txt\n"
            + "  build/pit.log",
        report.writeAndRender(
            repository.toFile(),
            build.resolve("survivors.txt").toFile(),
            10,
            10,
            50,
            false,
            List.of("build/index.html", "build/pit.log")));
  }

  /** The report quotes no text for a line it cannot decode, and still reports the mutant. */
  @Test
  void aSourceFileThatIsNotUtf8LeavesTheLineUnquoted() throws IOException {
    Path sources = repository.resolve("src");
    Files.createDirectories(sources.resolve("com/x"));
    Files.write(sources.resolve("com/x/A.java"), new byte[] {(byte) 0xff, '\n'});
    PitestSurvivors report =
        PitestSurvivors.read(
            "against origin/master (abc), all tests",
            mutantsFile(mutation("SURVIVED", "A", "A.java", 1, "removed call")).toFile(),
            repository.toFile(),
            List.of(sources.toFile()),
            Map.of(),
            Map.of(),
            Map.of());

    assertEquals(
        "Mutation testing of changed lines against origin/master (abc), all tests\n"
            + "  1 mutant on 1 of 1 changed line: 0 killed, 1 survived, 0 not reached by any test\n"
            + "  ordered by live mutants per file, then by line\n"
            + "\n"
            + "  src/com/x/A.java\n"
            + "    1: \n"
            + "        survived: removed call, in m [RemovedCall]\n"
            + "\n"
            + "Live mutants on 1 line in 1 file."
            + LIVE_FOOTER,
        report.render(DiffCoverageReport.Limits.NONE, List.of()));
  }

  @Test
  void aLambdaIsNamedByTheMethodThatHoldsIt() {
    assertEquals("a lambda in check", PitestSurvivors.readableMethod("lambda$check$0"));
  }

  @Test
  void aConstructorIsNamedAsSuch() {
    assertEquals("a constructor", PitestSurvivors.readableMethod("<init>"));
  }

  private static final String SCOPE =
      "Mutation testing of changed lines against origin/master (abc), all tests\n";

  /**
   * Reads a run whose only source is com/x/A.java with the given text, and every line of which
   * is a changed line with bytecode.
   */
  private PitestSurvivors runOn(String source, String... mutations) throws IOException {
    Set<Integer> changed = new TreeSet<>();
    for (int line = 1; line <= source.split("\n").length; line++) {
      changed.add(line);
    }
    return runOn("A.java", changed, source, mutations);
  }

  /**
   * Reads a run whose only source is the given file of package com.x, with the given text, whose
   * changed lines with bytecode are the given ones.
   */
  private PitestSurvivors runOn(
      String fileName, Set<Integer> changed, String source, String... mutations)
      throws IOException {
    return runOn(Map.of(fileName, source), Map.of(fileName, changed), mutations);
  }

  /**
   * Reads a run whose sources are the given files of package com.x, each with its text, and whose
   * changed lines with bytecode are the given ones of each file.
   */
  private PitestSurvivors runOn(
      Map<String, String> sourceOf, Map<String, Set<Integer>> changedOf, String... mutations)
      throws IOException {
    Path sources = repository.resolve("src");
    Files.createDirectories(sources.resolve("com/x"));
    for (Map.Entry<String, String> file : sourceOf.entrySet()) {
      Files.writeString(sources.resolve("com/x/" + file.getKey()), file.getValue());
    }
    Map<String, Set<Integer>> changed = new HashMap<>();
    changedOf.forEach((fileName, lines) -> changed.put("com/x/" + fileName, lines));
    return PitestSurvivors.read(
        "against origin/master (abc), all tests",
        mutantsFile(mutations).toFile(),
        repository.toFile(),
        List.of(sources.toFile()),
        Map.of(),
        changed,
        changed);
  }

  @Nested
  class TheEquivalentMarker {

    /**
     * Returns the mutants.tsv line for a mutant of the given class of package {@code com.x}, in
     * file A.java, made by a mutator of package {@code org.pitest.mutators}, covered by no test.
     */
    private String row(
        String status,
        String className,
        String method,
        String descriptor,
        int line,
        String mutator,
        int index,
        String description) {
      return status + "\tcom.x." + className + "\t" + method + "\t" + descriptor + "\tA.java\t"
          + line + "\torg.pitest.mutators." + mutator + "\t" + index + "\t" + description;
    }

    @Test
    void aKilledMutantKeepsItsNumberSoTheLiveOneKeepsItsId() throws IOException {
      assertEquals(
          SCOPE
              + "  2 mutants on 1 of 1 changed line: 1 killed, 1 survived, 0 not reached by any test;"
              + " 1 of the live ones acknowledged as equivalent\n"
              + "\n"
              + "Live mutants acknowledged as equivalent:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x();\n"
              + "        survived: replaced math, in m [MathMutator#2]\n"
              + "          reason: why",
          runOn(
                  "x(); // mutant: equivalent MathMutator#2 -- why\n",
                  mutation("KILLED", "A", "A.java", 1, "MathMutator", 3, "replaced math"),
                  mutation("SURVIVED", "A", "A.java", 1, "MathMutator", 7, "replaced math"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void aMutantNoTestReachesIsAcknowledgedAsASurvivorIs() throws IOException {
      assertEquals(
          SCOPE
              + "  1 mutant on 1 of 1 changed line: 0 killed, 0 survived, 1 not reached by any test;"
              + " 1 of the live ones acknowledged as equivalent\n"
              + "\n"
              + PitestSurvivors.NOTHING_REACHED
              + "\n\n"
              + "Live mutants acknowledged as equivalent:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x();\n"
              + "        no test reaches it: replaced math, in m [MathMutator]\n"
              + "          reason: why",
          runOn(
                  "x(); // mutant: equivalent MathMutator -- why\n",
                  mutation("NO_COVERAGE", "A", "A.java", 1, "MathMutator", 0, "replaced math"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void aMarkerWithOneIdThatNamesNoMutantIsListedAndItsOtherIdsStillAcknowledge()
        throws IOException {
      assertEquals(
          SCOPE
              + "  1 mutant on 1 of 1 changed line: 0 killed, 1 survived, 0 not reached by any test;"
              + " 1 of the live ones acknowledged as equivalent\n"
              + "\n"
              + "Markers to correct:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x(); // mutant: equivalent MathMutator, VoidMethodCallMutator -- why\n"
              + "        VoidMethodCallMutator: no mutant on the line has this id\n"
              + "        the line has MathMutator (SURVIVED)\n"
              + "\n"
              + PitestSurvivors.MARKERS_TO_CORRECT
              + "\n\n"
              + "Live mutants acknowledged as equivalent:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x();\n"
              + "        survived: replaced math, in m [MathMutator]\n"
              + "          reason: why",
          runOn(
                  "x(); // mutant: equivalent MathMutator, VoidMethodCallMutator -- why\n",
                  mutation("SURVIVED", "A", "A.java", 1, "MathMutator", 0, "replaced math"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void aMarkerOnALineTheChangeLeavesIsNotRead() throws IOException {
      assertEquals(
          SCOPE
              + "  no mutant: PIT generated none on the 1 changed line\n\n"
              + PitestSurvivors.AVOIDED_CALLS,
          runOn("A.java", Set.of(2), "x(); // mutant: equivalent MathMutator -- why\ny();\n")
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void aKotlinFileIsReadByTheRulesOfKotlin() throws IOException {
      // Kotlin block comments nest, so the comment ends at the second close and the marker after
      // it counts; read as Java, the quote after the first close would open a string.
      assertEquals(
          SCOPE
              + "  1 mutant on 1 of 1 changed line: 0 killed, 1 survived, 0 not reached by any test;"
              + " 1 of the live ones acknowledged as equivalent\n"
              + "\n"
              + "Live mutants acknowledged as equivalent:\n"
              + "\n"
              + "  src/com/x/A.kt\n"
              + "    1: /* a /* b */ \" */ x()\n"
              + "        survived: replaced math, in m [MathMutator]\n"
              + "          reason: why",
          runOn(
                  "A.kt",
                  Set.of(1),
                  "/* a /* b */ \" */ x() // mutant: equivalent MathMutator -- why\n",
                  mutation("SURVIVED", "A", "A.kt", 1, "MathMutator", 0, "replaced math"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void anAcknowledgedMutantLeavesTheListOfWorkAndStaysInTheCounts() throws IOException {
      assertEquals(
          SCOPE
              + "  3 mutants on 1 of 1 changed line: 0 killed, 3 survived, 0 not reached by any test;"
              + " 1 of the live ones acknowledged as equivalent\n"
              + "  ordered by live mutants per file, then by line\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: if (a || b) {\n"
              + "        survived: removed conditional, in m [RemoveConditionalMutator_EQUAL_ELSE#2]\n"
              + "        survived: negated conditional, in m [NegateConditionalsMutator]\n"
              + "        reached by 1 test:\n"
              + "          T.t1\n"
              + "\n"
              + "Live mutants on 1 line in 1 file."
              + LIVE_FOOTER
              + "\n\n"
              + "Live mutants acknowledged as equivalent:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: if (a || b) {\n"
              + "        survived: removed conditional, in m [RemoveConditionalMutator_EQUAL_ELSE#1]\n"
              + "          reason: a is checked before",
          runOn(
                  "if (a || b) { // mutant: equivalent RemoveConditionalMutator_EQUAL_ELSE#1 --"
                      + " a is checked before\n",
                  mutation(
                      "SURVIVED", "A", "A.java", 1, "RemoveConditionalMutator_EQUAL_ELSE", 6,
                      "removed conditional", "T.t1"),
                  mutation(
                      "SURVIVED", "A", "A.java", 1, "RemoveConditionalMutator_EQUAL_ELSE", 4,
                      "removed conditional", "T.t2"),
                  mutation(
                      "SURVIVED", "A", "A.java", 1, "NegateConditionalsMutator", 4,
                      "negated conditional", "T.t1"))
              .render(DiffCoverageReport.Limits.NONE, List.of()),
          "#1 is the mutant of the lower instruction index whatever the order PIT reports them in,"
              + " and only the live mutants left in the list name the tests that reach them");
    }

    @Test
    void whereEveryLiveMutantIsAcknowledgedTheReportAsksForNothing() throws IOException {
      assertEquals(
          SCOPE
              + "  1 mutant on 1 of 1 changed line: 0 killed, 1 survived, 0 not reached by any test;"
              + " 1 of the live ones acknowledged as equivalent\n"
              + "\n"
              + "Live mutants acknowledged as equivalent:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x();\n"
              + "        survived: replaced math, in m [MathMutator]\n"
              + "          reason: why",
          runOn(
                  "x(); // mutant: equivalent MathMutator -- why\n",
                  mutation("SURVIVED", "A", "A.java", 1, "MathMutator", 0, "replaced math"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void numbersFollowTheMethodItsDescriptorTheClassAndTheIndexNotTheOrderPitReports()
        throws IOException {
      // Each pair of rows differs in one key, PIT reports the row that sorts second first, and the
      // descriptions sort the other way, so only the key under test can give the expected numbers.
      assertEquals(
          SCOPE
              + "  8 mutants on 4 of 4 changed lines: 0 killed, 8 survived, 0 not reached by any test\n"
              + "  ordered by live mutants per file, then by line\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: by method\n"
              + "        survived: a, in m [MathMutator#2]\n"
              + "        survived: b, in a lambda in m [MathMutator#1]\n"
              + "    2: by descriptor\n"
              + "        survived: a, in m [MathMutator#2]\n"
              + "        survived: b, in m [MathMutator#1]\n"
              + "    3: by class\n"
              + "        survived: a, in m [MathMutator#2]\n"
              + "        survived: b, in m [MathMutator#1]\n"
              + "    4: by index\n"
              + "        survived: a, in m [MathMutator#2]\n"
              + "        survived: b, in m [MathMutator#1]\n"
              + "\n"
              + "Live mutants on 4 lines in 1 file."
              + LIVE_FOOTER,
          runOn(
                  "by method\nby descriptor\nby class\nby index\n",
                  row("SURVIVED", "A", "m", "()V", 1, "MathMutator", 0, "a"),
                  row("SURVIVED", "A", "lambda$m$0", "()V", 1, "MathMutator", 0, "b"),
                  row("SURVIVED", "A", "m", "(J)V", 2, "MathMutator", 0, "a"),
                  row("SURVIVED", "A", "m", "(I)V", 2, "MathMutator", 0, "b"),
                  row("SURVIVED", "A$B", "m", "()V", 3, "MathMutator", 0, "a"),
                  row("SURVIVED", "A", "m", "()V", 3, "MathMutator", 0, "b"),
                  row("SURVIVED", "A", "m", "()V", 4, "MathMutator", 7, "a"),
                  row("SURVIVED", "A", "m", "()V", 4, "MathMutator", 3, "b"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void numbersOrderMethodAndClassNamesWithEachRunOfDigitsAsANumber() throws IOException {
      // javac numbers lambdas and anonymous classes with one counter per class, so a lambda added
      // above both renumbers $8 and $9 to $9 and $10, and their order has to stay the same. Lines 1
      // and 3 report their pair in reverse order and lines 2 and 4 in order, because sorting two
      // mutants compares them in one direction only.
      assertEquals(
          SCOPE
              + "  8 mutants on 4 of 4 changed lines: 0 killed, 8 survived, 0 not reached by any test\n"
              + "  ordered by live mutants per file, then by line\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: more digits in a method\n"
              + "        survived: a, in a lambda in m [MathMutator#2]\n"
              + "        survived: b, in a lambda in m [MathMutator#1]\n"
              + "    2: more digits in a class\n"
              + "        survived: b, in m [MathMutator#1]\n"
              + "        survived: a, in m [MathMutator#2]\n"
              + "    3: as many digits\n"
              + "        survived: a, in a lambda in m [MathMutator#2]\n"
              + "        survived: b, in a lambda in m [MathMutator#1]\n"
              + "    4: one class name starts the other\n"
              + "        survived: b, in m [MathMutator#1]\n"
              + "        survived: a, in m [MathMutator#2]\n"
              + "\n"
              + "Live mutants on 4 lines in 1 file."
              + LIVE_FOOTER,
          runOn(
                  "more digits in a method\nmore digits in a class\nas many digits\n"
                      + "one class name starts the other\n",
                  row("SURVIVED", "A", "lambda$m$10", "()V", 1, "MathMutator", 0, "a"),
                  row("SURVIVED", "A", "lambda$m$9", "()V", 1, "MathMutator", 0, "b"),
                  row("SURVIVED", "A$9", "m", "()V", 2, "MathMutator", 0, "b"),
                  row("SURVIVED", "A$10", "m", "()V", 2, "MathMutator", 0, "a"),
                  row("SURVIVED", "A", "lambda$m$19", "()V", 3, "MathMutator", 0, "a"),
                  row("SURVIVED", "A", "lambda$m$18", "()V", 3, "MathMutator", 0, "b"),
                  row("SURVIVED", "A", "m", "()V", 4, "MathMutator", 0, "b"),
                  row("SURVIVED", "A$1", "m", "()V", 4, "MathMutator", 0, "a"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void aMarkerThatAcknowledgesNoLiveMutantIsListedWithTheIdsOfItsLine() throws IOException {
      assertEquals(
          SCOPE
              + "  8 mutants on 6 of 7 changed lines: 2 killed (1 timed out), 5 survived,"
              + " 0 not reached by any test, 1 NON_VIABLE;"
              + " 1 of the live ones acknowledged as equivalent\n"
              + "  ordered by live mutants per file, then by line\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x();\n"
              + "        survived: removed conditional, in m [RemoveConditionalMutator_EQUAL_ELSE#1]\n"
              + "        survived: removed conditional, in m [RemoveConditionalMutator_EQUAL_ELSE#2]\n"
              + "    3: z();\n"
              + "        survived: replaced math, in m [MathMutator]\n"
              + "    7: t();\n"
              + "        survived: replaced math, in m [MathMutator]\n"
              + "\n"
              + "Live mutants on 3 lines in 1 file."
              + LIVE_FOOTER
              + "\n\n"
              + "Markers to correct:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x(); // mutant: equivalent RemoveConditionalMutator_EQUAL_ELSE -- one of two\n"
              + "        RemoveConditionalMutator_EQUAL_ELSE: no mutant on the line has this id\n"
              + "        the line has RemoveConditionalMutator_EQUAL_ELSE#1 (SURVIVED),"
              + " RemoveConditionalMutator_EQUAL_ELSE#2 (SURVIVED)\n"
              + "    2: y(); /* mutant: equivalent */ // mutant: equivalent VoidMethodCallMutator"
              + " -- was untested\n"
              + "        the marker does not parse; write it as"
              + " // mutant: equivalent <id> -- <reason>\n"
              + "        VoidMethodCallMutator: the tests kill this mutant, so it is not equivalent\n"
              + "        the line has VoidMethodCallMutator (KILLED)\n"
              + "    3: z(); // mutant: equivalent\n"
              + "        the marker does not parse; write it as"
              + " // mutant: equivalent <id> -- <reason>\n"
              + "        the line has MathMutator (SURVIVED)\n"
              + "    4: w(); // mutant: equivalent MathMutator -- gone\n"
              + "        MathMutator: no mutant on the line has this id\n"
              + "        PIT generated no mutant on the line\n"
              + "    6: u(); // mutant: equivalent MathMutator, NegateConditionalsMutator -- slow\n"
              + "        MathMutator: PIT reports this mutant as TIMED_OUT\n"
              + "        NegateConditionalsMutator: PIT reports this mutant as NON_VIABLE\n"
              + "        the line has MathMutator (TIMED_OUT), NegateConditionalsMutator (NON_VIABLE)\n"
              + "\n"
              + PitestSurvivors.MARKERS_TO_CORRECT
              + "\n\n"
              + "Live mutants acknowledged as equivalent:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    5: v();\n"
              + "        survived: replaced math, in m [MathMutator]\n"
              + "          reason: still holds"
              + "\n\n"
              + PitestSurvivors.AVOIDED_CALLS,
          runOn(
                  "x(); // mutant: equivalent RemoveConditionalMutator_EQUAL_ELSE -- one of two\n"
                      + "y(); /* mutant: equivalent */ // mutant: equivalent VoidMethodCallMutator"
                      + " -- was untested\n"
                      + "z(); // mutant: equivalent\n"
                      + "w(); // mutant: equivalent MathMutator -- gone\n"
                      + "v(); // mutant: equivalent MathMutator -- still holds\n"
                      + "u(); // mutant: equivalent MathMutator, NegateConditionalsMutator -- slow\n"
                      + "t();\n",
                  mutation(
                      "SURVIVED", "A", "A.java", 1, "RemoveConditionalMutator_EQUAL_ELSE", 4,
                      "removed conditional"),
                  mutation(
                      "SURVIVED", "A", "A.java", 1, "RemoveConditionalMutator_EQUAL_ELSE", 6,
                      "removed conditional"),
                  mutation("KILLED", "A", "A.java", 2, "VoidMethodCallMutator", 0, "removed call"),
                  mutation("SURVIVED", "A", "A.java", 3, "MathMutator", 0, "replaced math"),
                  mutation("SURVIVED", "A", "A.java", 5, "MathMutator", 0, "replaced math"),
                  mutation("TIMED_OUT", "A", "A.java", 6, "MathMutator", 0, "replaced math"),
                  mutation(
                      "NON_VIABLE", "A", "A.java", 6, "NegateConditionalsMutator", 0,
                      "negated conditional"),
                  mutation("SURVIVED", "A", "A.java", 7, "MathMutator", 0, "replaced math"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void theConsoleLimitsHoldAcrossTheLiveListTheMarkersAndTheAcknowledgedMutants()
        throws IOException {
      assertEquals(
          SCOPE
              + "  3 mutants on 3 of 3 changed lines: 1 killed, 2 survived, 0 not reached by any test;"
              + " 1 of the live ones acknowledged as equivalent\n"
              + "  ordered by live mutants per file, then by line\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x();\n"
              + "        survived: replaced math, in m [MathMutator]\n"
              + "\n"
              + "Live mutants on 1 line in 1 file."
              + LIVE_FOOTER
              + "\n\n"
              + "Markers to correct:\n"
              + "\n"
              + "  1 more file\n"
              + "\n"
              + PitestSurvivors.MARKERS_TO_CORRECT
              + "\n\n"
              + "Live mutants acknowledged as equivalent:\n"
              + "\n"
              + "  1 more file",
          runOn(
                  "x();\n"
                      + "y(); // mutant: equivalent VoidMethodCallMutator -- was untested\n"
                      + "v(); // mutant: equivalent MathMutator -- still holds\n",
                  mutation("SURVIVED", "A", "A.java", 1, "MathMutator", 0, "replaced math"),
                  mutation("KILLED", "A", "A.java", 2, "VoidMethodCallMutator", 0, "removed call"),
                  mutation("SURVIVED", "A", "A.java", 3, "MathMutator", 0, "replaced math"))
              .render(new DiffCoverageReport.Limits(10, 10, 1), List.of()));
    }

    @Test
    void theMarkersAndTheAcknowledgedMutantsAreListedInTheOrderOfTheirPaths() throws IOException {
      String source =
          "x(); // mutant: equivalent MathMutator -- why\n"
              + "y(); // mutant: equivalent VoidMethodCallMutator -- gone\n";
      assertEquals(
          SCOPE
              + "  2 mutants on 2 of 4 changed lines: 0 killed, 2 survived, 0 not reached by any test;"
              + " 2 of the live ones acknowledged as equivalent\n"
              + "\n"
              + "Markers to correct:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    2: y(); // mutant: equivalent VoidMethodCallMutator -- gone\n"
              + "        VoidMethodCallMutator: no mutant on the line has this id\n"
              + "        PIT generated no mutant on the line\n"
              + "\n"
              + "  src/com/x/C.java\n"
              + "    2: y(); // mutant: equivalent VoidMethodCallMutator -- gone\n"
              + "        VoidMethodCallMutator: no mutant on the line has this id\n"
              + "        PIT generated no mutant on the line\n"
              + "\n"
              + PitestSurvivors.MARKERS_TO_CORRECT
              + "\n\n"
              + "Live mutants acknowledged as equivalent:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x();\n"
              + "        survived: replaced math, in m [MathMutator]\n"
              + "          reason: why\n"
              + "\n"
              + "  src/com/x/C.java\n"
              + "    1: x();\n"
              + "        survived: replaced math, in m [MathMutator]\n"
              + "          reason: why\n"
              + "\n"
              + PitestSurvivors.AVOIDED_CALLS,
          runOn(
                  Map.of("C.java", source, "A.java", source),
                  Map.of("C.java", Set.of(1, 2), "A.java", Set.of(1, 2)),
                  mutation("SURVIVED", "C", "C.java", 1, "MathMutator", 0, "replaced math"),
                  mutation("SURVIVED", "A", "A.java", 1, "MathMutator", 0, "replaced math"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void theMarkersCutByTheConsoleLimitsAreCountedInLinesAndFiles() throws IOException {
      String source =
          "x(); // mutant: equivalent\ny(); // mutant: equivalent\nz(); // mutant: equivalent\n";
      assertEquals(
          SCOPE
              + "  no mutant: PIT generated none on the 9 changed lines\n"
              + "\n"
              + "Markers to correct:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x(); // mutant: equivalent\n"
              + "        the marker does not parse; write it as"
              + " // mutant: equivalent <id> -- <reason>\n"
              + "        PIT generated no mutant on the line\n"
              + "    2 more lines\n"
              + "\n"
              + "  2 more files\n"
              + "\n"
              + PitestSurvivors.MARKERS_TO_CORRECT
              + "\n\n"
              + PitestSurvivors.AVOIDED_CALLS,
          runOn(
                  Map.of("A.java", source, "B.java", source, "C.java", source),
                  Map.of(
                      "A.java", Set.of(1, 2, 3),
                      "B.java", Set.of(1, 2, 3),
                      "C.java", Set.of(1, 2, 3)))
              .render(new DiffCoverageReport.Limits(1, 1, 10), List.of()));
    }

    @Test
    void aMutantOnALineTheWorkingTreeNoLongerHasIsListedWithoutAMarker() throws IOException {
      assertEquals(
          SCOPE
              + "  1 mutant on 1 of 1 changed line: 0 killed, 1 survived, 0 not reached by any test\n"
              + "  ordered by live mutants per file, then by line\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    3: \n"
              + "        survived: replaced math, in m [MathMutator]\n"
              + "\n"
              + "Live mutants on 1 line in 1 file."
              + LIVE_FOOTER,
          runOn(
                  "A.java",
                  Set.of(3),
                  "x(); // mutant: equivalent MathMutator -- why\n",
                  mutation("SURVIVED", "A", "A.java", 3, "MathMutator", 0, "replaced math"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void aMutantOfAFileNoSourceRootHoldsIsListedWithoutAMarker() throws IOException {
      assertEquals(
          SCOPE
              + "  2 mutants on 2 of 2 changed lines: 0 killed, 2 survived, 0 not reached by any test;"
              + " 1 of the live ones acknowledged as equivalent\n"
              + "  ordered by live mutants per file, then by line\n"
              + "\n"
              + "  com/x/B.java\n"
              + "    1: \n"
              + "        survived: replaced math, in m [MathMutator]\n"
              + "\n"
              + "Live mutants on 1 line in 1 file."
              + LIVE_FOOTER
              + "\n\n"
              + "Live mutants acknowledged as equivalent:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x();\n"
              + "        survived: replaced math, in m [MathMutator]\n"
              + "          reason: why",
          runOn(
                  "A.java",
                  Set.of(1),
                  "x(); // mutant: equivalent MathMutator -- why\n",
                  mutation("SURVIVED", "A", "A.java", 1, "MathMutator", 0, "replaced math"),
                  mutation("SURVIVED", "B", "B.java", 1, "MathMutator", 0, "replaced math"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }
  }

  @Nested
  class TheIgnoreMarker {

    @Test
    void onAMarkedLineEveryLiveMutantIsListedApart() throws IOException {
      assertEquals(
          SCOPE
              + "  3 mutants on 2 of 2 changed lines: 0 killed, 2 survived, 1 not reached by any test;"
              + " 2 of the live ones on lines marked diff-coverage: ignore\n"
              + "  ordered by live mutants per file, then by line\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    2: y();\n"
              + "        survived: removed call, in m [VoidMethodCallMutator]\n"
              + "        reached by 1 test:\n"
              + "          T.t1\n"
              + "\n"
              + "Live mutants on 1 line in 1 file."
              + LIVE_FOOTER
              + "\n\n"
              + "Live mutants on lines marked diff-coverage: ignore:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x(); // diff-coverage: ignore -- debug output only\n"
              + "        no test reaches it: replaced math, in m [MathMutator]\n"
              + "        survived: removed call, in m [VoidMethodCallMutator]",
          runOn(
                  "x(); // diff-coverage: ignore -- debug output only\ny();\n",
                  mutation("NO_COVERAGE", "A", "A.java", 1, "MathMutator", 0, "replaced math"),
                  mutation(
                      "SURVIVED", "A", "A.java", 1, "VoidMethodCallMutator", 0, "removed call",
                      "T.t1"),
                  mutation(
                      "SURVIVED", "A", "A.java", 2, "VoidMethodCallMutator", 0, "removed call",
                      "T.t1"))
              .render(DiffCoverageReport.Limits.NONE, List.of()),
          "the marker states that the behavior of its line needs no test, whether a test reaches"
              + " the mutant or not; the survivor on the unmarked line stays live");
    }

    @Test
    void anEquivalentMarkerOnAMarkedLineAcknowledgesTheMutantItNames() throws IOException {
      assertEquals(
          SCOPE
              + "  2 mutants on 1 of 1 changed line: 0 killed, 0 survived, 2 not reached by any test;"
              + " 1 of the live ones acknowledged as equivalent;"
              + " 1 of the live ones on lines marked diff-coverage: ignore\n"
              + "\n"
              + "Live mutants acknowledged as equivalent:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x(); // diff-coverage: ignore -- debug output only\n"
              + "        no test reaches it: replaced math, in m [MathMutator]\n"
              + "          reason: why\n"
              + "\n"
              + "Live mutants on lines marked diff-coverage: ignore:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x(); // diff-coverage: ignore -- debug output only\n"
              + "        no test reaches it: removed call, in m [VoidMethodCallMutator]",
          runOn(
                  "x(); // diff-coverage: ignore -- debug output only"
                      + " // mutant: equivalent MathMutator -- why\n",
                  mutation("NO_COVERAGE", "A", "A.java", 1, "MathMutator", 0, "replaced math"),
                  mutation(
                      "NO_COVERAGE", "A", "A.java", 1, "VoidMethodCallMutator", 0, "removed call"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void whereEveryMutantIsOnAMarkedLineTheReportAsksForNothing() throws IOException {
      assertEquals(
          SCOPE
              + "  1 mutant on 1 of 1 changed line: 0 killed, 0 survived, 1 not reached by any test;"
              + " 1 of the live ones on lines marked diff-coverage: ignore\n"
              + "\n"
              + "Live mutants on lines marked diff-coverage: ignore:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x(); /* diff-coverage: ignore -- debug output only */\n"
              + "        no test reaches it: replaced math, in m [MathMutator]",
          runOn(
                  "x(); /* diff-coverage: ignore -- debug output only */\n",
                  mutation("NO_COVERAGE", "A", "A.java", 1, "MathMutator", 0, "replaced math"))
              .render(DiffCoverageReport.Limits.NONE, List.of()),
          "a run whose only unreached mutants are on marked lines does not suggest that the tests"
              + " failed under PIT");
    }

    @Test
    void aRunWithAnUnreachedMutantOnAnUnmarkedLineStillSuggestsThatTheTestsFailed()
        throws IOException {
      assertEquals(
          SCOPE
              + "  2 mutants on 2 of 2 changed lines: 0 killed, 0 survived, 2 not reached by any"
              + " test; 1 of the live ones on lines marked diff-coverage: ignore\n"
              + "  ordered by live mutants per file, then by line\n"
              + "\n"
              + PitestSurvivors.NOTHING_REACHED
              + "\n\n"
              + "  src/com/x/A.java\n"
              + "    2: y();\n"
              + "        no test reaches it: replaced math, in m [MathMutator]\n"
              + "\n"
              + "Live mutants on 1 line in 1 file."
              + LIVE_FOOTER
              + "\n\n"
              + "Live mutants on lines marked diff-coverage: ignore:\n"
              + "\n"
              + "  src/com/x/A.java\n"
              + "    1: x(); // diff-coverage: ignore -- debug output only\n"
              + "        no test reaches it: replaced math, in m [MathMutator]",
          runOn(
                  "x(); // diff-coverage: ignore -- debug output only\ny();\n",
                  mutation("NO_COVERAGE", "A", "A.java", 1, "MathMutator", 0, "replaced math"),
                  mutation("NO_COVERAGE", "A", "A.java", 2, "MathMutator", 0, "replaced math"))
              .render(DiffCoverageReport.Limits.NONE, List.of()));
    }

    @Test
    void anUnmarkedLineKeepsAMutantNoTestReachesInTheList() throws IOException {
      assertEquals(
          SCOPE
              + "  1 mutant on 1 of 1 changed line: 0 killed, 0 survived, 1 not reached by any test\n"
              + "  ordered by live mutants per file, then by line\n"
              + "\n"
              + PitestSurvivors.NOTHING_REACHED
              + "\n\n"
              + "  src/com/x/A.java\n"
              + "    1: x(); // diff-coverage: ignored-until-1.2\n"
              + "        no test reaches it: replaced math, in m [MathMutator]\n"
              + "\n"
              + "Live mutants on 1 line in 1 file."
              + LIVE_FOOTER,
          runOn(
                  "x(); // diff-coverage: ignored-until-1.2\n",
                  mutation("NO_COVERAGE", "A", "A.java", 1, "MathMutator", 0, "replaced math"))
              .render(DiffCoverageReport.Limits.NONE, List.of()),
          "the marker is a whole word, so a longer word that starts with it marks nothing");
    }
  }

  @Nested
  class TestNames {

    @Test
    void aJUnit4TestIsNamedByClassAndMethod() {
      assertEquals(
          "FooTest.bar",
          PitestSurvivors.shortTestName("com.x.FooTest.bar(com.x.FooTest)").toString());
    }

    /** {@code @Parameters(name = "{0}")} puts the parameter in brackets, whatever its digits. */
    @Test
    void aNumberInBracketsThatIsNoIndexStaysInTheName() {
      PitestSurvivors.TestName name =
          PitestSurvivors.shortTestName("com.x.FooTest.bar[12345678901](com.x.FooTest)");
      assertAll(
          () -> assertEquals("FooTest.bar[12345678901]", name.name(), "name"),
          () -> assertEquals(List.of(), name.invocation(), "invocation"));
    }

    @Test
    void aNumberWithALeadingZeroInBracketsStaysInTheName() {
      PitestSurvivors.TestName name =
          PitestSurvivors.shortTestName("com.x.FooTest.bar[007](com.x.FooTest)");
      assertAll(
          () -> assertEquals("FooTest.bar[007]", name.name(), "name"),
          () -> assertEquals(List.of(), name.invocation(), "invocation"));
    }

    @Test
    void theFirstJUnit4IndexIsZero() {
      assertEquals(
          List.of(0),
          PitestSurvivors.shortTestName("com.x.FooTest.bar[0](com.x.FooTest)").invocation());
    }

    @Test
    void aTenDigitNumberInBracketsIsNoIndex() {
      assertEquals(
          "FooTest.bar[2147483648]",
          PitestSurvivors.shortTestName("com.x.FooTest.bar[2147483648](com.x.FooTest)").toString());
    }

    @Test
    void aNineDigitNumberInBracketsIsAnIndex() {
      assertEquals(
          List.of(123456789),
          PitestSurvivors.shortTestName("com.x.FooTest.bar[123456789](com.x.FooTest)")
              .invocation());
    }

    @Test
    void aJUnit4ParameterizedTestIsNamedByClassMethodAndIndex() {
      assertEquals(
          "FooTest.bar[3]",
          PitestSurvivors.shortTestName("com.x.FooTest.bar[3](com.x.FooTest)").toString());
    }

    /**
     * {@code @Parameters(name = "{index}: fib({0})")} puts parentheses and a dot in the brackets, so
     * the method name ends at the parenthesis that opens the class name.
     */
    @Test
    void aJUnit4NameWithParenthesesAndADotKeepsThemInTheName() {
      PitestSurvivors.TestName name =
          PitestSurvivors.shortTestName("com.x.FibTest.test[0: fib(1.5)](com.x.FibTest)");
      assertAll(
          () -> assertEquals("FibTest.test[0: fib(1.5)]", name.name(), "name"),
          () -> assertEquals(List.of(), name.invocation(), "invocation"));
    }

    @Test
    void aNameThatEndsInAnOpenParenthesisIsCutThere() {
      assertEquals("FooTest.bar", PitestSurvivors.shortTestName("com.x.FooTest.bar(").toString());
    }

    @Test
    void aNameWithNoParenthesisIsNamedByClassAndMethod() {
      assertEquals("FooTest.bar", PitestSurvivors.shortTestName("com.x.FooTest.bar").toString());
    }

    static Stream<Arguments> platformIds() {
      return Stream.of(
          argumentSet(
              "Jupiter method",
              "com.x.FooTest.[engine:junit-jupiter]/[class:com.x.FooTest]/[method:bar()]",
              "FooTest.bar",
              List.of()),
          argumentSet(
              "Jupiter class",
              "com.x.FooTest.[engine:junit-jupiter]/[class:com.x.FooTest]",
              "FooTest",
              List.of()),
          argumentSet(
              "Jupiter method with an array parameter",
              "com.x.FooTest.[engine:junit-jupiter]/[class:com.x.FooTest]"
                  + "/[method:bar(java.lang.String%5B%5D)]",
              "FooTest.bar",
              List.of()),
          argumentSet(
              "Jupiter test template in a nested class",
              "org.postgresql.util.internal.PgBufferedOutputStreamTest."
                  + "[engine:junit-jupiter]/[class:org.postgresql.util.internal.PgBufferedOutputStreamTest]"
                  + "/[nested-class:ZeroTests]/[test-template:bufferFlushedOnlyWhenFull(int, int)]"
                  + "/[test-template-invocation:#38]",
              "PgBufferedOutputStreamTest$ZeroTests.bufferFlushedOnlyWhenFull",
              List.of(38)),
          argumentSet(
              "Jupiter method of a nested class inherited from another class",
              "com.x.FooTest.[engine:junit-jupiter]/[class:com.x.FooTest]"
                  + "/[fq-nested-class:com.x.Base$Inner]/[method:bar()]",
              "Base$Inner.bar",
              List.of()),
          argumentSet(
              "Jupiter dynamic test in a dynamic container",
              "com.x.FooTest.[engine:junit-jupiter]/[class:com.x.FooTest]"
                  + "/[test-factory:cases()]/[dynamic-container:#2]/[dynamic-test:#5]",
              "FooTest.cases",
              List.of(2, 5)),
          argumentSet(
              "Jupiter dynamic test whose index does not fit an int",
              "com.x.FooTest.[engine:junit-jupiter]/[class:com.x.FooTest]"
                  + "/[test-factory:cases()]/[dynamic-test:#12345678901]",
              "FooTest.cases",
              List.of()),
          argumentSet(
              "Jupiter method of a class template",
              "com.x.FooTest.[engine:junit-jupiter]/[class-template:com.x.FooTest]"
                  + "/[class-template-invocation:#2]/[method:bar()]",
              "FooTest.bar",
              List.of(2)),
          argumentSet(
              "Jupiter test template of a class template",
              "com.x.FooTest.[engine:junit-jupiter]/[class-template:com.x.FooTest]"
                  + "/[class-template-invocation:#2]/[test-template:bar(int)]"
                  + "/[test-template-invocation:#3]",
              "FooTest.bar",
              List.of(2, 3)),
          argumentSet(
              "Jupiter method of a nested class template",
              "com.x.Outer.[engine:junit-jupiter]/[class:com.x.Outer]"
                  + "/[nested-class-template:Inner]/[class-template-invocation:#1]/[method:bar()]",
              "Outer$Inner.bar",
              List.of(1)),
          argumentSet(
              "Jupiter method of a nested class template inherited from another class",
              "com.x.Outer.[engine:junit-jupiter]/[class:com.x.Outer]"
                  + "/[fq-nested-class-template:com.x.Base$Inner]/[class-template-invocation:#1]"
                  + "/[method:bar()]",
              "Base$Inner.bar",
              List.of(1)),
          argumentSet(
              "Jupiter method of a nested class inherited from another class, in a class template",
              "com.x.Sub.[engine:junit-jupiter]/[class-template:com.x.Sub]"
                  + "/[class-template-invocation:#2]/[fq-nested-class:com.x.Base$Inner]/[method:m()]",
              "Base$Inner.m",
              List.of(2)),
          argumentSet(
              "Jupiter method of a nested class template inherited from another class, in a class"
                  + " template",
              "com.x.Sub.[engine:junit-jupiter]/[class-template:com.x.Sub]"
                  + "/[class-template-invocation:#2]/[fq-nested-class-template:com.x.Base$Inner]"
                  + "/[class-template-invocation:#1]/[method:m()]",
              "Base$Inner.m",
              List.of(2, 1)),
          argumentSet(
              "Spock feature",
              "com.x.FooSpec.[engine:spock]/[spec:com.x.FooSpec]/[feature:$spock_feature_0_1]",
              "FooSpec.$spock_feature_0_1",
              List.of()),
          argumentSet(
              "Spock iteration of a data-driven feature",
              "com.x.FooSpec.[engine:spock]/[spec:com.x.FooSpec]/[feature:$spock_feature_0_1]"
                  + "/[iteration:2]",
              "FooSpec.$spock_feature_0_1",
              List.of(2)),
          argumentSet(
              "Kotest test whose name is a number",
              "com.x.HttpSpec.[engine:kotest]/[spec:com.x.HttpSpec]/[test:404]",
              "HttpSpec.404",
              List.of()),
          argumentSet(
              "Kotest test named by a number inside a named test",
              "com.x.HttpSpec.[engine:kotest]/[spec:com.x.HttpSpec]/[test:status]/[test:5]",
              "HttpSpec.status",
              List.of(5)),
          argumentSet(
              "Kotest test named by a number with a leading zero inside a named test",
              "com.x.HttpSpec.[engine:kotest]/[spec:com.x.HttpSpec]/[test:status]/[test:007]",
              "HttpSpec.007",
              List.of()),
          argumentSet(
              "Kotest sibling of the test named 007",
              "com.x.HttpSpec.[engine:kotest]/[spec:com.x.HttpSpec]/[test:status]/[test:008]",
              "HttpSpec.008",
              List.of()),
          argumentSet(
              "Kotest test nested in a named test",
              "com.x.HttpSpec.[engine:kotest]/[spec:com.x.HttpSpec]/[test:a]/[test:works]",
              "HttpSpec.works",
              List.of()),
          argumentSet(
              "Kotest test named # and a number",
              "com.x.HttpSpec.[engine:kotest]/[spec:com.x.HttpSpec]/[test:#1]",
              "HttpSpec",
              List.of(1)),
          argumentSet(
              "Kotest test named # and a number with a leading zero, inside a named test",
              "com.x.HttpSpec.[engine:kotest]/[spec:com.x.HttpSpec]/[test:status]/[test:#007]",
              "HttpSpec.status",
              List.of()),
          argumentSet(
              "Kotest test named by a ten-digit number inside a named test",
              "com.x.HttpSpec.[engine:kotest]/[spec:com.x.HttpSpec]/[test:status]"
                  + "/[test:1234567890]",
              "HttpSpec.1234567890",
              List.of()),
          argumentSet(
              "Spock first iteration of a data-driven feature",
              "com.x.FooSpec.[engine:spock]/[spec:com.x.FooSpec]/[feature:$spock_feature_0_1]"
                  + "/[iteration:0]",
              "FooSpec.$spock_feature_0_1",
              List.of(0)),
          argumentSet(
              "Jupiter method whose name holds a percent sign that starts no escape",
              "com.x.FooTest.[engine:junit-jupiter]/[class:com.x.FooTest]/[method:bar%zz()]",
              "FooTest.bar%zz",
              List.of()),
          argumentSet(
              "jqwik property",
              "com.x.FooTest.[engine:jqwik]/[class:com.x.FooTest]/[property:prop()]",
              "FooTest.prop",
              List.of()),
          argumentSet(
              "Vintage method",
              "com.x.FooTest.[engine:junit-vintage]/[runner:com.x.FooTest]"
                  + "/[test:bar(com.x.FooTest)]",
              "FooTest.bar",
              List.of()),
          argumentSet(
              "Vintage method of a class in a suite",
              "com.x.AllTests.[engine:junit-vintage]/[runner:com.x.AllTests]"
                  + "/[runner:com.x.FooTest]/[test:bar(com.x.FooTest)]",
              "FooTest.bar",
              List.of()),
          argumentSet(
              "Vintage parameterized method",
              "com.x.FooTest.[engine:junit-vintage]/[runner:com.x.FooTest]"
                  + "/[test:%5B0%5D]/[test:bar%5B0%5D(com.x.FooTest)]",
              "FooTest.bar",
              List.of(0)),
          argumentSet(
              "Vintage parameterized method with a named invocation",
              "com.x.FooTest.[engine:junit-vintage]/[runner:com.x.FooTest]"
                  + "/[test:%5Bfirst%5D]/[test:bar%5Bfirst%5D(com.x.FooTest)]",
              "FooTest.bar[first]",
              List.of()),
          argumentSet(
              "Vintage parameterized method with a slash and a percent sign in its invocation",
              "com.x.FooTest.[engine:junit-vintage]/[runner:com.x.FooTest]"
                  + "/[test:%5Ba%2Fb%25%5D]/[test:bar%5Ba%2Fb%25%5D(com.x.FooTest)]",
              "FooTest.bar[a/b%]",
              List.of()),
          argumentSet(
              "Vintage parameterized method whose invocation name holds parentheses",
              "com.x.FibTest.[engine:junit-vintage]/[runner:com.x.FibTest]"
                  + "/[test:%5B0%3A fib%281%29%5D]/[test:test%5B0%3A fib%281%29%5D(com.x.FibTest)]",
              "FibTest.test[0: fib(1)]",
              List.of()),
          argumentSet(
              "an engine with no class segment",
              "com.x.Suite.[engine:other]/[container:com.x.example]/[case:first]",
              "com.x.Suite.[engine:other]/[container:com.x.example]/[case:first]",
              List.of()));
    }

    @ParameterizedTest
    @MethodSource("platformIds")
    void aJUnitPlatformIdIsNamedByItsClassesAndMethodAndListsItsInvocation(
        String id, String name, List<Integer> invocation) {
      PitestSurvivors.TestName actual = PitestSurvivors.shortTestName(id);
      assertAll(
          () -> assertEquals(name, actual.name(), "name"),
          () -> assertEquals(invocation, actual.invocation(), "invocation"));
    }
  }
}
