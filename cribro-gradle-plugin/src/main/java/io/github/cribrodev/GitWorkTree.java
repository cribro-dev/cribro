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
import org.gradle.api.Describable;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.ValueSource;
import org.gradle.api.provider.ValueSourceParameters;

/** Rechecks the Git work-tree selection when Gradle loads its cached task graph. */
public abstract class GitWorkTree implements ValueSource<Git.WorkTree, GitWorkTree.Parameters>, Describable {

  public interface Parameters extends ValueSourceParameters {
    Property<File> getBuildRoot();
  }

  /** Rechecks checkout metadata without running Git during Gradle configuration. */
  public abstract static class Metadata implements ValueSource<Boolean, Parameters> {
    @Override
    public Boolean obtain() {
      return Git.hasWorkTreeMetadata(getParameters().getBuildRoot().get());
    }
  }

  @Override
  public String getDisplayName() {
    return "Git work-tree selection";
  }

  @Override
  public Git.WorkTree obtain() {
    return Git.selectWorkTree(getParameters().getBuildRoot().get(), System.getenv());
  }
}
