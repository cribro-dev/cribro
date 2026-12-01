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
import static org.junit.jupiter.api.Assertions.assertLinesMatch;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.pitest.classinfo.ClassName;
import org.pitest.mutationtest.commandline.OptionsParser;
import org.pitest.mutationtest.config.ReportOptions;

/** The PIT command line both plugins start PIT with. */
class PitestRunTest {

  @TempDir Path directory;

  private PitestRun pit(List<File> classPath) {
    return new PitestRun()
        .targetClasses(List.of("demo.Calc"))
        .reportDir(directory.resolve("report").toFile())
        .changedLines(directory.resolve("changed-lines.txt").toFile())
        .repository(directory.toFile())
        .sourceEncoding("UTF-8")
        .classPath(classPath);
  }

  private List<String> arguments(List<File> classPath) throws IOException {
    return pit(classPath).arguments();
  }

  /** Returns the value that follows {@code --name}, or null where the option is absent. */
  private static String option(List<String> arguments, String name) {
    int index = arguments.indexOf("--" + name);
    return index < 0 ? null : arguments.get(index + 1);
  }

  /**
   * PIT's default puts its own dependencies, such as commons-lang3, ahead of the tests' classpath,
   * so a project that has a class of the same name gets PIT's copy mutated and tested.
   */
  @Test
  void pitLeavesItsOwnLaunchClasspathOffTheTestsClasspath() throws IOException {
    assertEquals("false", option(arguments(List.of()), "includeLaunchClasspath"));
  }

  @Test
  void eachLeftOutArgumentIsNamedWithTheReasonThatLeftItOut() {
    PitestJvmArgs args =
        PitestJvmArgs.of(
            List.of("-Dq=\"x\"", "-Dt=5 m", "-Dx={a,b}", "-Do={", "-Dh=a#b", "-Dd=}"),
            Map.of("p", "a,b"),
            null);
    assertEquals(
        "PIT ran the tests without these JVM arguments of the test task, since the java launcher"
            + " splits a line of the argument file the test JVM starts with at whitespace, removes"
            + " its quotes, and ends it at a # (hcoles/pitest#1511):\n"
            + "  -Dq=\"x\"\n"
            + "  -Dt=5 m\n"
            + "  -Dh=a#b\n"
            + "PIT ran the tests without these JVM arguments of the test task, since PIT's"
            + " --jvmArgs splits at a comma outside braces and removes every brace once a comma is"
            + " inside them:\n"
            + "  -Dx={a,b}\n"
            + "PIT ran the tests without these JVM arguments of the test task, since PIT's"
            + " --jvmArgs joins an argument with a { that no } closes to the argument after it:\n"
            + "  -Do={\n"
            + "PIT ran the tests without these JVM arguments of the test task, since PIT's"
            + " --jvmArgs splits at a comma outside braces, and a comma inside braces would make it"
            + " remove the braces of -Dd=}:\n"
            + "  -Dp=a,b",
        PitestRun.leftOutMessage(args.leftOutByReason(), "the test task"));
  }

  @Test
  void aLineBreakInsideALeftOutArgumentIsPrintedAsAnEscape() {
    String reason = "the reason";
    assertEquals(
        "PIT ran the tests without these JVM arguments of the test task, since the reason:\n"
            + "  -Dp=a b\\n  -Dq=c d\\r\\n\n"
            + "  -Dw=C:\\tmp",
        PitestRun.leftOutMessage(
            Map.of(reason, List.of("-Dp=a b\n  -Dq=c d\r\n", "-Dw=C:\\tmp")), "the test task"),
        "one argument holding a line break must not read as two, and a backslash stays as it is");
  }

  @Test
  void noArgumentLeftOutNeedsNoLine() {
    assertNull(PitestRun.leftOutMessage(Map.of(), "the test task"));
  }

  @Test
  void aRunThatNamesNoMutatorsUsesTheStrongerGroup() throws IOException {
    assertEquals("STRONGER", option(arguments(List.of()), "mutators"));
  }

