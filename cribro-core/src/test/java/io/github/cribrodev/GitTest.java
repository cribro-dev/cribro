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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * One git command runs, and one diff is measured, once per instance, and a failing command is told
 * apart from an empty result.
 *
 * <p>The cache is asserted by changing the repository between two identical calls, since a call
 * that ran again would report the new state.
 */
class GitTest {

  @TempDir Path directory;

  private TestGitRepository repository;

  @BeforeEach
  void createRepository() {
    repository = new TestGitRepository(directory);
  }

  @Test
  void aRepeatedCommandKeepsTheAnswerOfItsFirstRun() throws Exception {
    repositoryWithOneCommit();
    Git git = new Git(directory.toFile());
    String first = git.output("rev-parse", "HEAD");

    commit("second");

    assertEquals(first, git.output("rev-parse", "HEAD"), "rev-parse HEAD after a second commit");
    assertNotEquals(first, head(), "the commit HEAD names after the second commit");
  }

  @Test
  void aCommandIsKeyedByItsWholeArgumentList() throws Exception {
    repositoryWithOneCommit();
    Git git = new Git(directory.toFile());
    git.output("rev-parse", "HEAD");

    commit("second");

    assertEquals(head(), git.output("rev-parse", "master"), "rev-parse master");
  }

  @Test
  void aFailingCommandComesBackAsNullRatherThanAsEmptyOutput() throws Exception {
    repositoryWithOneCommit();

    assertNull(
        new Git(directory.toFile())
            .outputOrNull("rev-parse", "--verify", "--quiet", "absent^{commit}"),
        "a ref that does not resolve");
  }

  @Test
  void aFailingCommandReportsWhatGitPrinted() throws Exception {
    repositoryWithOneCommit();
    Git git = new Git(directory.toFile());

    CribroException thrown =
        assertThrows(CribroException.class, () -> git.output("rev-parse", "absent"));

    String prefix = "git rev-parse absent failed: ";
    assertTrue(
        thrown.getMessage().startsWith(prefix),
        () -> "the command that failed: " + thrown.getMessage());
    assertNotEquals(
        "",
        thrown.getMessage().substring(prefix.length()),
        () -> "what git printed about the ref: " + thrown.getMessage());
  }

  @Test
  void aCommandThatFoundNothingComesBackAsEmptyOutput() throws Exception {
    repositoryWithOneCommit();

    assertEquals(
        "",
        new Git(directory.toFile())
            .output("ls-files", "--others", "--exclude-standard", "--", "*.java"),
        "an untracked Java file");
  }

  @Test
  void gitRunsWithTheEnvironmentTheInstanceWasGiven() throws Exception {
    repositoryWithOneCommit();
    Map<String, String> environment = new HashMap<>(System.getenv());
    environment.put("GIT_INDEX_FILE", directory.resolve("absent-index").toString());

    assertEquals(
        "seed.txt",
        new Git(directory.toFile(), environment).output("ls-files", "--others"),
        "untracked files, read through an index file that does not exist");
  }

  @Test
  void gitGetsTheEnvironmentOfThisProcessByDefault() throws Exception {
    repositoryWithOneCommit();
    String name = inheritedVariable();

    assertEquals(
        System.getenv(name), valueGitSees(new Git(directory.toFile()), name), "$" + name + " in git");
  }

  @Test
  void aVariableMissingFromTheGivenEnvironmentIsUnsetForGit() throws Exception {
    repositoryWithOneCommit();
    String name = inheritedVariable();
    Map<String, String> environment = new HashMap<>(System.getenv());
    environment.remove(name);

    assertNull(valueGitSees(new Git(directory.toFile(), environment), name), "$" + name + " in git");
  }

  @Test
  void aFailedCommandKeepsFailingForTheLifeOfTheInstance() throws Exception {
    repositoryWithOneCommit();
    Git git = new Git(directory.toFile());
    String[] resolveAbsent = {"rev-parse", "--verify", "--quiet", "absent^{commit}"};
    git.outputOrNull(resolveAbsent);

    run("branch", "absent");

    assertNull(git.outputOrNull(resolveAbsent), "the ref the branch now names");
  }

