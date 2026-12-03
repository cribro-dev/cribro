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
package io.github.cribrodev.maven;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Measures changed lines in Maven builds and skips diff reports for builds without a Git work tree.
 *
 * <p>The fixtures start Maven with each supported way of loading Cribro. Maven resolves Cribro from
 * the repository the build publishes to, and everything else from Maven Central.
 */
class MavenIntegrationTest {

  private static final String VERSION = System.getProperty("cribro.it.version");

  /** A stable Kotlin release whose Maven plugin runs on the JDKs CI runs the tests on. */
  private static final String KOTLIN_VERSION = "2.4.21";

  private static final String JACOCO =
      String.join(
          "\n",
          "<plugin><groupId>org.jacoco</groupId><artifactId>jacoco-maven-plugin</artifactId>",
          "  <version>0.8.12</version>",
          "  <executions><execution><goals><goal>prepare-agent</goal></goals></execution></executions>",
          "</plugin>");

  @TempDir Path directory;

  /** A module whose tests cover one branch of the changed method and leave a method unexecuted. */
  private static final String CHANGED_CLASS =
      String.join(
          "\n",
          "package org.apache.commons.lang3;",
          "",
          "public class ArrayUtils {",
          "  public static int abs(int x) {",
          "    if (x < 0) {",
          "      return -x;",
          "    }",
          "    return x;",
          "  }",
          "",
          "  public static int next(int x) {",
          "    return x + 1;",
          "  }",
          "}",
          "");

  private static final String TEST_CLASS =
      String.join(
          "\n",
          "package org.apache.commons.lang3;",
          "",
          "import static org.junit.jupiter.api.Assertions.assertTrue;",
          "",
          "import org.junit.jupiter.api.Test;",
          "",
          "class ArrayUtilsTest {",
          "  @Test",
          "  void absIsNotNegative() {",
          "    assertTrue(ArrayUtils.abs(-3) >= 0);",
          "  }",
          "}",
          "");

  @Test
  void aBuildThatLoadsCribroAsAnExtensionReportsCoverageBeforeItsSummary() throws Exception {
    Path project = singleModule();

    String test = maven(project, 0, "test");

    assertBefore(
        test,
        String.join(
            "\n",
            "  src/main/java/org/apache/commons/lang3/ArrayUtils.java",
            "    2/3 changed lines executed, 1/2 branches covered",
            "    uncovered changed code:",
            "      5: 1 of 2 branches covered: if (x < 0) {",
            "      12: not executed: return x + 1;"),
        "BUILD SUCCESS");
  }

  @Test
  void aBuildOutsideAWorkTreeRunsItsTestsWithoutTheAgent() throws Exception {
    Path project = directory.resolve("export");
    write(project.resolve(".mvn/extensions.xml"), extensionsXml());
    write(project.resolve("pom.xml"), pom("export", "", "<argLine>-Xmx256m</argLine>"));
    write(project.resolve("src/main/java/org/apache/commons/lang3/ArrayUtils.java"), CHANGED_CLASS);
    write(project.resolve("src/test/java/org/apache/commons/lang3/ArrayUtilsTest.java"), TEST_CLASS);

    String test = maven(project, 0, "test");
    assertArchiveCoverageSkipped(project, test, 1);
  }

  @Test
  void anArchiveReactorKeepsItsOwnAgentAndReportsOneSkipAfterAllTests() throws Exception {
    Path project = directory.resolve("reactor");
    write(project.resolve(".mvn/extensions.xml"), extensionsXml());
    write(
        project.resolve("pom.xml"),
        String.join(
            "\n",
            "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">",
            "  <modelVersion>4.0.0</modelVersion>",
            "  <groupId>demo</groupId><artifactId>parent</artifactId><version>1.0</version>",
            "  <packaging>pom</packaging>",
            "  <modules><module>own-agent</module><module>without-agent</module></modules>",
            "</project>",
            ""));
    for (String module : List.of("own-agent", "without-agent")) {
      Path moduleDirectory = project.resolve(module);
      String pom =
          module.equals("own-agent")
              ? pom(module, "", "<argLine>@{argLine} -Xmx256m</argLine>", JACOCO)
              : pom(module, "", "");
      write(moduleDirectory.resolve("pom.xml"), pom);
      write(
          moduleDirectory.resolve("src/main/java/org/apache/commons/lang3/ArrayUtils.java"),
          CHANGED_CLASS);
      write(
          moduleDirectory.resolve("src/test/java/org/apache/commons/lang3/ArrayUtilsTest.java"),
          TEST_CLASS);
    }

    String output = maven(project, 0, "test");

    assertAll(
        () -> assertArchiveCoverageSkipped(project, output, 2),
        () ->
            assertTrue(
                Files.size(project.resolve("own-agent/target/jacoco.exec")) > 0,
                () -> "project-owned JaCoCo execution data\n" + output),
        () -> assertFalse(Files.exists(project.resolve("own-agent/target/cribro/jacoco.exec")), output),
        () -> assertFalse(Files.exists(project.resolve("without-agent/target/cribro/jacoco.exec")), output));
  }

