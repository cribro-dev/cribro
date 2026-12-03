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
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.gradle.api.Project;
import org.gradle.testfixtures.ProjectBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The changed-lines file names the base ref it was measured against in its header, which the
 * pitestDiff report prints, and the lines changed under the module's source root, each file under
 * the package it declares.
 *
 * <p>The task runs in a synthetic Gradle project against a repository built here, with the system
 * and global git configuration switched off.
 */
class ChangedLinesTaskRunTest {

  @TempDir Path directory;

  private Path write(String baseRef) throws IOException {
    return write(baseRef, null);
  }

  /** Runs the task, with the in-work-tree parameter of the service left unset where it is null. */
  private Path write(String baseRef, Boolean inWorkTree) throws IOException {
    Project project = ProjectBuilder.builder().withProjectDir(directory.toFile()).build();
    ChangedLinesTask task =
        project.getTasks().register("changedLines", ChangedLinesTask.class).get();
    task.getGit()
        .set(
            project
                .getGradle()
                .getSharedServices()
                .registerIfAbsent(
                    "git",
                    GitService.class,
                    service -> {
                      service.getParameters().getRepositoryRoot().set(directory.toFile());
                      service.getParameters().getInWorkTree().set(inWorkTree);
                    }));
    task.getSourceRoots().set(List.of("src/main/java"));
    task.getBaseRef().set(baseRef);
    Path output = directory.resolve("build/diff/changed-lines.txt");
    task.getOutputFile().set(output.toFile());
    task.write();
    return output;
  }

  @Test
  void theFileNamesTheBaseAndTheLinesChangedSinceIt() throws Exception {
    run("init", "--initial-branch=master", ".");
    Path source = directory.resolve("src/main/java/com/x/A.java");
    Files.createDirectories(source.getParent());
    Files.writeString(source, "package com.x;\na2\na3\n");
    run("add", "-A");
    run("-c", "user.email=t@example.com", "-c", "user.name=T", "commit", "-m", "seed");
    String head = revParse();
    Files.writeString(source, "package com.x;\nchanged\na3\n");

    Path file = write("HEAD");

    assertEquals(
        "against HEAD (" + head.substring(0, 9) + ")", ChangedLinesFile.readHeader(file));
    assertEquals(
        Map.of("com/x/A.java", new TreeSet<>(List.of(2))), ChangedLinesFile.read(file));
  }

  @Test
  void aFileIsKeyedByThePackageItDeclaresAndRecordedAtItsPath() throws Exception {
    repositoryWithAnEmptyCommit();
    Path source = directory.resolve("src/main/java/A.java");
    Files.createDirectories(source.getParent());
    Files.writeString(source, "package com.x;\nclass A {}\n");

    Path file = write("HEAD");

    assertEquals(Map.of("com/x/A.java", "src/main/java/A.java"), ChangedLinesFile.readPaths(file));
  }

  @Test
  void aRepositoryWithNoBaseLeavesAFileWithNoLines() throws Exception {
    repositoryWithAnEmptyCommit();
    Path source = directory.resolve("src/main/java/A.java");
    Files.createDirectories(source.getParent());
    Files.writeString(source, "class A {}\n");

    Path file = write(null);

    assertAll(
        () -> assertEquals("no base ref resolved", ChangedLinesFile.readHeader(file)),
        () -> assertEquals(Map.of(), ChangedLinesFile.read(file)));
  }

  /** pitestDiff skips a module whose file lists no line, so this run mutates nothing. */
  @Test
  void aBuildOutsideAWorkTreeLeavesAFileWithNoLines() throws Exception {
    Path source = directory.resolve("src/main/java/A.java");
    Files.createDirectories(source.getParent());
    Files.writeString(source, "class A {}\n");

    Path file = write(null, false);

    assertAll(
        () -> assertEquals("not in a git work tree", ChangedLinesFile.readHeader(file)),
        () -> assertEquals(Map.of(), ChangedLinesFile.read(file)));
  }

  private void repositoryWithAnEmptyCommit() throws IOException, InterruptedException {
    run("init", "--initial-branch=master", ".");
    run("-c", "user.email=t@example.com", "-c", "user.name=T", "commit", "--allow-empty", "-m", "seed");
  }

  private String revParse() throws Exception {
    Process process =
        new ProcessBuilder("git", "rev-parse", "HEAD").directory(directory.toFile()).start();
    String output = new String(process.getInputStream().readAllBytes(), UTF_8).trim();
    assertEquals(0, process.waitFor(), "git rev-parse HEAD");
    return output;
  }

  private void run(String... arguments) throws IOException, InterruptedException {
    List<String> command = new ArrayList<>(List.of("git"));
    command.addAll(List.of(arguments));
    ProcessBuilder builder =
        new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
    String noConfig = directory.resolve("no-git-config").toString();
    builder.environment().put("GIT_CONFIG_GLOBAL", noConfig);
    builder.environment().put("GIT_CONFIG_SYSTEM", noConfig);
    builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
    // git commit starts a detached git maintenance run --auto, which can still be writing under
    // .git after the commit exits, and JUnit then fails to delete the temporary directory.
    builder.environment().put("GIT_CONFIG_COUNT", "1");
    builder.environment().put("GIT_CONFIG_KEY_0", "maintenance.auto");
    builder.environment().put("GIT_CONFIG_VALUE_0", "false");
    Process process = builder.start();
    String output;
    try (InputStream stream = process.getInputStream()) {
      output = new String(stream.readAllBytes(), UTF_8);
    }
    assertEquals(0, process.waitFor(), () -> String.join(" ", command) + ": " + output);
  }
}
