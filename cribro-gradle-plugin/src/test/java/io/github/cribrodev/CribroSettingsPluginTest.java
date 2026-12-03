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
import static org.gradle.testkit.runner.TaskOutcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.gradle.internal.installation.CurrentGradleInstallation;
import org.gradle.internal.jvm.JpmsConfiguration;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A build gets cribro once, from the settings plugin or from the init script, and the {@code
 * cribro} task tells which of the two applied it.
 *
 * <p>Each test runs Gradle on a build of a Java project {@code :app} and a project {@code :docs}
 * with no plugin. The init script is the one {@code dist} writes, copied with {@code cribro.jar}
 * beside it, or alone where the test is about the missing jar. The build with its own JaCoCo
 * configuration resolves JaCoCo and JUnit from Maven Central.
 */
class CribroSettingsPluginTest {

  @TempDir Path build;

  @TempDir Path home;

  /** Writes the build, with {@code settingsPlugins} as the body of the settings plugins block. */
  private void writeBuild(String settingsPlugins) throws IOException {
    Files.writeString(
        build.resolve("settings.gradle"),
        """
        plugins {
        %s}
        rootProject.name = 'sample'
        include 'app', 'docs'
        """
            .formatted(settingsPlugins),
        UTF_8);
    Files.createDirectories(build.resolve("app"));
    Files.writeString(build.resolve("app/build.gradle"), "plugins { id 'java' }\n", UTF_8);
    Files.createDirectories(build.resolve("docs"));
  }

  /** Copies the init script and the jar from {@code dist}, and returns the init script. */
  private Path installInitScript() throws IOException {
    Files.copy(dist().resolve("cribro.jar"), home.resolve("cribro.jar"));
    return installInitScriptWithoutJar();
  }

  /** Copies the init script alone from {@code dist}, and returns it. */
  private Path installInitScriptWithoutJar() throws IOException {
    return Files.copy(dist().resolve("cribro.init.gradle"), home.resolve("cribro.init.gradle"));
  }

  private static Path dist() {
    return Path.of(System.getProperty("cribro.dist"));
  }

  private BuildResult run(Path initScript, String... tasks) {
    return runner(initScript, tasks).build();
  }

  private GradleRunner runner(Path initScript, String... tasks) {
    List<String> arguments = new ArrayList<>();
    if (initScript != null) {
      arguments.add("--init-script");
      arguments.add(initScript.toString());
    }
    arguments.add("--quiet");
    arguments.addAll(List.of(tasks));
    return GradleRunner.create()
        .withEnvironment(fixtureEnvironment())
        .withProjectDir(build.toFile())
        .withPluginClasspath()
        .withArguments(arguments);
  }

  /** Returns the line of the guide that runs {@code test}, or the whole output if there is none. */
  private static String testCommand(BuildResult result) {
    return result.getOutput().lines()
        .filter(line -> line.endsWith("<project>:test"))
        .findFirst()
        .orElse(result.getOutput());
  }

  @Test
  void theInitScriptAppliesCribroToABuildThatDoesNotApplyIt() throws IOException {
    writeBuild("");
    Path initScript = installInitScript();

    BuildResult result = run(initScript, "cribro");

    // Whether the directory is written from ~ depends on where the temporary directory lies, and
    // CribroGuideTaskTest covers that, and the quoting a Windows temporary directory needs; here the
    // command has to pass the init script.
    assertEquals(
        "./gradlew --init-script <dir>/cribro.init.gradle <project>:test",
        testCommand(result)
            .replaceFirst("\\S+/cribro\\.init\\.gradle'?", "<dir>/cribro.init.gradle"));
  }

  @Test
  void theDistInitScriptNamesThePluginVersionItWasBuiltWith() throws IOException {
    String initScript =
        Files.readString(dist().resolve("cribro.init.gradle"), UTF_8);

    assertEquals(
        List.of("            classpath \"io.github.cribro-dev:cribro-gradle-plugin:"
            + CribroPlugin.version() + "\""),
        initScript.lines().filter(line -> line.contains("cribro-gradle-plugin:")).toList());
  }

  /**
   * The build's copy and the init script's copy come from different class loaders, so a second
   * application would register the {@code cribro} task twice and fail the build.
   */
  @Test
  void theInitScriptLeavesABuildThatAppliesCribroAlone() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Path initScript = installInitScript();

