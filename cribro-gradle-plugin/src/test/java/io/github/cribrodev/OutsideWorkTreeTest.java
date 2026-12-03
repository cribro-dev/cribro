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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.gradle.testkit.runner.TaskOutcome.SKIPPED;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Source archives run without Cribro's JaCoCo agent by default. Automatic diff coverage emits one
 * skip notice. Linked worktrees still measure changes.
 *
 * <p>The builds resolve JUnit from Maven Central, so the tests need the network, as {@link
 * KotlinBuildTest} does.
 */
class OutsideWorkTreeTest {

  private static final String SOURCE = "a/src/main/java/demo/a/Value.java";
  private static final String CHANGED_LINE = "demo/a/Value.java\t" + SOURCE + "\t4";
  private static final String JAVA_SOURCE =
      """
      package demo.a;
      public class Value {
        public static int get() {
          return %d;
        }
      }
      """;

  @TempDir Path directory;

  @Test
  void aBuildOutsideAWorkTreeRunsTestWithoutTheAgentAndSaysSoOnce() throws Exception {
    Path build = directory.resolve("export");
    writeBuild(build);

    String output = runner(build, fixtureEnvironment(System.getenv()), "test").build().getOutput();

    assertArchiveTestRun(build, output);
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void aBuildWithoutGitRunsItsTestsAndRemovesThePreviousDiffCoverageReport()
      throws Exception {
    Path build = directory.resolve("export");
    writeBuild(build);
    Path previousReport = build.resolve("a/build/reports/diff-coverage/test.txt");
    write(
        previousReport,
        """
        Diff coverage against HEAD (abcdef0), from :a:test

        All changed lines executed in 1 file.

        Total: 1/1 changed lines executed. All changed lines and branches are covered.

        Full JaCoCo report:
          a/build/reports/jacoco/test/jacocoTestReport.xml
        """);
    String output = runWithoutGit(build, 0, "test");

    assertAll(
        () -> assertArchiveTestRun(build, output),
        () -> assertFalse(Files.exists(previousReport), () -> previousReport + " after the build"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @DisabledOnOs(OS.WINDOWS)
  void aCheckoutWithoutGitReportsTheLaunchErrorWhenDiffCoverageRuns(boolean detached) throws Exception {
    Path build = directory.resolve("checkout");
    writeBuild(build);
    commitBase(build, System.getenv());
    if (detached) {
      git(build, System.getenv(), "checkout", "--detach", "HEAD");
    }

    String output = runWithoutGit(build, 1, "test");

    Path testResults = build.resolve("a/build/test-results/test/TEST-demo.a.PassingTest.xml");
    assertAll(
        () -> assertTrue(Files.isRegularFile(testResults), () -> testResults + " after the build"),
        () -> assertTrue(output.contains("Execution failed for task ':a:diffCoverage'"), output),
        () -> assertTrue(output.contains("cannot run git in "), output));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @DisabledOnOs(OS.WINDOWS)
  void anEmptyNestedGitDirectoryDoesNotMaskAnUnavailableGit(boolean linked) throws Exception {
    Map<String, String> environment = fixtureEnvironment(System.getenv());
    Path main = directory.resolve("main");
    write(main.resolve("seed.txt"), "seed\n");
    commitBase(main, environment);
    Path checkout = main;
    if (linked) {
      checkout = directory.resolve("linked");
      git(main, environment, "worktree", "add", "-b", "linked", checkout.toString());
    }
    Path build = checkout.resolve("nested");
    writeBuild(build);
    Files.createDirectory(build.resolve(".git"));
    git(checkout, environment, "add", ".");
    git(checkout, environment, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-qm", "base");
    write(build.resolve(SOURCE), JAVA_SOURCE.formatted(2));

    changedLines(build, Map.of());
    assertChangedLine(build, "demo/a/Value.java\tnested/" + SOURCE + "\t4");

    String output = runWithoutGit(build, 1, "test");
    assertTrue(output.contains("cannot run git in "), output);
  }

  @ParameterizedTest
  @ValueSource(strings = {"objects", "refs", "missing HEAD", "malformed HEAD"})
  @DisabledOnOs(OS.WINDOWS)
  void incompleteMetadataIsAnArchiveWhenGitCannotStart(String missing) throws Exception {
    Path build = directory.resolve("export");
    writeBuild(build);
    commitBase(build, System.getenv());
    Path metadata = build.resolve(".git");
    switch (missing) {
      case "missing HEAD" -> Files.delete(metadata.resolve("HEAD"));
      case "malformed HEAD" -> Files.writeString(metadata.resolve("HEAD"), "not a Git ref");
      default -> Files.move(metadata.resolve(missing), directory.resolve(missing));
    }

    String output = runWithoutGit(build, 0, "test");

    assertArchiveTestRun(build, output);
  }

  @ParameterizedTest
  @CsvSource({"false,false", "false,true", "true,false", "true,true"})
  @DisabledOnOs(OS.WINDOWS)
  void bareMetadataSkipsChangedLinesWhetherGitCanStart(boolean gitAvailable, boolean quotedBare) throws Exception {
    Path build = directory.resolve("export");
    writeBuild(build);
    git(build, System.getenv(), "init", "--bare", ".git");
    if (quotedBare) {
      Path config = build.resolve(".git/config");
      Files.writeString(config, Files.readString(config).replace("bare = true", "bare = \"true\""));
    }

    if (gitAvailable) {
      changedLines(build, Map.of());
    } else {
      runWithoutGit(build, 0, ":a:changedLines", "-Pcribro.diffBase=HEAD");
    }

    assertEquals(
        List.of("# not in a git work tree"),
        Files.readAllLines(build.resolve("a/build/diff/changed-lines.txt")),
        "changed-lines file under " + build);
  }

  private String runWithoutGit(Path build, int exitCode, String... tasks)
      throws IOException, InterruptedException {
    write(
        build.resolve("settings.gradle"),
        """
        rootProject.name = 'demo'
        include 'a', 'b'
        try {
          new ProcessBuilder('git', '--version').start().waitFor()
          throw new GradleException('Git is available in the Gradle process')
        } catch (IOException unavailable) {
          println 'Git could not start'
        }
        """);
    Path wrapper = Path.of("..", "gradle", "wrapper", "gradle-wrapper.jar").toAbsolutePath();
    Path initScript = Path.of(System.getProperty("cribro.dist"), "cribro.init.gradle");
    List<String> command = new ArrayList<>(List.of(
        Path.of(System.getProperty("java.home"), "bin", "java").toString(),
        "-classpath", wrapper.toString(), "org.gradle.wrapper.GradleWrapperMain",
        "--quiet", "--no-daemon", "--init-script", initScript.toString()));
    command.addAll(List.of(tasks));
    ProcessBuilder launcher = new ProcessBuilder(command)
        .directory(build.toFile())
        .redirectErrorStream(true);
    Map<String, String> environment = launcher.environment();
    Map<String, String> fixture = fixtureEnvironment(environment);
    environment.clear();
    environment.putAll(fixture);
    environment.put("PATH", Files.createDirectory(directory.resolve("empty-path")).toString());

    Process process = launcher.start();
    String output = new String(process.getInputStream().readAllBytes(), UTF_8);
    assertEquals(exitCode, process.waitFor(), output);
    assertTrue(output.lines().anyMatch("Git could not start"::equals), output);
    return output;
  }

  private static void assertArchiveTestRun(Path build, String output) throws IOException {
    Path testResults = build.resolve("a/build/test-results/test/TEST-demo.a.PassingTest.xml");
    String notice = "Diff coverage: skipped, since " + build.toRealPath() + " is not in a git work tree.";
    assertAll(
        () ->
            assertEquals(
                List.of(notice),
                output.lines().filter(line -> line.startsWith("Diff coverage:")).toList(),
                "diff coverage lines of a build with modules a and b; whole output:\n" + output),
        () -> assertTrue(Files.isRegularFile(testResults), () -> testResults + " after the build"),
        () -> assertFalse(Files.exists(build.resolve("a/build/jacoco/test.exec")), "a/build/jacoco/test.exec exists"),
        () -> assertFalse(Files.exists(build.resolve("b/build/jacoco/test.exec")), "b/build/jacoco/test.exec exists"));
  }

  @Test
  void aLinkedWorktreeRunsTestWithTheAgent() throws Exception {
    Map<String, String> environment = fixtureEnvironment(System.getenv());
    Path main = directory.resolve("main");
    writeBuild(main);
    commitBase(main, environment);
    Path linked = linkedWorktree(main, environment);
    write(linked.resolve(SOURCE), JAVA_SOURCE.formatted(2));

    String output =
        runner(linked, environment, "test", ":a:changedLines", "-Pcribro.diffBase=HEAD")
            .build().getOutput();

    assertAll(
        () -> assertTrue(Files.exists(linked.resolve("a/build/jacoco/test.exec")), "a/build/jacoco/test.exec exists"),
        () -> assertChangedLine(linked),
        () -> assertCoverageReportNamesTheChangedLine(linked),
        () ->
            assertFalse(
                output.contains("is not in a git work tree"),
                "output of a build in a linked worktree:\n" + output));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aNestedBuildUsesCheckoutRelativePathsAndRejectsAnInvalidBase(boolean linked) throws Exception {
    Path main = directory.resolve("main");
    Path build = main.resolve("parent/nested");
    Map<String, String> environment = fixtureEnvironment(System.getenv());
    writeBuild(build);
    commitBase(main, environment);
    if (linked) {
      build = linkedWorktree(main, environment).resolve("parent/nested");
    }
    write(build.resolve(SOURCE), JAVA_SOURCE.formatted(2));

    changedLines(build, Map.of());
    assertChangedLine(build, "demo/a/Value.java\tparent/nested/" + SOURCE + "\t4");

    String invalid = runner(build, environment, ":a:changedLines", "-Pcribro.diffBase=absent")
        .buildAndFail().getOutput();
    assertTrue(invalid.contains("cribro.diffBase absent does not resolve to a commit"), invalid);
  }

  @ParameterizedTest
  @CsvSource({"false,false", "false,true", "true,false", "true,true"})
  void helpAndClassesDoNotDiscoverGit(boolean coverageEnabled, boolean projectAppliesJacoco) throws Exception {
    Path build = directory.resolve("checkout");
    Map<String, String> environment = fixtureEnvironment(System.getenv());
    writeBuild(build);
    if (projectAppliesJacoco) {
      Files.writeString(build.resolve("build.gradle"),
          "subprojects { apply plugin: 'jacoco' }\n", StandardOpenOption.APPEND);
    }
    commitBase(build, environment);
    write(build.resolve(SOURCE), JAVA_SOURCE.formatted(2));
    Path trace = directory.resolve("git-trace");
    Map<String, String> overrides = Map.of("GIT_TRACE", trace.toString());

    BuildResult result =
        runnerWithOverrides(
                build, overrides, "help", "classes", "-Pcribro.diffCoverageEnabled=" + coverageEnabled)
            .build();

    if (Files.exists(trace)) {
      throw new AssertionError(result.getOutput() + "\nGit ran during help/classes:\n" + Files.readString(trace));
    }

    changedLines(build, overrides);
    assertAll(
        () -> assertTrue(Files.size(trace) > 0, trace::toString),
        () -> assertChangedLine(build));
  }

  @Test
  void ownershipRefusalAllowsAnAutomaticBaseButFailsAnExplicitBase() throws Exception {
    Path build = directory.resolve("checkout");
    Map<String, String> environment = fixtureEnvironment(System.getenv());
    writeBuild(build);
    commitBase(build, environment);
    Map<String, String> overrides =
        Map.of(
            "GIT_TEST_ASSUME_DIFFERENT_OWNER", "1",
            "GIT_CONFIG_GLOBAL", directory.resolve("missing-global-config").toString(),
            "GIT_CONFIG_SYSTEM", directory.resolve("missing-system-config").toString(),
            "LC_ALL", "C");

    BuildResult automatic =
        runnerWithOverrides(build, overrides, ":a:test", ":a:changedLines").build();

    assertAll(
        () ->
            assertTrue(
                automatic.getOutput().contains("Diff coverage: no base ref resolved"),
                automatic::getOutput),
        () ->
            assertEquals(
                List.of("# no base ref resolved"),
                Files.readAllLines(build.resolve("a/build/diff/changed-lines.txt")),
                "changed-lines file after Git refuses ownership"));

    String explicit =
        runnerWithOverrides(build, overrides, ":a:changedLines", "-Pcribro.diffBase=HEAD")
            .buildAndFail().getOutput();
    assertTrue(explicit.contains("dubious ownership"), explicit);
  }

  @Test
  void aChangedWorkTreeSelectionInvalidatesTheCachedTestInstrumentation() throws Exception {
    Path build = directory.resolve("export");
    Map<String, String> environment = fixtureEnvironment(System.getenv());
    writeBuild(build);
    Files.writeString(
        build.resolve("build.gradle"),
        "\nlogger.quiet('Configuring the test build')\n",
        StandardOpenOption.APPEND);
    commitBase(build, environment);
    write(build.resolve(SOURCE), JAVA_SOURCE.formatted(2));
    String[] tasks = {
      "--configuration-cache", "--rerun-tasks", ":a:test", "-Pcribro.diffBase=HEAD"
    };
    String reportTask = ":a:jacocoTestReport";
    Path executionData = build.resolve("a/build/jacoco/test.exec");
    Path xml = build.resolve("a/build/reports/jacoco/test/jacocoTestReport.xml");

    BuildResult configured = runner(build, environment, tasks).build();
    assertAll(
        () -> assertTrue(configured.getOutput().contains("Configuring the test build"), configured::getOutput),
        () -> assertNotNull(configured.task(reportTask), configured::getOutput),
        () -> assertTrue(Files.isRegularFile(executionData), executionData::toString),
        () -> assertTrue(Files.isRegularFile(xml), xml::toString));

    Files.delete(executionData);
    BuildResult cached = runner(build, environment, tasks).build();
    assertAll(
        () -> assertFalse(cached.getOutput().contains("Configuring the test build"), cached::getOutput),
        () -> assertNotNull(cached.task(reportTask), cached::getOutput),
        () -> assertTrue(Files.isRegularFile(executionData), executionData::toString));

    Files.delete(executionData);
    git(build, environment, "config", "core.bare", "true");
    BuildResult archive = runner(build, environment, tasks).build();
    assertAll(
        () -> assertTrue(archive.getOutput().contains("Configuring the test build"), archive::getOutput),
        () -> assertNull(archive.task(reportTask), archive::getOutput),
        () -> assertNotNull(archive.task(":a:diffCoverage"), archive::getOutput),
        () -> assertArchiveTestRun(build, archive.getOutput()),
        () -> assertTrue(Files.notExists(xml), xml::toString));
  }

  @Test
  void explicitlyRequestingAnArchiveJacocoReportRemovesThePreviousXml() throws Exception {
    Path build = directory.resolve("export");
    writeBuild(build);
    Path xml = build.resolve("a/build/reports/jacoco/test/jacocoTestReport.xml");
    write(xml, "<report name=\"previous\"/>");

    BuildResult result = runner(build, System.getenv(), ":a:jacocoTestReport",
        "--configuration-cache", "--offline").build();

    assertAll(
        () -> assertEquals(SKIPPED,
            result.task(":a:jacocoTestReport").getOutcome(), result::getOutput),
        () -> assertTrue(Files.notExists(xml), xml::toString));
  }

  private static void changedLines(Path build, Map<String, String> overrides) {
    runnerWithOverrides(build, overrides, ":a:changedLines", "-Pcribro.diffBase=HEAD").build();
  }

  private static void assertChangedLine(Path build) throws IOException {
    assertChangedLine(build, CHANGED_LINE);
  }

  private static void assertChangedLine(Path build, String expected) throws IOException {
    Path changedLines = build.resolve("a/build/diff/changed-lines.txt");
    assertEquals(
        List.of(expected),
        Files.readAllLines(changedLines).stream().filter(line -> !line.startsWith("#")).toList(),
        changedLines::toString);
  }

  private static void assertCoverageReportNamesTheChangedLine(Path build) throws IOException {
    Path report = build.resolve("a/build/reports/diff-coverage/test.txt");
    List<String> lines = Files.readAllLines(report);
    assertEquals(
        List.of("  " + SOURCE, "      4: not executed: return 2;"),
        lines.stream()
            .filter(line -> line.contains(SOURCE) || line.contains("4: not executed:"))
            .toList(),
        () -> report + ":\n" + String.join("\n", lines));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void theLinkedWorktreeFixtureLeavesTheCallerRepositoryAndIndexAlone(boolean selectCallerWorkTree)
      throws Exception {
    Map<String, String> clean = fixtureEnvironment(System.getenv());
    Path caller = directory.resolve("caller");
    Path source = caller.resolve("kept.txt");
    write(source, "base\n");
    commitBase(caller, clean);
    Path index = caller.resolve(".git/index");
    Path alternateIndex = Files.copy(index, directory.resolve("caller-index"));
    write(source, "uncommitted edit\n");
    String head = git(caller, clean, "rev-parse", "HEAD");
    byte[] indexBefore = Files.readAllBytes(index);
    byte[] alternateBefore = Files.readAllBytes(alternateIndex);

    Map<String, String> ambient = new HashMap<>();
    ambient.put("GIT_INDEX_FILE", alternateIndex.toString());
    if (selectCallerWorkTree) {
      ambient.put("GIT_DIR", caller.resolve(".git").toString());
      ambient.put("GIT_WORK_TREE", caller.toString());
    }
    Path main = directory.resolve("main");
    writeBuild(main);
    commitBase(main, ambient);
    Path linked = linkedWorktree(main, ambient);

    write(linked.resolve(SOURCE), JAVA_SOURCE.formatted(2));
    BuildResult result =
        runnerWithOverrides(linked, clean, ambient, ":a:changedLines", "-Pcribro.diffBase=HEAD").build();
    assertChangedLine(linked);
    assertAll(
        () -> assertTrue(Files.isRegularFile(linked.resolve(".git")), () -> linked + " markers"),
        () -> assertFalse(result.getOutput().contains("is not in a git work tree"), result::getOutput),
        () -> assertEquals(head, git(caller, clean, "rev-parse", "HEAD"), "caller HEAD"),
        () -> assertArrayEquals(indexBefore, Files.readAllBytes(index), "caller index"),
        () -> assertArrayEquals(alternateBefore, Files.readAllBytes(alternateIndex), "caller alternate index"),
        () -> assertEquals("uncommitted edit\n", Files.readString(source), "caller file"));
  }

  private static Path linkedWorktree(Path main, Map<String, String> environment)
      throws IOException, InterruptedException {
    Path linked = main.resolveSibling("linked");
    git(main, environment, "worktree", "add", "-q", linked.toString());
    return linked;
  }

  private static void commitBase(Path build, Map<String, String> environment)
      throws IOException, InterruptedException {
    git(build, environment, "init", "-q", "--initial-branch=main");
    git(build, environment, "add", "-A");
    git(build, environment, "-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", "base");
  }

  /** Writes a build of two modules, a and b, each with one passing JUnit test. */
  private static void writeBuild(Path build) throws IOException {
    write(
        build.resolve("settings.gradle"),
        "plugins { id '" + CribroSettingsPlugin.ID + "' }\n"
            + "rootProject.name = 'demo'\n"
            + "include 'a', 'b'\n");
    write(
        build.resolve("build.gradle"),
        """
        subprojects {
          apply plugin: 'java'
          repositories { mavenCentral() }
          dependencies {
            testImplementation platform('org.junit:junit-bom:5.14.4')
            testImplementation 'org.junit.jupiter:junit-jupiter'
            testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
          }
          test { useJUnitPlatform() }
        }
        """);
    write(build.resolve(SOURCE), JAVA_SOURCE.formatted(1));
    for (String module : List.of("a", "b")) {
      write(
          build.resolve(module + "/src/test/java/demo/" + module + "/PassingTest.java"),
          """
          package demo.%s;

          import org.junit.jupiter.api.Test;

          class PassingTest {
            @Test
            void passes() {}
          }
          """
              .formatted(module));
    }
  }

  private static void write(Path file, String text) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, text, UTF_8);
  }

  /** The environment of this JVM without the variables that point git at a repository. */
  private static Map<String, String> fixtureEnvironment(Map<String, String> ambient) {
    Map<String, String> environment = new HashMap<>(ambient);
    environment.keySet().removeIf(name -> name.regionMatches(true, 0, "GIT_", 0, 4));
    return environment;
  }

  private static GradleRunner runner(Path build, Map<String, String> environment, String... tasks) {
    return runnerWithOverrides(build, environment, Map.of(), tasks);
  }

  private static GradleRunner runnerWithOverrides(
      Path build, Map<String, String> overrides, String... tasks) {
    return runnerWithOverrides(build, System.getenv(), overrides, tasks);
  }

  private static GradleRunner runnerWithOverrides(
      Path build, Map<String, String> ambient, Map<String, String> overrides, String... tasks) {
    Map<String, String> environment = fixtureEnvironment(ambient);
    environment.putAll(overrides);
    List<String> arguments = new ArrayList<>(List.of("--quiet"));
    arguments.addAll(List.of(tasks));
    return GradleRunner.create()
        .withProjectDir(build.toFile())
        .withPluginClasspath()
        .withEnvironment(environment)
        .withArguments(arguments);
  }

  private static String git(Path directory, Map<String, String> environment, String... arguments)
      throws IOException, InterruptedException {
    List<String> command = new ArrayList<>();
    command.add("git");
    command.addAll(List.of("-c", "maintenance.auto=false"));
    command.addAll(List.of(arguments));
    ProcessBuilder builder =
        new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
    builder.environment().clear();
    builder.environment().putAll(fixtureEnvironment(environment));
    String noConfig = directory.resolve("absent-git-config").toAbsolutePath().toString();
    builder.environment().put("GIT_CONFIG_GLOBAL", noConfig);
    builder.environment().put("GIT_CONFIG_SYSTEM", noConfig);
    Process process = builder.start();
    String output = new String(process.getInputStream().readAllBytes(), UTF_8);
    assertEquals(0, process.waitFor(), () -> String.join(" ", command) + "\n" + output);
    return output.strip();
  }
}