  /**
   * The lines of an untracked file are read from disk rather than from git, so only the diff cache
   * keeps a second call from seeing lines written after the first.
   */
  @Test
  void aDiffIsMeasuredOncePerBaseRef() throws Exception {
    repositoryWithOneCommit();
    Path added = directory.resolve("Added.java");
    Files.writeString(added, "class Added {}\n");
    Git git = new Git(directory.toFile());
    git.changedLines("master");

    Files.writeString(added, "class Added {\n}\n");

    assertEquals(
        Set.of(1),
        git.changedLines("master").lines().get("Added.java"),
        "changed lines of Added.java, measured again after a line was added to it");
    assertEquals(
        Set.of(1, 2),
        new Git(directory.toFile()).changedLines("master").lines().get("Added.java"),
        "changed lines of Added.java, measured by a new instance");
  }

  @Test
  void gitDiffOptsInTheEnvironmentDoesNotWidenTheChangedLines() throws Exception {
    repositoryWithOneCommit();
    Files.writeString(directory.resolve("Example.java"), "1\n2\n3\n4\n5\n6\n7\n");
    commit("example");
    Files.writeString(directory.resolve("Example.java"), "1\n2\n3\nFOUR\n5\n6\n7\n");
    Map<String, String> environment = new HashMap<>(System.getenv());
    environment.put("GIT_DIFF_OPTS", "-u3");

    assertEquals(
        Set.of(4),
        new Git(directory.toFile(), environment).changedLines("master").lines().get("Example.java"),
        "changed lines of Example.java with GIT_DIFF_OPTS=-u3");
  }

  @Test
  void aGitThatCannotStartFailsRatherThanReportingFailure() {
    Git git = new Git(directory.resolve("absent").toFile());

    CribroException e = assertThrows(CribroException.class, () -> git.outputOrNull("status"));
    assertTrue(
        e.getMessage().startsWith("cannot run git in " + directory.resolve("absent")),
        () -> "message: " + e.getMessage());
  }

  @Test
  void aDirectoryInsideARepositoryFindsTheRepositoryAboveIt() throws Exception {
    Files.createDirectory(directory.resolve(".git"));
    Path module = Files.createDirectories(directory.resolve("parent/module"));

    assertEquals(directory.toFile(), Git.findRepositoryRoot(module.toFile()), "root of parent/module");
  }

  @Test
  void theNearestRepositoryWinsOverOneFurtherUp() throws Exception {
    Files.createDirectory(directory.resolve(".git"));
    Path nested = Files.createDirectories(directory.resolve("nested"));
    // A linked worktree or a submodule marks its root with a .git file rather than a directory.
    Files.writeString(nested.resolve(".git"), "gitdir: elsewhere\n");
    Path module = Files.createDirectories(nested.resolve("module"));

    assertEquals(nested.toFile(), Git.findRepositoryRoot(module.toFile()), "root of nested/module");
  }

  @Test
  void aRelativeStartIsResolvedBeforeTheWalk() throws Exception {
    File relative = new File("");

    assertEquals(
        Git.findRepositoryRoot(relative.getAbsoluteFile()),
        Git.findRepositoryRoot(relative),
        "root of the working directory, given as an empty relative path");
  }

  private void repositoryWithOneCommit() throws Exception {
    repository.initWithOneCommit();
  }

  private void commit(String message) throws Exception {
    repository.commit(message);
  }

  /**
   * Returns a variable of this process that git and the shell it starts an alias in can run
   * without.
   */
  private static String inheritedVariable() {
    return System.getenv().keySet().stream()
        .filter(name -> !name.equalsIgnoreCase("PATH") && !name.equalsIgnoreCase("SYSTEMROOT"))
        .filter(name -> !name.toUpperCase(Locale.ROOT).startsWith("GIT_"))
        .sorted()
        .findFirst()
        .orElseThrow();
  }

  /** Returns the value of a variable in the environment git runs with, or null where it is unset. */
  private static String valueGitSees(Git git, String name) {
    String prefix = name + "=";
    return git.output("-c", "alias.printenv=!env", "printenv")
        .lines()
        .filter(line -> line.startsWith(prefix))
        .map(line -> line.substring(prefix.length()))
        .findFirst()
        .orElse(null);
  }

  /** Returns the commit HEAD names now, read outside the instance so no cache stands between. */
  private String head() throws Exception {
    return run("rev-parse", "HEAD").trim();
  }

  private String run(String... arguments) throws IOException, InterruptedException {
    return repository.run(arguments);
  }
}