    BuildResult result = run(initScript, "cribro");

    assertEquals("./gradlew <project>:test", testCommand(result));
  }

  @Test
  void theGuideListsOnlyTheJavaProjects() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");

    BuildResult result = run(null, "cribro");

    assertEquals(
        "Projects with diffCoverage, changedLines, and pitestDiff: :app",
        result.getOutput().lines()
            .filter(line -> line.startsWith("Projects with"))
            .findFirst()
            .orElse(result.getOutput()));
  }

  @Test
  void theSettingsPluginAddsTheTasksToTheJavaProject() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");

    assertProjectTasks(run(null, "--dry-run", ":app:changedLines", ":app:diffCoverage", ":app:pitestDiff"));
  }

  @Test
  void theInitScriptAddsTheTasksToTheJavaProject() throws IOException {
    writeBuild("");
    Path initScript = installInitScript();

    assertProjectTasks(
        run(initScript, "--dry-run", ":app:changedLines", ":app:diffCoverage", ":app:pitestDiff"));
  }

  /**
   * Under configure-on-demand, {@code :cribro} configures the root project first, and its
   * dependency on every project then configures the others, so the guide lists all of them. A
   * subproject that depends on the root's evaluation must not make cribro fail.
   */
  @Test
  void aQualifiedCribroListsEveryJavaProjectUnderConfigureOnDemand() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Files.writeString(build.resolve("docs/build.gradle"), "evaluationDependsOn(':')\n", UTF_8);

    BuildResult result = run(null, "--configure-on-demand", ":cribro");

    assertEquals(
        List.of("Projects with diffCoverage, changedLines, and pitestDiff: :app"),
        projectLines(result));
  }

  /** An unqualified task name makes Gradle configure every project to look for the task. */
  @Test
  void anUnqualifiedCribroListsEveryJavaProjectUnderConfigureOnDemand() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");

    BuildResult result = run(null, "--configure-on-demand", "cribro");

    assertEquals(
        List.of("Projects with diffCoverage, changedLines, and pitestDiff: :app"),
        projectLines(result));
  }

  @Test
  void theGuideIsTheSameWhenTheConfigurationCacheIsReused() throws IOException {
    writeBuild("");
    Path initScript = installInitScript();

    // Without --quiet, which hides the line that says the cache was reused.
    GradleRunner runner =
        GradleRunner.create()
            .withProjectDir(build.toFile())
            .withPluginClasspath()
            .withArguments("--init-script", initScript.toString(), "--configuration-cache", "cribro");
    BuildResult stored = runner.build();
    BuildResult reused = runner.build();

    assertEquals(
        List.of(
            List.of("Projects with diffCoverage, changedLines, and pitestDiff: :app"),
            List.of("Projects with diffCoverage, changedLines, and pitestDiff: :app"),
            List.of("Reusing configuration cache.")),
        List.of(
            projectLines(stored),
            projectLines(reused),
            reused.getOutput().lines()
                .filter(line -> line.startsWith("Reusing configuration cache"))
                .toList()));
  }

  /**
   * Isolated Projects fails the build when one project reads the state of another, which the guide
   * would otherwise do to find the Java projects.
   */
  @Test
  void theGuideListsTheJavaProjectsUnderIsolatedProjects() throws IOException {
    writeBuild("");
    Path initScript = installInitScript();

    // Without --quiet, which hides the line that says the cache was reused.
    GradleRunner runner =
        GradleRunner.create()
            .withProjectDir(build.toFile())
            .withPluginClasspath()
            .withArguments(
                "--init-script",
                initScript.toString(),
                "-Dorg.gradle.unsafe.isolated-projects=true",
                "cribro",
                // Configures the tasks cribro adds to the Java project as well; the build has no
                // repository, so a task that resolves PIT or JaCoCo would fail on its own.
                ":app:changedLines");
    BuildResult stored = runner.build();
    BuildResult reused = runner.build();

    assertEquals(
        List.of(
            List.of("Projects with diffCoverage, changedLines, and pitestDiff: :app"),
            List.of("Projects with diffCoverage, changedLines, and pitestDiff: :app"),
            List.of("Reusing configuration cache.")),
        List.of(
            projectLines(stored),
            projectLines(reused),
            reused.getOutput().lines()
                .filter(line -> line.startsWith("Reusing configuration cache"))
                .toList()));
  }

  /** In one dependency graph, conflict resolution would merge the two into one component. */
  @Test
  void projectsThatShareAGroupAndANameAreEachListed() throws IOException {
    Files.writeString(
        build.resolve("settings.gradle"),
        """
        plugins {
          id 'io.github.cribro-dev.cribro'
        }
        rootProject.name = 'sample'
        include 'client:common', 'server:common'
        """,
        UTF_8);
    for (String directory : List.of("client/common", "server/common")) {
      Files.createDirectories(build.resolve(directory));
      Files.writeString(
          build.resolve(directory + "/build.gradle"),
          """
          plugins { id 'java' }
          group = 'org.example'
          version = '1.0'
          """,
          UTF_8);
    }

    BuildResult result = run(null, "-Dorg.gradle.unsafe.isolated-projects=true", "cribro");

    assertEquals(
        List.of("Projects with diffCoverage, changedLines, and pitestDiff: :client:common, :server:common"),
        projectLines(result));
  }

  /** The graph that resolves the subproject has the root project as its root component. */
  @Test
  void aSubprojectThatSharesTheCoordinatesOfTheRootIsListed() throws IOException {
    Files.writeString(
        build.resolve("settings.gradle"),
        """
        plugins {
          id 'io.github.cribro-dev.cribro'
        }
        rootProject.name = 'common'
        include 'lib:common'
        """,
        UTF_8);
    Files.createDirectories(build.resolve("lib/common"));
    String javaProject =
        """
        plugins { id 'java' }
        group = 'org.example'
        version = '1.0'
        """;
    Files.writeString(build.resolve("build.gradle"), javaProject, UTF_8);
    Files.writeString(build.resolve("lib/common/build.gradle"), javaProject, UTF_8);

    BuildResult result = run(null, "-Dorg.gradle.unsafe.isolated-projects=true", "cribro");

    assertEquals(
        List.of("Projects with diffCoverage, changedLines, and pitestDiff: :, :lib:common"),
        projectLines(result));
  }

  @Test
  void aRootProjectThatAppliesJavaIsListedUnderIsolatedProjects() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Files.writeString(build.resolve("build.gradle"), "plugins { id 'java' }\n", UTF_8);

    BuildResult result = run(null, "-Dorg.gradle.unsafe.isolated-projects=true", "cribro");

    assertEquals(
        List.of("Projects with diffCoverage, changedLines, and pitestDiff: :, :app"),
        projectLines(result));
  }

  /**
   * A variant without the Usage and Category attributes matches the request, so where the cribro
   * variant cannot be consumed Gradle selects that one, which carries no answer.
   */
  @Test
  void aProjectWhoseCribroVariantCannotBeConsumedFailsTheGuide() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Files.writeString(
        build.resolve("app/build.gradle"),
        """
        plugins { id 'java' }
        configurations.cribroProjectElements.canBeConsumed = false
        configurations.consumable('bare') {
          attributes.attribute(Attribute.of('org.example.flavor', String), 'plain')
        }
        """,
        UTF_8);

    BuildResult result = runner(null, "cribro").buildAndFail();

    assertEquals(
        "   > Cannot tell whether :app applies the java plugin: its dependency resolved to variant"
            + " bare instead of cribroProjectElements",
        result.getOutput().lines()
            .filter(line -> line.contains("Cannot tell whether"))
            .findFirst()
            .orElse(result.getOutput()));
  }

  /** A project with no variant to select fails the guide rather than drop out of the list. */
  @Test
  void aProjectWithNoVariantToConsumeFailsTheGuide() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Files.writeString(
        build.resolve("docs/build.gradle"),
        "configurations.cribroProjectElements.canBeConsumed = false\n",
        UTF_8);

    BuildResult result = runner(null, "cribro").buildAndFail();

    assertEquals(
        "   > Could not resolve project ':docs'.",
        result.getOutput().lines()
            .filter(line -> line.contains("Could not resolve"))
            .findFirst()
            .orElse(result.getOutput()));
  }

  /**
   * {@code getByName} runs the task-configuration action of {@code :app} while its script runs, and
   * resolving {@code testModulePath} there makes Gradle configure {@code :lib} inside that action,
   * where it refuses {@code Project#afterEvaluate}.
   */
  @Test
  void aProjectConfiguredFromATaskActionOfAnotherGetsTheOverrides() throws IOException {
    Files.writeString(
        build.resolve("settings.gradle"),
        """
        plugins {
          id 'io.github.cribro-dev.cribro'
        }
        rootProject.name = 'sample'
        include 'app', 'lib'
        """,
        UTF_8);
    Files.createDirectories(build.resolve("app"));
    Files.writeString(
        build.resolve("app/build.gradle"),
        """
        plugins { id 'java' }
        configurations { testModulePath }
        dependencies { testModulePath project(':lib') }
        tasks.withType(Test).configureEach {
          jvmArgs "-Dtest.module.path=${configurations.testModulePath.asPath}"
        }
        tasks.getByName('test')
        """,
        UTF_8);
    Files.createDirectories(build.resolve("lib"));
    Files.writeString(
        build.resolve("lib/build.gradle"),
        """
        plugins {
          id 'java'
          id 'jacoco'
        }
        test { jacoco { enabled = false } }
        """
            + PRINT_COVERAGE_WIRING,
        UTF_8);

    markAsWorkTree();
    BuildResult result = run(null, ":lib:printCoverageWiring");

    assertEquals(
        List.of(
            "jacoco on test: true",
            "test finalized by: [:lib:jacocoTestReport]",
            "jacocoTestReport finalized by: [:lib:diffCoverage]"),
        result.getOutput().lines().toList());
  }

  @Test
  void aProjectThatDisablesJacocoOnTestGetsTheOverrides() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Files.writeString(
        build.resolve("app/build.gradle"),
        """
        plugins {
          id 'java'
          id 'jacoco'
        }
        test { jacoco { enabled = false } }
        """
            + PRINT_COVERAGE_WIRING,
        UTF_8);

    markAsWorkTree();
    BuildResult result = run(null, ":app:printCoverageWiring");

    assertEquals(
        List.of(
            "jacoco on test: true",
            "test finalized by: [:app:jacocoTestReport]",
            "jacocoTestReport finalized by: [:app:diffCoverage]"),
        result.getOutput().lines().toList());
  }

  @Test
  void aJavaPluginAppliedAfterTheScriptRanGetsTheOverrides() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Files.writeString(
        build.resolve("app/build.gradle"),
        """
        afterEvaluate { apply plugin: 'java' }
        """
            + PRINT_COVERAGE_WIRING,
        UTF_8);

    markAsWorkTree();
    BuildResult result = run(null, ":app:printCoverageWiring");

    assertEquals(
        List.of(
            "jacoco on test: true",
            "test finalized by: [:app:jacocoTestReport]",
            "jacocoTestReport finalized by: [:app:diffCoverage]"),
        result.getOutput().lines().toList());
  }

  @Test
  void aBuildOutsideAWorkTreeRunsTestWithoutJacocoAndThenDiffCoverage() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Files.writeString(
        build.resolve("app/build.gradle"), "plugins { id 'java' }\n" + PRINT_COVERAGE_WIRING, UTF_8);

    BuildResult result = run(null, ":app:printCoverageWiring");

    assertEquals(
        List.of(
            "jacoco on test: false",
            "test finalized by: [:app:diffCoverage]",
            "jacocoTestReport finalized by: []"),
        result.getOutput().lines().toList());
  }

  @Test
  void aBuildOutsideAWorkTreeWithDiffCoverageDisabledFinalizesNothing() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Files.writeString(
        build.resolve("app/build.gradle"), "plugins { id 'java' }\n" + PRINT_COVERAGE_WIRING, UTF_8);

    BuildResult result =
        run(null, ":app:printCoverageWiring", ":app:test", "-Pcribro.diffCoverageEnabled=false");

    assertEquals(
        List.of(
            "jacoco on test: false", "test finalized by: []", "jacocoTestReport finalized by: []"),
        result.getOutput().lines().toList());
  }

  @ParameterizedTest
  @CsvSource({"jacocoTestReport, false", "jacocoTestCoverageVerification, true"})
  void anArchiveKeepsStandardJacocoTasksWithoutCribroInstrumentation(
      String jacocoTask, boolean coverageEnabled) throws Exception {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    String task = ":app:" + jacocoTask;
    BuildResult result =
        run(
            null,
            ":app:test",
            task,
            "-Pcribro.diffCoverageEnabled=" + coverageEnabled,
            "--configuration-cache",
            "--offline");

    assertEquals(SKIPPED, result.task(task).getOutcome(), result::getOutput);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anArchiveKeepsTheProjectsJacocoReportAndCoverageThreshold(boolean automaticCoverage) throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Files.writeString(
        build.resolve("app/build.gradle"),
        """
        plugins {
          id 'java'
          id 'jacoco'
        }
        repositories { mavenCentral() }
        dependencies {
          testImplementation platform('org.junit:junit-bom:5.14.4')
          testImplementation 'org.junit.jupiter:junit-jupiter'
          testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
        }
        test { useJUnitPlatform() }
        jacocoTestReport {
          reports { xml.required = true }
        }
        jacocoTestCoverageVerification {
          violationRules {
            rule {
              limit {
                counter = 'LINE'
                minimum = 1.0
              }
            }
          }
        }
        """,
        UTF_8);
    Path java = Files.createDirectories(build.resolve("app/src/main/java"));
    Files.writeString(
        java.resolve("Example.java"),
        """
        class Example {
          static int covered() {
            return 1;
          }
          static int missed() {
            return 2;
          }
        }
        """,
        UTF_8);
    Path tests = Files.createDirectories(build.resolve("app/src/test/java"));
    Files.writeString(
        tests.resolve("ExampleTest.java"),
        """
        import org.junit.jupiter.api.Test;
        import static org.junit.jupiter.api.Assertions.assertEquals;
        class ExampleTest {
          @Test
          void coversOneMethod() {
            assertEquals(1, Example.covered());
          }
        }
        """,
        UTF_8);

    String coverageFlag = "-Pcribro.diffCoverageEnabled=" + automaticCoverage;
    BuildResult reportRun = runner(null, ":app:test", ":app:jacocoTestReport", coverageFlag).build();
    Path executionData = build.resolve("app/build/jacoco/test.exec");
    Path report = build.resolve("app/build/reports/jacoco/test/jacocoTestReport.xml");
    String notice = "Diff coverage: skipped, since " + build.toRealPath() + " is not in a git work tree.";
    assertAll(
        () -> assertTrue(Files.size(executionData) > 0, executionData::toString),
        () -> assertEquals(SUCCESS, reportRun.task(":app:test").getOutcome(), reportRun::getOutput),
        () ->
            assertEquals(
                SUCCESS, reportRun.task(":app:jacocoTestReport").getOutcome(), reportRun::getOutput),
        () -> {
          String xml = Files.readString(report, UTF_8);
          assertAll(
              () -> assertTrue(xml.contains("<line nr=\"3\" mi=\"0\" ci=\"2\""), () -> xml),
              () -> assertTrue(xml.contains("<line nr=\"6\" mi=\"2\" ci=\"0\""), () -> xml));
        },
        () ->
            assertEquals(
                automaticCoverage ? List.of(notice) : List.of(),
                reportRun.getOutput().lines().filter(line -> line.startsWith("Diff coverage:")).toList(),
                reportRun::getOutput),
        () -> {
          BuildResult thresholdRun =
              runner(null, ":app:jacocoTestCoverageVerification", coverageFlag).buildAndFail();
          assertTrue(thresholdRun.getOutput().contains("lines covered ratio"), thresholdRun::getOutput);
        });
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aLaterAfterProjectActionKeepsItsJacocoOverrides(boolean automaticCoverage) throws Exception {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Files.writeString(
        build.resolve("app/build.gradle"),
        """
        plugins { id 'java'; id 'jacoco' }
        gradle.afterProject { evaluated ->
          if (evaluated == project) {
            jacoco.toolVersion = '0.8.12'
            test.jacoco.enabled = false
            test.finalizedBy.getDependencies(test)
            test.jacoco.enabled = %1$s
            jacocoTestReport.enabled = %1$s
            jacocoTestReport.reports.xml.required = false
          }
        }
        tasks.register('printLateJacocoSettings') {
          doLast {
            def report = tasks.jacocoTestReport
            tasks.test.finalizedBy.getDependencies(tasks.test)
            report.finalizedBy.getDependencies(report)
            def hasAgent = tasks.test.jvmArgumentProviders*.name.contains('jacocoAgent')
            println("version=${jacoco.toolVersion}, agent=${tasks.test.jacoco.enabled}, " +
                    "report=${report.enabled}, xml=${report.reports.xml.required.get()}, provider=${hasAgent}")
          }
        }
        """.formatted(!automaticCoverage),
        UTF_8);
    markAsWorkTree();

    BuildResult result =
        run(
            null,
            ":app:printLateJacocoSettings",
            "-Pcribro.diffCoverageEnabled=" + automaticCoverage,
            "-Pcribro.jacocoVersion=0.8.13");

    assertEquals(
        "version=0.8.12, agent=" + !automaticCoverage + ", report=" + !automaticCoverage + ", xml=false, provider=true",
        result.getOutput().strip());
  }

  @Test
  void anArchiveLetsGradleConfigureACustomJacocoReport() throws Exception {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Files.writeString(
        build.resolve("app/build.gradle"),
        """
        plugins { id 'java' }
        import org.gradle.testing.jacoco.tasks.JacocoReport
        tasks.register('projectReport', JacocoReport) {
          jacocoClasspath = files('project-configured-ant.jar')
        }
        tasks.register('printProjectReport') {
          doLast {
            def report = tasks.projectReport
            def usesGradleDefault = report.jacocoClasspath.is(configurations.getByName('jacocoAnt'))
            println "enabled=${report.enabled}, usesGradleDefault=${usesGradleDefault}"
          }
        }
        """,
        UTF_8);

    BuildResult result = run(null, ":app:printProjectReport");

    assertEquals("enabled=true, usesGradleDefault=true", result.getOutput().strip());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anOptedOutTestNeedsNeitherGitNorCribrosAgent(boolean checkout) throws Exception {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    if (checkout) {
      markAsWorkTree();
    }
    Path xml = build.resolve("app/build/reports/jacoco/test/jacocoTestReport.xml");
    Files.createDirectories(xml.getParent());
    Files.writeString(xml, "<report name=\"previous\"/>", UTF_8);
    Path trace = home.resolve("git-trace");
    Map<String, String> environment = fixtureEnvironment();
    environment.put("GIT_TRACE", trace.toString());

    BuildResult result =
        runner(null, ":app:test", "-Pcribro.diffCoverageEnabled=false", "--configuration-cache", "--offline")
            .withEnvironment(environment)
            .build();

    assertAll(
        () -> assertFalse(Files.exists(trace), trace::toString),
        () -> assertNull(result.task(":app:diffCoverage"), result::getOutput),
        () -> assertEquals(checkout, Files.exists(xml), xml::toString));
  }

  @ParameterizedTest
  @CsvSource({"test,false", "test,true", "extraTest,true"})
  void aLaterAfterProjectActionCanEnableCribrosAgent(String testTask, boolean checkout) throws Exception {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Files.writeString(
        build.resolve("app/build.gradle"),
        """
        plugins { id 'java' }
        repositories { mavenCentral() }
        dependencies {
          testImplementation platform('org.junit:junit-bom:5.14.4')
          testImplementation 'org.junit.jupiter:junit-jupiter'
          testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
        }
        tasks.named('test', Test) { useJUnitPlatform() }
        tasks.register('extraTest', Test) {
          testClassesDirs = sourceSets.test.output.classesDirs
          classpath = sourceSets.test.runtimeClasspath
          useJUnitPlatform()
        }
        gradle.afterProject { evaluated ->
          if (evaluated == project) {
            def task = tasks.named('%s', Test).get()
            task.finalizedBy.getDependencies(task)
            task.jacoco.enabled = true
          }
        }
        """.formatted(testTask),
        UTF_8);
    Path test = Files.createDirectories(build.resolve("app/src/test/java")).resolve("ExampleTest.java");
    Files.writeString(
        test, "class ExampleTest { @org.junit.jupiter.api.Test void passes() {} }", UTF_8);
    if (checkout) {
      markAsWorkTree();
    }

    String taskPath = ":app:" + testTask;
    String coverageFlag = "-Pcribro.diffCoverageEnabled=" + (!checkout || !testTask.equals("test"));
    BuildResult result = runner(null, taskPath, coverageFlag, "--configuration-cache").build();

    Path executionData = build.resolve("app/build/jacoco/" + testTask + ".exec");
    assertAll(
        () -> assertEquals(SUCCESS, result.task(taskPath).getOutcome(), result::getOutput),
        () -> assertTrue(Files.isRegularFile(executionData), executionData::toString),
        () -> assertEquals(!checkout, result.task(":app:diffCoverage") != null, result::getOutput));
  }

  @Test
  void aSkippedPitestRunWithNoChangedSourceRemovesExistingResults() throws Exception {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Git git = new Git(build.toFile(), fixtureEnvironment());
    git.output("init", "--quiet");
    git.output("-c", "user.name=Test", "-c", "user.email=test@example.com",
        "commit", "--allow-empty", "--message", "base");
    String[] arguments = {":app:pitestDiff", "--configuration-cache", "--offline",
        "-Pcribro.diffBase=HEAD"};

    Path report = seedPitestReports();
    BuildResult first = runner(null, arguments).build();
    assertAll(
        () -> assertEquals(SKIPPED, first.task(":app:pitestDiff").getOutcome(), first::getOutput),
        () -> assertTrue(Files.notExists(report), report::toString));

    seedPitestReports();
    BuildResult cached = runner(null, arguments).build();
    assertAll(
        () -> assertEquals(SKIPPED, cached.task(":app:pitestDiff").getOutcome(), cached::getOutput),
        () -> assertTrue(Files.notExists(report), report::toString));

    Path source = Files.createDirectories(build.resolve("app/src/main/java")).resolve("Example.java");
    Files.writeString(source, "class Example {}", UTF_8);
    BuildResult missingPit = runner(null, arguments).buildAndFail();
    assertAll(
        () -> assertTrue(missingPit.getOutput().contains("Cannot resolve PIT for :app:pitestDiff"),
            missingPit::getOutput),
        () -> assertTrue(missingPit.getOutput().contains("org.pitest:pitest-command-line"),
            missingPit::getOutput));
  }

  private Path seedPitestReports() throws IOException {
    Path report = Files.createDirectories(build.resolve("app/build/reports/pitest-diff"));
    Files.writeString(report.resolve("pit.log"), "previous PIT output\n", UTF_8);
    Files.writeString(report.resolve("survivors.txt"), "previous mutation report\n", UTF_8);
    return report;
  }

  @Test
  void archivePitestDiffNeedsNoRepositoriesWithTheConfigurationCache() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Path report = seedPitestReports();

    BuildResult result =
        runner(null, ":app:pitestDiff", "--configuration-cache").build();

    assertArchivePitestSkip(result);
    assertTrue(Files.notExists(report), report::toString);
  }

  @Test
  void archivePitestDiffNeedsNoCachedPitWithTheConfigurationCache() throws Exception {
    writeBuild("");
    Files.writeString(
        build.resolve("app/build.gradle"),
        "plugins { id 'java' }\nrepositories { mavenCentral() }\n",
        UTF_8);
    Path initScript = installInitScript();
    Path coldHome = Files.createDirectory(home.resolve("gradle"));
    Path gradle = CurrentGradleInstallation.get().getGradleHome().toPath();
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.addAll(JpmsConfiguration.forDaemonProcesses(Runtime.version().feature(), true));
    command.addAll(
        List.of(
            "-classpath",
            gradle.resolve("lib") + File.separator + "*",
            "org.gradle.launcher.GradleMain",
            "--quiet",
            "--no-daemon",
            "--no-watch-fs",
            "-Dorg.gradle.jvmargs=",
            "-Dorg.gradle.internal.instrumentation.agent=false",
            "--gradle-user-home",
            coldHome.toString(),
            "--init-script",
            initScript.toString(),
            "--configuration-cache",
            "--offline",
            ":app:pitestDiff"));
    ProcessBuilder launcher =
        new ProcessBuilder(command).directory(build.toFile()).redirectErrorStream(true);
    launcher.environment().clear();
    launcher.environment().putAll(fixtureEnvironment());

    Process process = launcher.start();
    String output = new String(process.getInputStream().readAllBytes(), UTF_8);
    assertEquals(0, process.waitFor(), output);
    assertArchivePitestSkip(output);
  }

  @Test
  void changedLinesAndTestShareOneSkipNoticeInAnArchive() throws IOException {
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");

    BuildResult result =
        runner(null, ":app:changedLines", ":app:test", ":app:pitestDiff", "--configuration-cache")
            .build();

    assertArchivePitestSkip(result);
  }

  private void assertArchivePitestSkip(BuildResult result) throws IOException {
    assertAll(
        () -> assertEquals(SKIPPED, result.task(":app:pitestDiff").getOutcome(), result::getOutput),
        () -> assertEquals(SUCCESS, result.task(":app:changedLines").getOutcome(), result::getOutput),
        () -> assertArchivePitestSkip(result.getOutput()));
  }

  private void assertArchivePitestSkip(String output) throws IOException {
    Path changedLines = build.resolve("app/build/diff/changed-lines.txt");
    String notice = "Diff coverage: skipped, since " + build.toRealPath() + " is not in a git work tree.";
    assertAll(
        () ->
            assertEquals(
                List.of(notice),
                output.lines().filter(line -> line.startsWith("Diff coverage:")).toList(),
                () -> output),
        () ->
            assertEquals(
                List.of("# not in a git work tree"),
                Files.readAllLines(changedLines, UTF_8),
                changedLines::toString));
  }

  private void markAsWorkTree() {
    new Git(build.toFile(), fixtureEnvironment()).output("init", "--quiet");
  }

  private static Map<String, String> fixtureEnvironment() {
    Map<String, String> environment = new HashMap<>(System.getenv());
    environment.keySet().removeIf(name -> name.regionMatches(true, 0, "GIT_", 0, 4));
    return environment;
  }

  /**
   * Registers {@code printCoverageWiring}, which prints whether JaCoCo instruments {@code test} and
   * which tasks finalize {@code test} and {@code jacocoTestReport}.
   */
  private static final String PRINT_COVERAGE_WIRING =
      """
      tasks.register('printCoverageWiring') {
        doLast {
          def test = tasks.test
          def report = tasks.findByName('jacocoTestReport')
          def finalizers = test.finalizedBy.getDependencies(test)*.path
          println "jacoco on test: ${test.extensions.findByName('jacoco')?.enabled ?: false}"
          println "test finalized by: ${finalizers}"
          if (report == null) {
            println "jacocoTestReport finalized by: []"
          } else {
            println "jacocoTestReport finalized by: ${report.finalizedBy.getDependencies(report)*.path}"
          }
        }
      }
      """;

  /** Returns the lines between the version line and the guide, which describe the projects. */
  private static List<String> projectLines(BuildResult result) {
    return result.getOutput().lines()
        .dropWhile(line -> !line.startsWith("cribro "))
        .skip(2)
        .takeWhile(line -> !line.isEmpty())
        .toList();
  }

  @Test
  void aSnapshotInitScriptWithoutItsJarFailsAndNamesTheDirectory() throws IOException {
    assumeTrue(CribroPlugin.version().endsWith("-SNAPSHOT"), "the build's version is a release");
    writeBuild("");
    Path initScript = installInitScriptWithoutJar();

    BuildResult result = runner(initScript, "cribro").buildAndFail();

    assertEquals(
        "No cribro.jar beside " + initScript + ", and cribro " + CribroPlugin.version()
            + " is a development build that the Gradle Plugin Portal does not host. Copy"
            + " cribro-gradle-plugin/build/dist/cribro.jar of the cribro build into " + home + ".",
        result.getOutput().lines()
            .filter(line -> line.contains("No cribro.jar beside"))
            .findFirst()
            .orElse(result.getOutput()));
  }

  /** The jar is needed only to apply cribro, which a build that applies it itself does not need. */
  @Test
  void aSnapshotInitScriptWithoutItsJarLeavesABuildThatAppliesCribroAlone() throws IOException {
    assumeTrue(CribroPlugin.version().endsWith("-SNAPSHOT"), "the build's version is a release");
    writeBuild("  id 'io.github.cribro-dev.cribro'\n");
    Path initScript = installInitScriptWithoutJar();

    BuildResult result = run(initScript, "cribro");

    assertEquals("./gradlew <project>:test", testCommand(result));
  }

  private static void assertProjectTasks(BuildResult result) {
    assertEquals(
        List.of(":app:changedLines SKIPPED", ":app:diffCoverage SKIPPED", ":app:pitestDiff SKIPPED"),
        result.getOutput().lines()
            .filter(line -> line.matches(":app:(changedLines|diffCoverage|pitestDiff) .*"))
            .sorted()
            .toList());
  }
}
