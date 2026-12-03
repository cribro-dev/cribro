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
import java.util.concurrent.atomic.AtomicBoolean;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;

/**
 * Holds the {@link Git} every project of a build shares.
 *
 * <p>Every module of a build asks the same questions of the same repository: which ref the diff is
 * taken against, which lines it changed, which files are untracked. A build service is the one
 * object a build has that outlives a task and is shared across projects, so the answers {@link
 * Git} keeps last for the build.
 */
public abstract class GitService implements BuildService<GitService.Parameters> {

  /** The work tree and Git command directory shared by the build. */
  public interface Parameters extends BuildServiceParameters {
    DirectoryProperty getRepositoryRoot();

    Property<Git.WorkTree> getWorkTree();

    /**
     * Whether the service provides Git for {@link #getRepositoryRoot()}. Defaults to true.
     */
    Property<Boolean> getInWorkTree();
  }

  private final AtomicBoolean skipReported = new AtomicBoolean();

  private Git git;

  /**
   * Returns the shared Git instance for the configured directory, or null when
   * {@link Parameters#getInWorkTree()} is false. An unset parameter counts as true.
   */
  public synchronized Git git() {
    if (!getParameters().getInWorkTree().getOrElse(true)) {
      return null;
    }
    if (git == null) {
      File root = directory();
      git = new Git(getParameters().getWorkTree().getOrElse(new Git.WorkTree(root, root)));
    }
    return git;
  }

  /** Returns the directory configured in {@link Parameters#getRepositoryRoot()}. */
  public File directory() {
    return getParameters().getRepositoryRoot().get().getAsFile();
  }

  /**
   * Returns true on the first call of the build and false on every later one, so that the tasks of
   * every project print that the build lies in no work tree once.
   */
  public boolean firstToReportSkip() {
    return skipReported.compareAndSet(false, true);
  }
}
