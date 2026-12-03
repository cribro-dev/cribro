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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code pitestDiff} mutates the main classes where the test runtime classpath holds them: as their
 * directories, or as an artifact of the project's main variant, such as the jar Gradle puts there
 * in their place in a module that applies {@code java-test-fixtures}, whatever task builds it.
 *
 * <p>The builds resolve JUnit from Maven Central, so the tests need the network, as {@link
 * KotlinBuildTest} does.
 */
class PitestDiffMainClassesTest {

  /** Drops the main classes directories from the test runtime classpath. */
  private static final String TEST_CLASSPATH_WITHOUT_MAIN =
      "sourceSets.test.runtimeClasspath ="
          + " files(sourceSets.test.output, configurations.testRuntimeClasspath)\n";

  private static final String TEST_FIXTURES = "id 'java-library'; id 'java-test-fixtures'";

  private static final String SURVIVOR = "survived: changed conditional boundary, in max";

  private static final String NO_MAIN_CLASSES =
      "Found none of the main classes on the test runtime classpath of :pitestDiff";

  /** The main classes directory as the failure message prints it, with the platform separator. */
  private static final String MAIN_CLASSES_DIR =
      Path.of("build", "classes", "java", "main").toString();

  @TempDir Path build;

  /**
   * Writes a one-class build whose only test covers one branch of {@code max}, with {@code plugins}
   * in its {@code plugins} block and {@code buildScript} at the end of {@code build.gradle}, and
   * commits it on top of an empty base, so every line of it is a changed line.
   */
  private void writeBuild(String plugins, String buildScript)
      throws IOException, InterruptedException {
    write(
        "settings.gradle",
        "plugins { id '" + CribroSettingsPlugin.ID + "' }\nrootProject.name = 'demo'\n");
    write(
        "build.gradle",
        """
        plugins { %s }
        repositories { mavenCentral() }
        dependencies {
            testImplementation platform('org.junit:junit-bom:5.14.4')
            testImplementation 'org.junit.jupiter:junit-jupiter'
            testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
        }
        test { useJUnitPlatform() }
        """
                .formatted(plugins)
            + buildScript);
    write(
        "src/main/java/demo/Calc.java",
        """
        package demo;

        public class Calc {
          public static int max(int a, int b) {
            if (a > b) {
              return a;
            }
            return b;
          }
        }
        """);
    write(
        "src/test/java/demo/CalcTest.java",
        """
        package demo;

        import static org.junit.jupiter.api.Assertions.assertEquals;

        import org.junit.jupiter.api.Test;

        class CalcTest {
          @Test
          void maxOfTwoAndOneIsTwo() {
            assertEquals(2, Calc.max(2, 1));
          }
        }
        """);
    git("init", "-q", "--initial-branch=main");
    git("-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "--allow-empty", "-m", "base");
    git("add", "-A");
    git("-c", "user.name=t", "-c", "user.email=t@t", "commit", "-q", "-m", "change");
  }

  private void write(String path, String text) throws IOException {
    Path file = build.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text, UTF_8);
  }