  @Test
  void anInvalidExplicitMavenDiffBaseReportsAnError() throws Exception {
    Path project = singleModule();
    String invalidBase = "-Dcribro.diffBase=absent";
    String diagnostic = "cribro.diffBase absent does not resolve to a commit";

    String coverage = maven(project, 0, invalidBase, "test");
    String pitest = maven(project, 1, invalidBase, "test-compile", "cribro:pitest-diff");

    assertAll(
        () -> assertBefore(coverage, "Diff coverage: " + diagnostic, "BUILD SUCCESS"),
        () -> assertContains(pitest, diagnostic));
  }

  @Test
  void aBuildWithBareMetadataSkipsDiffCoverageAndMutationTesting() throws Exception {
    Path project = singleModule();
    run(project, 0, "git", "config", "core.bare", "true");
    Path savedReport = project.resolve("target/cribro/pitest-diff/survivors.txt");
    write(savedReport, "previous mutants\n");

    String output = maven(project, 0, "-Dcribro.diffBase=HEAD", "test", "cribro:pitest-diff");

    assertAll(
        () -> assertArchiveCoverageSkipped(project, output, 1),
        () -> assertWorkTreeSkipNotice(project, output, "[INFO] Skipped: "),
        () -> assertTrue(Files.notExists(savedReport), savedReport::toString));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aNestedBuildMatchesTheCheckoutRelativeSource(boolean linked) throws Exception {
    Path checkout = directory.resolve("checkout");
    Path project = checkout.resolve("parent/nested");
    String sourcePath = "src/main/java/org/apache/commons/lang3/ArrayUtils.java";
    write(project.resolve(".mvn/extensions.xml"), extensionsXml());
    write(project.resolve("pom.xml"), pom("nested", "", ""));
    write(project.resolve(sourcePath), CHANGED_CLASS);
    write(project.resolve("src/test/java/org/apache/commons/lang3/ArrayUtilsTest.java"), TEST_CLASS);
    commitAsBase(checkout);
    if (linked) {
      Path worktree = directory.resolve("linked");
      run(checkout, 0, "git", "worktree", "add", "-b", "linked", worktree.toString());
      project = worktree.resolve("parent/nested");
    }
    write(project.resolve(sourcePath), CHANGED_CLASS.replace("return x + 1;", "return x + 2;"));

    String output = maven(project, 0, "-Dcribro.diffBase=HEAD", "test");

    assertBefore(
        output,
        String.join(
            "\n",
            "  parent/nested/" + sourcePath,
            "    0/1 changed lines executed",
            "    uncovered changed code:",
            "      12: not executed: return x + 2;"),
        "BUILD SUCCESS");
  }

  @Test
  void onlyARecordedSurefireExecutionProducesTheArchiveNotice() throws Exception {
    Path project = directory.resolve("export");
    write(project.resolve(".mvn/extensions.xml"), extensionsXml());
    write(project.resolve("pom.xml"), pom("export", "", ""));
    write(project.resolve("src/test/java/org/apache/commons/lang3/ArrayUtilsTest.java"), TEST_CLASS);
    write(project.resolve("src/main/java/org/apache/commons/lang3/ArrayUtils.java"), CHANGED_CLASS);

    String skipped = maven(project, 0, "-DskipTests", "test");
    String optedOut = maven(project, 0, "-DskipTests", "-Dcribro.diffCoverageEnabled=false", "test");
    String validate = maven(project, 0, "validate");

    assertAll(
        () -> assertBefore(skipped, "Tests are skipped.",
            assertWorkTreeSkipNotice(project, skipped, "Diff coverage: skipped, since ")),
        () -> assertFalse(optedOut.contains("Diff coverage: skipped"), optedOut),
        () -> assertFalse(validate.contains("Diff coverage: skipped"), validate));
  }

  @ParameterizedTest
  @ValueSource(strings = {"archive", "skipped tests", "0", "00", "0C"})
  @DisabledOnOs(OS.WINDOWS)
  void aBuildThatNeedsNoDiffDoesNotStartGit(String buildMode) throws Exception {
    Path project = singleModule();
    if (buildMode.equals("archive")) {
      Files.move(project.resolve(".git"), directory.resolve("removed.git"));
    }
    Path trace = directory.resolve("git-trace");
    Map<String, String> environment = blockedGitWithLaunchTrace(project, trace);

    String output;
    if (buildMode.equals("skipped tests")) {
      output = maven(project, 0, environment, "-DskipTests", "test");
      assertBefore(output, "Tests are skipped.", "BUILD SUCCESS");
    } else if (buildMode.equals("archive")) {
      output = maven(project, 0, environment, "test");
      assertArchiveCoverageSkipped(project, output, 1);
    } else {
      output = maven(project, 0, environment, "-DforkCount=" + buildMode, "test");
      assertBefore(output, "Tests run: 1", "BUILD SUCCESS");
      assertTrue(Files.notExists(project.resolve("target/cribro/jacoco.exec")), output);
    }
    assertTrue(Files.notExists(trace), () -> "Git invocation trace " + trace);
  }

  @ParameterizedTest
  @CsvSource({"never,1", "always,0", "always,00"})
  @DisabledOnOs(OS.WINDOWS)
  void aLegacySurefireForkModeControlsWhetherTestsProduceCoverage(String forkMode, String forkCount)
      throws Exception {
    Path project = singleModule();
    boolean forked = forkMode.equals("always");
    String legacyPom =
        pom("legacy", "", "<forkMode>" + forkMode + "</forkMode><forkCount>" + forkCount + "</forkCount>")
            .replace("<version>3.5.2</version>", "<version>2.22.2</version>");
    write(project.resolve("pom.xml"), legacyPom);
    Path trace = directory.resolve("git-trace");
    Map<String, String> environment = forked
        ? Map.of("GIT_TRACE", trace.toString())
        : blockedGitWithLaunchTrace(project, trace);

    String output = maven(project, 0, environment, "-Dcribro.diffBase=HEAD", "test");

    assertAll(
        () -> assertBefore(output, "Tests run: 1", "BUILD SUCCESS"),
        () -> assertEquals(forked, Files.exists(project.resolve("target/cribro/jacoco.exec")), output),
        () -> assertEquals(forked, Files.exists(trace), trace::toString));
  }

  private Map<String, String> blockedGitWithLaunchTrace(Path project, Path trace)
      throws IOException, InterruptedException {
    Path fifo = directory.resolve("git-config-fifo");
    run(project, 0, "mkfifo", fifo.toString());
    Path git = Files.createDirectory(directory.resolve("bin")).resolve("git");
    write(git, """
        #!/bin/sh
        printf 'git started\\n' >> "$CRIBRO_GIT_TRACE"
        PATH="$CRIBRO_ORIGINAL_PATH" exec git "$@"
        """);
    Files.setPosixFilePermissions(git, PosixFilePermissions.fromString("rwx------"));
    String originalPath = System.getenv("PATH");
    return Map.of(
        "GIT_CONFIG_GLOBAL", fifo.toString(),
        "CRIBRO_GIT_TRACE", trace.toString(),
        "CRIBRO_ORIGINAL_PATH", originalPath,
        "PATH", git.getParent() + File.pathSeparator + originalPath);

  }

  private static void assertArchiveCoverageSkipped(Path project, String output, int testRuns)
      throws IOException {
    String notice = assertWorkTreeSkipNotice(project, output, "Diff coverage: skipped, since ");
    String summary = "[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0";
    List<String> lines = output.lines().collect(Collectors.toList());
    assertAll(
        () -> assertEquals(testRuns, lines.stream().filter(summary::equals).count(), () -> output),
        () -> assertTrue(lines.lastIndexOf(summary) < lines.indexOf(notice), () -> output),
        () ->
            assertFalse(
                Files.exists(project.resolve("target/cribro/jacoco.exec")),
                "target/cribro/jacoco.exec exists"));
  }

  private static String assertWorkTreeSkipNotice(Path project, String output, String prefix)
      throws IOException {
    String suffix = " is not in a git work tree.";
    List<String> notices =
        output.lines().filter(line -> line.startsWith(prefix)).collect(Collectors.toList());
    assertEquals(1, notices.size(), () -> "expected one " + prefix + " notice in:\n" + output);
    String notice = notices.get(0);
    assertTrue(notice.endsWith(suffix), () -> notice);
    Path reported = Path.of(notice.substring(prefix.length(), notice.length() - suffix.length()));
    assertTrue(Files.isSameFile(project, reported), () -> reported + " should identify " + project);
    assertBefore(output, notice, "BUILD SUCCESS");
    return notice;
  }

  /**
   * The changed class shares its name with a class of commons-lang3, which PIT runs on, so the
   * mutation report only names its lines where PIT keeps its own classpath away from the tests.
   */
  @Test
  void pitReportsTheMutantsOnTheChangedLinesThatNoTestReaches() throws Exception {
    Path project = singleModule();

    String pit = maven(project, 0, "test-compile", "cribro:pitest-diff");

    // The tests surefire's default includes select, which are the ones PIT ran.
    assertContains(pit, ", tests matching ~(.*\\.)?Test[^.]*,**.*Test,**.*Tests,**.*TestCase");
    assertContains(
        pit,
        String.join(
            "\n",
            "    12: return x + 1;",
            "        no test reaches it: Replaced integer addition with subtraction, in next"));
  }

  @Test
  void theGuideListsTheModulesWithTests() throws Exception {
    Path project = singleModule();

    String guide = maven(project, 0, "-q", "cribro:guide");

    assertTrue(
        guide.startsWith("cribro " + VERSION + "\n\nModules with tests: :single\n"),
        () -> "the head of the guide:\n" + guide);
  }

  /** The build's copy reports; the one -Dmaven.ext.class.path loads stands down. */
  @Test
  void aBuildThatLoadsCribroTwiceReportsOnce() throws Exception {
    Path project = singleModule();

    String both = maven(project, 0, extension(), "test");

    assertEquals(
        1,
        both.split("Diff coverage against", -1).length - 1,
        () -> "reports in a build that loads cribro twice:\n" + both);
  }

  /** Writes a module that loads cribro from .mvn/extensions.xml, with a change to its tested class. */
  private Path singleModule() throws IOException, InterruptedException {
    Path project = directory.resolve("single");
    write(project.resolve(".mvn/extensions.xml"), extensionsXml());
    write(project.resolve("pom.xml"), pom("single", "", "<argLine>-Xmx256m</argLine>"));
    write(project.resolve("src/main/java/org/apache/commons/lang3/ArrayUtils.java"), "package org.apache.commons.lang3;\n\npublic class ArrayUtils {\n  public static int abs(int x) {\n    return x;\n  }\n}\n");
    write(project.resolve("src/test/java/org/apache/commons/lang3/ArrayUtilsTest.java"), TEST_CLASS.replace("abs(-3) >= 0", "abs(3) >= 0"));
    commitAsBase(project);
    write(project.resolve("src/main/java/org/apache/commons/lang3/ArrayUtils.java"), CHANGED_CLASS);
    write(project.resolve("src/test/java/org/apache/commons/lang3/ArrayUtilsTest.java"), TEST_CLASS);
    return project;
  }

  /**
   * The changed file lies at the root of {@code src/main/kotlin} and declares {@code demo.math}.
   * Its one test covers one branch of {@code max} and never calls {@code next}.
   */
  @Test
  void aKotlinFileIsMeasuredByThePackageItDeclares() throws Exception {
    Path project = kotlinModule("");

    String test = maven(project, 0, "test");

    assertBefore(
        test,
        String.join(
            "\n",
            "  src/main/kotlin/Calc.kt",
            "    2/4 changed lines executed, 1/2 branches covered",
            "    uncovered changed code:",
            "      4: 1 of 2 branches covered: if (a > b) {",
            "      7: not executed: return b",
            "      11: not executed: return a + 1"),
        "BUILD SUCCESS");
  }

  @Test
  void pitReportsTheMutantsOfAKotlinFileByThePackageItDeclares() throws Exception {
    Path project = kotlinModule("");

    String pit = maven(project, 0, "test-compile", "cribro:pitest-diff");

    assertAll(
        () -> assertContains(pit, "  src/main/kotlin/Calc.kt\n"),
        () -> assertContains(pit, "survived: changed conditional boundary, in max"),
        () ->
            assertContains(
                pit, "no test reaches it: Replaced integer addition with subtraction, in next"));
  }

  /** The execution never runs; Maven leaves the undefined property in its value as written. */
  @Test
  void aKotlinSourceDirMavenDidNotResolveIsNamedByTheCoverageReportAndByPit() throws Exception {
    Path project =
        kotlinModule(
            String.join(
                "\n",
                "        <execution><id>generated</id><phase>none</phase><goals><goal>compile</goal></goals>",
                "          <configuration><sourceDirs><sourceDir>${generated.kotlin}</sourceDir>",
                "          </sourceDirs></configuration></execution>"));

    String output = maven(project, 0, "test", "cribro:pitest-diff");

    assertAll(
        () ->
            assertContains(
                output, "Diff coverage: kotlin-maven-plugin sourceDir ${generated.kotlin} of kotlin"),
        () ->
            assertContains(
                output, "[WARNING] kotlin-maven-plugin sourceDir ${generated.kotlin} of kotlin"));
  }

  /**
   * The plugin does not exist, so the goal fails where it resolves PIT's classpath, naming the
   * plugin; without the property the same goal succeeds on this module.
   */
  @Test
  void pitResolvesThePluginsCribroPitestPluginsNames() throws Exception {
    Path project = singleModule();

    String pit =
        maven(
            project,
            1,
            "test-compile",
            "cribro:pitest-diff",
            "-Dcribro.pitestPlugins=demo:absent-pit-plugin:1.0");

    assertContains(pit, "demo:absent-pit-plugin:jar:1.0");
  }

  /**
   * Writes a Kotlin module that loads cribro from .mvn/extensions.xml, with a change to Calc.kt.
   *
   * @param executions further executions of kotlin-maven-plugin, written into its POM whole
   */
  private Path kotlinModule(String executions) throws IOException, InterruptedException {
    Path project = directory.resolve("kotlin");
    write(project.resolve(".mvn/extensions.xml"), extensionsXml());
    write(project.resolve("pom.xml"), kotlinPom(executions));
    write(project.resolve("src/main/kotlin/Calc.kt"), "package demo.math\n\nfun max(a: Int, b: Int): Int {\n    return a\n}\n");
    write(
        project.resolve("src/test/kotlin/demo/math/CalcTest.kt"),
        String.join(
            "\n",
            "package demo.math",
            "",
            "import org.junit.jupiter.api.Assertions.assertEquals",
            "import org.junit.jupiter.api.Test",
            "",
            "class CalcTest {",
            "    @Test",
            "    fun maxOfTwoAndOneIsTwo() {",
            "        assertEquals(2, max(2, 1))",
            "    }",
            "}",
            ""));
    commitAsBase(project);
    write(
        project.resolve("src/main/kotlin/Calc.kt"),
        String.join(
            "\n",
            "package demo.math",
            "",
            "fun max(a: Int, b: Int): Int {",
            "    if (a > b) {",
            "        return a",
            "    }",
            "    return b",
            "}",
            "",
            "fun next(a: Int): Int {",
            "    return a + 1",
            "}",
            ""));
    return project;
  }

  private static String kotlinPom(String executions) {
    return String.join(
        "\n",
        "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">",
        "  <modelVersion>4.0.0</modelVersion>",
        "  <groupId>demo</groupId><artifactId>kotlin</artifactId><version>1.0</version>",
        "  <properties>",
        "    <kotlin.version>" + KOTLIN_VERSION + "</kotlin.version>",
        "    <kotlin.compiler.jvmTarget>11</kotlin.compiler.jvmTarget>",
        "    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>",
        "  </properties>",
        "  <dependencies>",
        "    <dependency><groupId>org.jetbrains.kotlin</groupId><artifactId>kotlin-stdlib</artifactId>",
        "      <version>${kotlin.version}</version></dependency>",
        "    <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId>",
        "      <version>5.11.4</version><scope>test</scope></dependency>",
        "  </dependencies>",
        "  <build><plugins>",
        "    <plugin><groupId>org.jetbrains.kotlin</groupId><artifactId>kotlin-maven-plugin</artifactId>",
        "      <version>${kotlin.version}</version>",
        "      <executions>",
        "        <execution><id>compile</id><phase>compile</phase><goals><goal>compile</goal></goals>",
        "          <configuration><sourceDirs><sourceDir>${project.basedir}/src/main/kotlin</sourceDir>",
        "          </sourceDirs></configuration></execution>",
        "        <execution><id>test-compile</id><phase>test-compile</phase>",
        "          <goals><goal>test-compile</goal></goals>",
        "          <configuration><sourceDirs><sourceDir>${project.basedir}/src/test/kotlin</sourceDir>",
        "          </sourceDirs></configuration></execution>",
        executions,
        "      </executions></plugin>",
        "    <plugin><artifactId>maven-surefire-plugin</artifactId><version>3.5.2</version></plugin>",
        "  </plugins></build>",
        "</project>",
        "");
  }

  /**
   * The tests live in a module of their own and attach JaCoCo through jacoco-maven-plugin, as
   * Guava's and many other builds do, and the build is not changed to load cribro.
   *
   * <p>The base comes from the parent POM; lib-tests sets one that does not resolve, which the
   * build reports as an error wherever a module's POM is read for it.
   */
  @Test
  void anUnchangedBuildReportsCodeThatAnotherModuleTests() throws Exception {
    Path root = multiModule();

    String test = maven(root, 0, extension(), "test");

    assertBefore(test, "Diff coverage against base (", "BUILD SUCCESS");
    assertBefore(
        test,
        String.join(
            "\n",
            "  lib/src/main/java/org/apache/commons/lang3/ArrayUtils.java",
            "    0/1 changed lines executed",
            "    uncovered changed code:",
            "      12: not executed: return x + 2;"),
        "BUILD SUCCESS");
    assertAll(
        reportExists(root.resolve("lib/target/cribro/diff-coverage.txt")),
        reportExists(root.resolve("lib/target/cribro/jacoco.xml")));
  }

  @Test
  void aBaseOnTheCommandLineWinsOverThePom() throws Exception {
    Path root = multiModule();

    String test = maven(root, 0, extension(), "test", "-Dcribro.diffBase=origin/main");

    assertBefore(test, "Diff coverage against origin/main (", "BUILD SUCCESS");
  }

  /** A report left from an earlier run would describe tests this run did not run. */
  @Test
  void aRunThatSkipsTheTestsRemovesTheReports() throws Exception {
    Path root = multiModule();
    Path report = root.resolve("lib/target/cribro/diff-coverage.txt");
    Path xml = root.resolve("lib/target/cribro/jacoco.xml");
    maven(root, 0, extension(), "test");
    assertAll(reportExists(report), reportExists(xml));

    String skipped = maven(root, 0, extension(), "test", "-DskipTests");

    assertFalse(skipped.contains("Diff coverage"), skipped);
    assertAll(
        () -> assertFalse(Files.exists(report), () -> report + " after a run that skipped the tests"),
        () -> assertFalse(Files.exists(xml), () -> xml + " after a run that skipped the tests"));
  }

  /**
   * lib has no tests, so lib-tests mutates its changed line, and kills both mutants only with lib's
   * classes and the system property surefire sets.
   */
  @Test
  void pitRunsTheTestsOfAnotherModuleWithSurefiresSystemProperties() throws Exception {
    Path root = multiModule();
    write(
        root.resolve("lib-tests/src/test/java/org/apache/commons/lang3/NextTest.java"),
        String.join(
            "\n",
            "package org.apache.commons.lang3;",
            "",
            "import static org.junit.jupiter.api.Assertions.assertEquals;",
            "",
            "import org.junit.jupiter.api.Test;",
            "",
            "class NextTest {",
            "  @Test",
            "  void nextOfOneIsTheConfiguredValue() {",
            "    assertEquals(Integer.getInteger(\"next.of.one\"), ArrayUtils.next(1));",
            "  }",
            "}",
            ""));

    String pit =
        maven(
            root,
            0,
            extension(),
            // Not the path lib-tests: on Windows, Maven 3.9 matches a path against the canonical
            // module directory, and the temporary directory may have an 8.3 short name.
            "-pl",
            ":lib-tests",
            "-am",
            "test-compile",
            "cribro:pitest-diff",
            "-Dcribro.pitestTargetTests=**.NextTest");

    assertContains(
        pit,
        "Skipped: -am builds lib only for the modules -pl names; add it to -pl to run PIT on its"
            + " tests.");
    assertContains(pit, "2 mutants on 1 of 1 changed line: 2 killed");
    Path survivors = root.resolve("lib-tests/target/cribro/pitest-diff/survivors.txt");
    assertTrue(Files.isRegularFile(survivors), () -> survivors + " after the run");
  }

  /** app comes after lib-tests in the reactor, so a failure in lib-tests stops the build before it. */
  @Test
  void aFailedTestNamesItsModuleAndTheModulesTheBuildStoppedBefore() throws Exception {
    Path root = multiModule("app");
    write(
        root.resolve("lib-tests/src/test/java/org/apache/commons/lang3/ArrayUtilsTest.java"),
        TEST_CLASS.replace("ArrayUtils.abs(-3) >= 0", "ArrayUtils.next(1) == 4"));

    String failed = maven(root, 1, extension(), "test");

    assertBefore(
        failed,
        "Diff coverage: tests failed in lib-tests, so the counts include only the tests that ran"
            + " before the failure.",
        "BUILD FAILURE");
    assertBefore(failed, "Total: 1/1 changed lines executed.", "BUILD FAILURE");
    // The parent has no tests, so it is not among the modules the build stopped before.
    assertBefore(
        failed, "Diff coverage: the build stopped before the tests of app ran.", "BUILD FAILURE");
  }

  /**
   * Writes a parent of lib, which holds the changed class, and lib-tests, which tests it, followed by
   * the {@code extra} modules, each with a passing test of its own.
   */
  private Path multiModule(String... extra) throws IOException, InterruptedException {
    Path root = directory.resolve("multi");
    List<String> modules = new ArrayList<>(List.of("lib", "lib-tests"));
    modules.addAll(List.of(extra));
    write(
        root.resolve("pom.xml"),
        String.join(
            "\n",
            "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">",
            "  <modelVersion>4.0.0</modelVersion>",
            "  <groupId>demo</groupId><artifactId>parent</artifactId><version>1.0</version>",
            "  <packaging>pom</packaging>",
            "  <properties><cribro.diffBase>base</cribro.diffBase></properties>",
            "  <modules><module>" + String.join("</module><module>", modules) + "</module></modules>",
            "</project>",
            ""));
    write(root.resolve("lib/pom.xml"), pom("lib", "", ""));
    write(
        root.resolve("lib-tests/pom.xml"),
        pom(
                "lib-tests",
                "<dependency><groupId>demo</groupId><artifactId>lib</artifactId><version>1.0</version></dependency>",
                "<argLine>@{argLine} -Xmx256m</argLine>"
                    + "<systemPropertyVariables><next.of.one>3</next.of.one></systemPropertyVariables>",
                JACOCO)
            .replace("<properties>", "<properties><cribro.diffBase>absent</cribro.diffBase>"));
    for (String module : extra) {
      write(root.resolve(module + "/pom.xml"), pom(module, "", ""));
      write(
          root.resolve(module + "/src/test/java/demo/PassingTest.java"),
          "package demo;\n\nclass PassingTest {\n  @org.junit.jupiter.api.Test\n  void passes() {}\n}\n");
    }
    Path source = root.resolve("lib/src/main/java/org/apache/commons/lang3/ArrayUtils.java");
    write(source, CHANGED_CLASS);
    write(root.resolve("lib-tests/src/test/java/org/apache/commons/lang3/ArrayUtilsTest.java"), TEST_CLASS);
    commitAsBase(root);
    run(root, 0, "git", "tag", "base");
    write(source, CHANGED_CLASS.replace("return x + 1;", "return x + 2;"));
    return root;
  }

  private static String extension() {
    return "-Dmaven.ext.class.path=" + System.getProperty("cribro.it.extensionJar");
  }

  private static Executable reportExists(Path report) {
    return () -> assertTrue(Files.isRegularFile(report), () -> report + " after the run");
  }

  private static String pom(String artifactId, String dependencies, String surefire, String... plugins) {
    return String.join(
        "\n",
        "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">",
        "  <modelVersion>4.0.0</modelVersion>",
        "  <groupId>demo</groupId><artifactId>" + artifactId + "</artifactId><version>1.0</version>",
        "  <properties>",
        "    <maven.compiler.release>11</maven.compiler.release>",
        "    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>",
        "  </properties>",
        "  <dependencies>",
        "    " + dependencies,
        "    <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId>",
        "      <version>5.11.4</version><scope>test</scope></dependency>",
        "  </dependencies>",
        "  <build><plugins>",
        "    <plugin><artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version></plugin>",
        "    <plugin><artifactId>maven-surefire-plugin</artifactId><version>3.5.2</version>",
        "      <configuration>" + surefire + "</configuration></plugin>",
        "    " + String.join("\n    ", plugins),
        "  </plugins></build>",
        "</project>",
        "");
  }

  private static String extensionsXml() {
    return String.join(
        "\n",
        "<extensions><extension>",
        "  <groupId>io.github.cribro-dev</groupId><artifactId>cribro-maven-plugin</artifactId>",
        "  <version>" + VERSION + "</version>",
        "</extension></extensions>",
        "");
  }

  private void commitAsBase(Path project) throws IOException, InterruptedException {
    run(project, 0, "git", "init", "-q", "-b", "main");
    run(project, 0, "git", "add", "-A");
    run(project, 0, "git", "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-qm", "base");
    run(project, 0, "git", "update-ref", "refs/remotes/origin/main", "HEAD");
  }

  /** Runs Maven in the project and returns its output, after checking its exit code. */
  private String maven(Path project, int exitCode, String... arguments)
      throws IOException, InterruptedException {
    return maven(project, exitCode, Map.of(), arguments);
  }

  private String maven(
      Path project, int exitCode, Map<String, String> gitEnvironment, String... arguments)
      throws IOException, InterruptedException {
    Path settings = directory.resolve("settings.xml");
    if (!Files.exists(settings)) {
      String url = new File(System.getProperty("cribro.it.repository")).toURI().toString();
      String repository =
          "<id>cribro</id><url>" + url + "</url><snapshots><enabled>true</enabled></snapshots>";
      write(
          settings,
          String.join(
              "\n",
              "<settings><profiles><profile><id>cribro</id>",
              "  <repositories><repository>" + repository + "</repository></repositories>",
              "  <pluginRepositories><pluginRepository>" + repository
                  + "</pluginRepository></pluginRepositories>",
              "</profile></profiles><activeProfiles><activeProfile>cribro</activeProfile>",
              "</activeProfiles></settings>",
              ""));
    }
    String home = System.getProperty("cribro.it.mavenHome");
    boolean windows = File.separatorChar == '\\';
    List<String> command = new ArrayList<>();
    command.add(new File(home, windows ? "bin/mvn.cmd" : "bin/mvn").getAbsolutePath());
    command.addAll(
        List.of(
            "-B",
            "-U",
            "-ntp",
            "-s",
            settings.toString(),
            "-Dmaven.repo.local=" + System.getProperty("cribro.it.localRepository")));
    command.addAll(Arrays.asList(arguments));
    return run(project, exitCode, gitEnvironment, command.toArray(new String[0]));
  }

  private String run(Path workingDirectory, int exitCode, String... command)
      throws IOException, InterruptedException {
    return run(workingDirectory, exitCode, Map.of(), command);
  }

  private String run(
      Path workingDirectory, int exitCode, Map<String, String> gitEnvironment, String... command)
      throws IOException, InterruptedException {
    Path log = Files.createTempFile(directory, "out", ".log");
    ProcessBuilder builder =
        new ProcessBuilder(command)
            .directory(workingDirectory.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile());
    builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
    builder.environment().remove("MAVEN_OPTS");
    builder.environment().remove("MAVEN_ARGS");
    builder.environment().keySet().removeIf(name -> name.regionMatches(true, 0, "GIT_", 0, 4));
    builder.environment().putAll(gitEnvironment);
    Process process = builder.start();
    process.getOutputStream().close();
    if (!process.waitFor(90, TimeUnit.SECONDS)) {
      process.descendants().forEach(ProcessHandle::destroyForcibly);
      process.destroyForcibly();
      throw new AssertionError("Timed out: " + String.join(" ", command) + "\n"
          + Files.readString(log, StandardCharsets.UTF_8));
    }
    int actual = process.exitValue();
    String output = Files.readString(log, StandardCharsets.UTF_8).replace("\r\n", "\n");
    assertEquals(exitCode, actual, () -> String.join(" ", command) + "\n" + output);
    return output;
  }

  private static void assertContains(String output, String expected) {
    assertTrue(output.contains(expected), () -> "expected:\n" + expected + "\nin:\n" + output);
  }

  /** Checks that the text appears, and before the first line that contains {@code later}. */
  private static void assertBefore(String output, String expected, String later) {
    assertContains(output, expected);
    assertContains(output, later);
    assertTrue(
        output.indexOf(expected) < output.indexOf(later),
        () -> expected + "\nprinted after " + later + " in:\n" + output);
  }

  private static void write(Path file, String text) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, text, StandardCharsets.UTF_8);
  }
}