  @Test
  void aRunWithNoTestGlobNamesEveryTestByARegularExpression() throws IOException {
    assertEquals(
        "~.*",
        option(arguments(List.of()), "targetTests"),
        "targetTests with no glob given; the glob * is expanded into file names by the Java"
            + " launcher on Windows");
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" , "})
  void aPluginsPropertyWithNoCoordinateNamesNoPlugin(String property) {
    assertEquals(List.of(), PitestRun.plugins(property));
  }

  @Test
  void thePluginsPropertyIsSplitAtCommasTrimmedAndStrippedOfBlanks() {
    assertEquals(List.of("a:b:1", "c:d:2"), PitestRun.plugins(" a:b:1 , ,c:d:2 "));
  }

  /** The source root holds no demo/math directory, so only the changed-lines file finds Calc.kt. */
  @Test
  void theReportQuotesAMutatedFileFromThePathTheChangedLinesFileNames() throws IOException {
    File changedLines = directory.resolve("changed-lines.txt").toFile();
    ChangedLinesFile.write(
        changedLines.toPath(),
        List.of("against origin/master (abc)"),
        List.of(
            new ChangedFile(
                "src/main/kotlin/Calc.kt", "demo/math/Calc.kt", new TreeSet<>(List.of(3)))));
    Path source = directory.resolve("src/main/kotlin/Calc.kt");
    Files.createDirectories(source.getParent());
    Files.writeString(source, "package demo.math\n\nfun two() = 2\n");
    Path reportDir = directory.resolve("report");
    Files.createDirectories(reportDir);
    Files.writeString(
        reportDir.resolve("mutants.tsv"),
        "SURVIVED\tdemo.math.CalcKt\ttwo\t()I\tCalc.kt\t3\tPrimitiveReturnsMutator\t0\treplaced int return with 0"
            + " for demo/math/CalcKt::two\n");

    String report =
        PitestRun.report(
            changedLines,
            reportDir.toFile(),
            null,
            directory.toFile(),
            List.of(directory.resolve("src/main/kotlin").toFile()),
            10,
            10,
            10,
            false);

    assertLinesMatch(
        List.of(
            ">> the header >>",
            "  src/main/kotlin/Calc.kt",
            "    3: fun two() = 2",
            ">> the rest >>"),
        report.lines().toList());
  }

  /** The file keeps a long classpath off a command line that Windows limits to 32767 characters. */
  @Test
  void theTestsClasspathReachesPitThroughAFileInItsOrder() throws IOException {
    File classes = directory.resolve("classes").toFile();
    File withComma = directory.resolve("lib,1.jar").toFile();

    List<String> arguments = arguments(List.of(classes, withComma));

    assertEquals(
        List.of(classes.getAbsolutePath(), withComma.getAbsolutePath()),
        Files.readAllLines(Path.of(option(arguments, "classPathFile"))));
  }

  /**
   * The sibling's name differs from the directory's only in its punctuation, so a pattern that let a
   * wildcard stand for a punctuation character would mutate the sibling's class too. On Windows a
   * backslash in the name nests a directory, and the path still holds {@code \E}.
   */
  @ParameterizedTest
  @CsvSource(
      delimiter = '=',
      textBlock =
          """
          a,b       = a;b
          a+b       = a-b
          a{b       = a(b
          a^b       = a_b
          a|b       = a_b
          a[1]      = a_1_
          x\\Ey,z+w = x_Ey;z-w
          a\\E,b    = a_E;b
          """)
  void aMutableClassDirectoryIsMatchedByItsExactPath(String name, String sibling)
      throws IOException {
    assumeFalse(
        OS.WINDOWS.isCurrentOs() && name.contains("|"), "Windows allows no | in a file name");
    File punctuated = classDirectory(name, "Calc");
    File plain = classDirectory("plain", "Util");
    File other = classDirectory(sibling, "Other");

    List<String> arguments =
        pit(List.of(punctuated, plain, other))
            .targetClasses(List.of("demo.*"))
            .mutableCodePaths(List.of(punctuated, plain))
            .arguments();

    ReportOptions options = parsed(arguments);
    assertEquals(
        List.of("demo.Calc", "demo.Util"),
        options.getMutationClassPaths().code().stream()
            .map(ClassName::asJavaName)
            .sorted()
            .collect(Collectors.toList()),
        "classes PIT may mutate, given --mutableCodePaths " + option(arguments, "mutableCodePaths"));
  }

  /** Returns the options PIT's own command-line parser reads from {@code arguments}. */
  private static ReportOptions parsed(List<String> arguments) {
    return new OptionsParser(name -> true).parse(arguments.toArray(String[]::new)).getOptions();
  }

  /** Returns a class directory under {@code name} that holds the class {@code demo.<simpleName>}. */
  private File classDirectory(String name, String simpleName) throws IOException {
    Path classes = directory.resolve(name).resolve("classes");
    Files.createDirectories(classes.resolve("demo"));
    Files.write(classes.resolve("demo").resolve(simpleName + ".class"), new byte[0]);
    return classes.toFile();
  }

  /** A path outside ASCII has to reach PIT as written, whatever the platform's charset is. */
  @Test
  void pitStartsInTheCharsetItsClasspathFileIsWrittenIn() throws IOException {
    File jar = directory.resolve("lib-\u00fc\u4e2d.jar").toFile();
    PitestRun pit = pit(List.of(jar));

    List<String> arguments = pit.arguments();

    Charset charset = Charset.forName(pit.systemProperties().get("file.encoding"));
    assertEquals(
        List.of(jar.getAbsolutePath()),
        Files.readAllLines(Path.of(option(arguments, "classPathFile")), charset));
  }

  /** The JVM's default charset is the classpath file's, so the sources' own has to be named. */
  @Test
  void pitReadsTheSourcesInTheBuildsEncoding() throws IOException {
    List<String> arguments = pit(List.of()).sourceEncoding("ISO-8859-1").arguments();

    assertEquals("ISO-8859-1", option(arguments, "inputEncoding"));
  }

  @Test
  void aRunWithoutASourceEncodingIsRefused() {
    PitestRun pit = pit(List.of()).sourceEncoding(null);

    assertThrows(IllegalStateException.class, pit::arguments);
  }

  @Test
  void pitsFilterGetsTheChangedLinesFileAndTheRepository() {
    Map<String, String> properties = pit(List.of()).systemProperties();

    assertAll(
        () ->
            assertEquals(
                directory.resolve("changed-lines.txt").toFile().getAbsolutePath(),
                properties.get(ChangedLinesFile.PITEST_PROPERTY),
                ChangedLinesFile.PITEST_PROPERTY),
        () ->
            assertEquals(
                directory.toFile().getAbsolutePath(),
                properties.get(ChangedLinesFile.REPOSITORY_PROPERTY),
                ChangedLinesFile.REPOSITORY_PROPERTY));
  }

  @Test
  void aRunWithoutARepositoryIsRefused() {
    PitestRun pit = pit(List.of()).repository(null);

    assertThrows(IllegalStateException.class, pit::systemProperties);
  }
}