  private void git(String... arguments) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>();
    command.add("git");
    command.addAll(List.of(arguments));
    Process process =
        new ProcessBuilder(command).directory(build.toFile()).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), UTF_8);
    assertEquals(0, process.waitFor(), () -> String.join(" ", command) + "\n" + output);
  }

  private GradleRunner pitestDiff() {
    return GradleRunner.create()
        .withProjectDir(build.toFile())
        .withPluginClasspath()
        .withArguments("--quiet", "pitestDiff", "-Pcribro.diffBase=HEAD~1");
  }

  @Test
  void theMainClassesDirectoriesAreMutatedWhereTheTestClasspathHoldsThem() throws Exception {
    writeBuild("id 'java-library'", "");

    assertContains(pitestDiff().build().getOutput(), SURVIVOR);
  }

  @Test
  void aCachedPitestGraphMeasuresAChangeMadeAfterTheFirstRun() throws Exception {
    String configured = "Configuring the PIT fixture";
    writeBuild("id 'java-library'", "logger.quiet('" + configured + "')\n");
    GradleRunner cached = pitestDiff()
        .withArguments("--quiet", "pitestDiff", "-Pcribro.diffBase=HEAD", "--configuration-cache");

    BuildResult noTargets = cached.build();
    assertEquals(SKIPPED, noTargets.task(":pitestDiff").getOutcome(), noTargets::getOutput);
    assertContains(noTargets.getOutput(), configured);

    Path source = build.resolve("src/main/java/demo/Calc.java");
    Files.writeString(source, Files.readString(source, UTF_8).replace("a > b", "a >= b"), UTF_8);

    BuildResult withTarget = cached.build();
    assertContains(withTarget.getOutput(), SURVIVOR);
    assertFalse(withTarget.getOutput().contains(configured), withTarget::getOutput);
  }

  @Test
  void pitestUsesChangesMadeByADependencyOfChangedLines() throws Exception {
    writeBuild(
        "id 'java-library'",
        """
        def source = layout.projectDirectory.file('src/main/java/demo/Calc.java').asFile
        def editSource = tasks.register('editTrackedSource') {
          doLast { source.text = source.text.replace('a > b', 'a >= b') }
        }
        tasks.named('compileJava') { dependsOn(editSource) }
        tasks.named('changedLines') { dependsOn(editSource) }
        """);

    BuildResult withTarget = pitestDiff()
        .withArguments("--quiet", "pitestDiff", "-Pcribro.diffBase=HEAD", "--configuration-cache")
        .build();

    assertContains(withTarget.getOutput(), SURVIVOR);
  }

  @Test
  void theJarTasksArchiveIsMutatedWhereTestFixturesPutItOnTheTestClasspath() throws Exception {
    writeBuild(TEST_FIXTURES, "");

    assertContains(pitestDiff().build().getOutput(), SURVIVOR);
  }

  @Test
  void theTestFixturesJarIsNotAMainArtifact() throws Exception {
    writeBuild(
        TEST_FIXTURES,
        """
        tasks.register('mainArtifacts') {
            def files = tasks.named('pitestDiff').flatMap { it.mainArtifacts.elements }
            doLast { println 'main artifacts: ' + files.get()*.asFile*.name.sort() }
        }
        """);

    String output =
        GradleRunner.create()
            .withProjectDir(build.toFile())
            .withPluginClasspath()
            .withArguments("--quiet", "mainArtifacts")
            .build()
            .getOutput();
    assertContains(output, "main artifacts: [demo.jar]");
  }

  @Test
  void aJarOfAnotherTaskIsMutatedWhereRuntimeElementsPublishesIt() throws Exception {
    writeBuild(
        TEST_FIXTURES,
        """
        def fatJar = tasks.register('fatJar', Jar) { archiveClassifier = 'all'; from sourceSets.main.output }
        configurations.runtimeElements.outgoing.artifacts.clear()
        configurations.runtimeElements.outgoing.artifact(fatJar)
        """);

    assertContains(pitestDiff().build().getOutput(), SURVIVOR);
  }

  @Test
  void aJarACopyTaskWritesIsMutatedWhereRuntimeElementsPublishesIt() throws Exception {
    writeBuild(
        TEST_FIXTURES,
        """
        def copied = tasks.register('copiedJar', Copy) { from(tasks.named('jar')); into(layout.buildDirectory.dir('copied')) }
        configurations.runtimeElements.outgoing.artifacts.clear()
        configurations.runtimeElements.outgoing.artifact(layout.buildDirectory.file('copied/demo.jar')) { builtBy copied }
        """);

    assertContains(pitestDiff().build().getOutput(), SURVIVOR);
  }

  @Test
  void aTestClasspathWithoutTheMainClassesFailsTheTask() throws Exception {
    writeBuild("id 'java-library'", TEST_CLASSPATH_WITHOUT_MAIN);

    assertNoMainClassesFailure(pitestDiff().buildAndFail().getOutput());
  }

  @Test
  void aJarAddedAsAFileWithoutTheDirectoriesFailsTheTask() throws Exception {
    writeBuild(
        "id 'java-library'",
        "sourceSets.test.runtimeClasspath = files(sourceSets.test.output,"
            + " configurations.testRuntimeClasspath, tasks.named('jar'))\n");

    assertNoMainClassesFailure(pitestDiff().buildAndFail().getOutput());
  }

  @Test
  void theMainClassesAreMutatedWhereTheDirectoriesFollowAJarAddedAsAFile() throws Exception {
    writeBuild(
        "id 'java-library'",
        "sourceSets.test.runtimeClasspath = files(sourceSets.test.output,"
            + " configurations.testRuntimeClasspath, tasks.named('jar'),"
            + " sourceSets.main.output.classesDirs)\n");

    String output = pitestDiff().build().getOutput();
    assertContains(output, SURVIVOR);
    assertContains(output, ": 2 killed, ");
  }

  @Test
  void theJarTasksArchiveIsMutatedWhenTheConfigurationCacheIsReused() throws Exception {
    writeBuild(TEST_FIXTURES, "");
    GradleRunner cached =
        pitestDiff()
            .withArguments(
                "pitestDiff", "-Pcribro.diffBase=HEAD~1", "--configuration-cache");
    cached.build();

    String output = cached.build().getOutput();
    assertContains(output, "Reusing configuration cache.");
    assertContains(output, SURVIVOR);
  }

  private static void assertNoMainClassesFailure(String output) {
    assertContains(output, NO_MAIN_CLASSES + ". The classpath holds neither the directories [");
    assertContains(
        output,
        MAIN_CLASSES_DIR
            + "] nor the project's own jar resolved through configurations.testRuntimeClasspath,"
            + " such as the one java-test-fixtures puts there,");
    assertContains(
        output,
        "Add the directories to sourceSets.test.runtimeClasspath, the classpath pitestDiff runs"
            + " the tests with under PIT. PIT then mutates the main classes even where the tests"
            + " load them from another file, such as a jar added with files(...).");
  }

  private static void assertContains(String output, String expected) {
    assertTrue(output.contains(expected), () -> "expected:\n" + expected + "\nin:\n" + output);
  }
}
