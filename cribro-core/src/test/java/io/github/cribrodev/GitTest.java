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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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
  void aBuildInsideACheckoutKeepsItsCommandDirectoryAndUsesTheCheckoutRoot() throws Exception {
    initializeCheckout(directory);
    Path module = Files.createDirectories(directory.resolve("parent/module"));

    Git.WorkTree workTree = Git.selectWorkTree(module.toFile(), workTreeEnvironment(Map.of()));

    assertNotNull(workTree, () -> "work tree for " + module);
    assertAll(
        () -> assertEquals(module.toFile(), workTree.commandDirectory(), "Git command directory"),
        () -> assertEquals(directory.toRealPath().toFile(), workTree.root().getCanonicalFile(), "work-tree root"));
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void aBuildReachedThroughAnExternalSymlinkUsesTheRealCheckout() throws Exception {
    Path checkout = Files.createDirectory(directory.resolve("checkout"));
    initializeCheckout(checkout);
    Path module = Files.createDirectories(checkout.resolve("parent/module"));
    Path alias = Files.createSymbolicLink(directory.resolve("alias"), module);

    Git.WorkTree workTree = Git.selectWorkTree(alias.toFile(), workTreeEnvironment(Map.of()));

    assertNotNull(workTree, () -> "work tree for " + alias);
    assertAll(
        () -> assertEquals(alias.toFile(), workTree.commandDirectory(), "Git command directory"),
        () -> assertEquals(checkout.toRealPath(), workTree.root().toPath().toRealPath(),
            "work-tree root"),
        () -> assertTrue(Git.hasWorkTreeMetadata(alias.toFile()), "metadata via " + alias));
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void discoveryTimeoutCarriesTheGitErrorIntoTheExplicitDiff() throws Exception {
    initializeCheckout(directory);
    Path fifo = directory.resolve("git-config-fifo");
    assertEquals(0, new ProcessBuilder("mkfifo", fifo.toString()).start().waitFor(),
        "mkfifo " + fifo);
    Map<String, String> environment =
        workTreeEnvironment(Map.of("GIT_CONFIG_GLOBAL", fifo.toString()));

    Git.WorkTree workTree = assertTimeoutPreemptively(
        Duration.ofSeconds(15), () -> Git.selectWorkTree(directory.toFile(), environment));
    assertNotNull(workTree, () -> "work tree for " + directory);
    Git git = new Git(workTree, environment);

    assertNull(git.changedLines(null), "automatic diff after discovery timeout");
    CribroException failure = assertThrows(CribroException.class, () -> git.changedLines("HEAD"));
    assertTrue(failure.getMessage().contains("timed out"), failure::getMessage);
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void aWorkTreePathCanEndInASpace() throws Exception {
    Path checkout = Files.createDirectory(directory.resolve("checkout "));
    initializeCheckout(checkout);
    Path module = Files.createDirectory(checkout.resolve("module"));

    Git.WorkTree workTree = Git.selectWorkTree(module.toFile(), workTreeEnvironment(Map.of()));

    assertNotNull(workTree, () -> "work tree for " + module);
    assertEquals(checkout.toRealPath().toFile(), workTree.root().getCanonicalFile(), "work-tree root");
  }

  @Test
  void anArchiveSkipsDiscoveryWithoutStartingGit() throws Exception {
    Path trace = directory.resolve("git-trace");
    Map<String, String> environment = workTreeEnvironment(Map.of("GIT_TRACE", trace.toString()));

    assertNull(Git.selectWorkTree(directory.toFile(), environment), "discovery in an archive");
    assertTrue(Files.notExists(trace), () -> "Git invocation trace " + trace);
  }

  @Test
  void aDotGitFileCanSelectAUsableLinkedWorktree() throws Exception {
    Path main = Files.createDirectory(directory.resolve("main"));
    Git fixture = initializeCheckout(main);
    Path linked = directory.resolve("linked");
    fixture.output("worktree", "add", "-b", "linked", linked.toString());
    Path module = Files.createDirectory(linked.resolve("module"));

    Git.WorkTree workTree = Git.selectWorkTree(module.toFile(), workTreeEnvironment(Map.of()));

    assertNotNull(workTree, () -> "work tree for " + module);
    assertEquals(linked.toRealPath().toFile(), workTree.root().getCanonicalFile(), "linked work-tree root");
  }

  @Test
  void aDotGitFileThatPointsToMissingMetadataSelectsNoWorkTree() throws Exception {
    Files.writeString(directory.resolve(".git"), "gitdir: absent\n");

    assertNull(
        workTreeCommandDirectory(directory.toFile(), workTreeEnvironment(Map.of())),
        ".git pointing to missing metadata");
  }

  @Test
  void aDotGitDirectoryConfiguredAsBareDoesNotMakeItsParentAWorkTree() throws Exception {
    Git fixture = initializeCheckout(directory);
    fixture.output("config", "core.bare", "true");

    assertNull(
        workTreeCommandDirectory(directory.toFile(), workTreeEnvironment(Map.of())),
        ".git directory with core.bare=true");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aCheckoutGitRefusesToReadKeepsTheNormalCoveragePath(boolean linked) throws Exception {
    Path checkout = directory;
    if (linked) {
      Path main = Files.createDirectory(directory.resolve("main"));
      Git fixture = initializeCheckout(main);
      checkout = directory.resolve("linked");
      fixture.output("worktree", "add", "-b", "linked", checkout.toString());
    } else {
      initializeCheckout(checkout);
    }
    Path module = Files.createDirectory(checkout.resolve("module"));
    Map<String, String> environment =
        workTreeEnvironment(Map.of("GIT_TEST_ASSUME_DIFFERENT_OWNER", "1", "LC_ALL", "C"));

    CribroException failure =
        assertThrows(
            CribroException.class,
            () ->
                new Git(module.toFile(), environment)
                    .output("rev-parse", "--show-prefix", "--is-inside-work-tree"));
    assertTrue(failure.getMessage().contains("dubious ownership"), failure::getMessage);
    assertEquals(
        module.toFile(),
        workTreeCommandDirectory(module.toFile(), environment),
        "command directory whose Git probe refuses ownership");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "not a Git ref", "ref: HEAD", "439ab4"})
  void malformedHeadIsNotPlausibleMetadata(String head) throws Exception {
    initializeCheckout(directory);
    Path metadata = directory.resolve(".git");
    Files.writeString(metadata.resolve("HEAD"), head);

    assertNull(
        workTreeCommandDirectory(directory.toFile(), workTreeEnvironment(Map.of())),
        "unusable HEAD through .git");
    assertFalse(Git.hasWorkTreeMetadata(directory.toFile()), "metadata with malformed HEAD");
  }

  @ParameterizedTest
  @ValueSource(strings = {"objects", "refs"})
  void aFailedProbeKeepsOnlyCompleteMetadata(String missing) throws Exception {
    initializeCheckout(directory);
    Path metadata = directory.resolve(".git");
    Map<String, String> environment =
        workTreeEnvironment(Map.of("GIT_TEST_ASSUME_DIFFERENT_OWNER", "1", "LC_ALL", "C"));
    assertNotNull(workTreeCommandDirectory(directory.toFile(), environment), "complete metadata");

    Files.move(metadata.resolve(missing), directory.resolve(missing));

    assertNull(
        workTreeCommandDirectory(directory.toFile(), environment),
        () -> "metadata without " + missing + " after the failed probe");
  }

  @ParameterizedTest
  @ValueSource(strings = {"ref:refs/heads/main", "ref:\trefs/heads/main", "detached"})
  void recognizedHeadFormsKeepTheDiagnosticForARefusedCheckout(String headForm) throws Exception {
    Git fixture = initializeCheckout(directory);
    String head = headForm.equals("detached") ? fixture.output("rev-parse", "HEAD") : headForm;
    Files.writeString(directory.resolve(".git/HEAD"), head + "\n");
    Map<String, String> environment =
        workTreeEnvironment(Map.of("GIT_TEST_ASSUME_DIFFERENT_OWNER", "1", "LC_ALL", "C"));

    CribroException refusal =
        assertThrows(
            CribroException.class,
            () -> new Git(directory.toFile(), environment).output("rev-parse", "--is-inside-work-tree"));

    assertAll(
        () -> assertTrue(refusal.getMessage().contains("dubious ownership"), refusal::getMessage),
        () ->
            assertEquals(
                directory.toFile(),
                workTreeCommandDirectory(directory.toFile(), environment),
                "checkout with recognized HEAD whose Git probe refuses ownership"));
  }

  @Test
  void changedLinesReportsAGitRefusalOnlyForAnExplicitBase() throws Exception {
    initializeCheckout(directory);
    Git git =
        new Git(
            directory.toFile(),
            workTreeEnvironment(Map.of("GIT_TEST_ASSUME_DIFFERENT_OWNER", "1", "LC_ALL", "C")));

    assertNull(git.changedLines(null), "automatic base when Git refuses ownership");
    CribroException failure = assertThrows(CribroException.class, () -> git.changedLines("HEAD"));
    assertTrue(failure.getMessage().contains("dubious ownership"), failure::getMessage);
  }

  @Test
  void aBareRepositoryInsideACheckoutDoesNotInheritTheOuterWorkTree() throws Exception {
    initializeCheckout(directory);
    Path nested = Files.createDirectory(directory.resolve("nested"));
    new Git(nested.toFile(), workTreeEnvironment(Map.of())).output("init", "--bare");

    assertNull(
        workTreeCommandDirectory(nested.toFile(), workTreeEnvironment(Map.of())),
        "bare repository inside a regular checkout");
    assertFalse(Git.hasWorkTreeMetadata(nested.toFile()), "bare repository under a checkout");
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aConfiguredAncestorWorkTreeKeepsUsingTheNestedRepository(boolean ancestorHasRepository)
      throws Exception {
    if (ancestorHasRepository) {
      initializeCheckout(directory);
    }
    Path nested = Files.createDirectory(directory.resolve("nested"));
    Git fixture = initializeCheckout(nested);
    String gitDir = fixture.output("rev-parse", "--absolute-git-dir");
    fixture.output("config", "core.worktree", "../..");
    Map<String, String> environment = workTreeEnvironment(Map.of());

    File commandDirectory = workTreeCommandDirectory(nested.toFile(), environment);

    assertAll(
        () -> assertEquals(nested.toFile(), commandDirectory, "command directory for " + gitDir),
        () ->
            assertEquals(
                gitDir,
                new Git(commandDirectory, environment).outputOrNull("rev-parse", "--absolute-git-dir"),
                "repository reached from " + commandDirectory));
  }

  @Test
  void anEmptyDotGitDirectoryDoesNotHideTheEnclosingWorkTree() throws Exception {
    Git fixture = initializeCheckout(directory);
    Path module = Files.createDirectory(directory.resolve("module"));
    Files.createDirectory(module.resolve(".git"));
    Map<String, String> environment = workTreeEnvironment(Map.of());

    Git.WorkTree workTree = Git.selectWorkTree(module.toFile(), environment);

    assertNotNull(workTree, () -> "work tree for " + module);

    assertAll(
        () ->
            assertEquals(
                directory.toRealPath().toFile(),
                workTree.root().getCanonicalFile(),
                "work tree for " + module + " with an empty .git directory"),
        () ->
            assertEquals(
                fixture.output("rev-parse", "--absolute-git-dir"),
                new Git(workTree, environment).outputOrNull("rev-parse", "--absolute-git-dir"),
                "repository reached from " + workTree.commandDirectory()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"junk", "gitdir: "})
  void aMalformedGitFileDoesNotRedirectFailedDiscoveryToTheEnclosingCheckout(String marker)
      throws Exception {
    initializeCheckout(directory);
    Path module = Files.createDirectory(directory.resolve("module"));
    Files.writeString(module.resolve(".git"), marker + "\n");
    Map<String, String> environment = workTreeEnvironment(Map.of("LC_ALL", "C"));

    Git.WorkTree selection = Git.selectWorkTree(module.toFile(), environment);
    assertNotNull(selection, "selection should retain the diagnostic for a plausible checkout");
    Git git = new Git(selection, environment);

    assertAll(
        () -> assertEquals(module.toFile(), selection.commandDirectory(), "failed command directory"),
        () -> assertNull(git.changedLines(null), "automatic diff after failed discovery"),
        () -> {
          CribroException failure = assertThrows(CribroException.class, () -> git.changedLines("HEAD"));
          assertTrue(failure.getMessage().contains("gitfile"), failure::getMessage);
        });
  }

  private static File workTreeCommandDirectory(File directory, Map<String, String> environment) {
    Git.WorkTree tree = Git.selectWorkTree(directory, environment);
    return tree == null ? null : tree.commandDirectory();
  }

  private Git initializeCheckout(Path root) throws IOException {
    Git fixture = new Git(root.toFile(), workTreeEnvironment(Map.of()));
    fixture.output("init", "--initial-branch=main");
    Files.writeString(root.resolve("seed.txt"), "seed\n");
    fixture.output("add", "seed.txt");
    fixture.output(
        "-c",
        "user.name=Test",
        "-c",
        "user.email=test@example.com",
        "-c",
        "maintenance.auto=false",
        "commit",
        "-m",
        "seed");
    return fixture;
  }

  private Map<String, String> workTreeEnvironment(Map<String, String> overrides) {
    Map<String, String> environment = new HashMap<>(System.getenv());
    environment.keySet().removeIf(name -> name.regionMatches(true, 0, "GIT_", 0, 4));
    String noConfig = directory.resolve("no-git-config").toString();
    environment.put("GIT_CONFIG_GLOBAL", noConfig);
    environment.put("GIT_CONFIG_SYSTEM", noConfig);
    environment.putAll(overrides);
    return environment;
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
