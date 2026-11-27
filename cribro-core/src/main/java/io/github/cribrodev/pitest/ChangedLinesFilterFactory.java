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
package io.github.cribrodev.pitest;

import io.github.cribrodev.ChangedLinesFile;
import io.github.cribrodev.SourceLines;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.NavigableSet;
import org.pitest.mutationtest.build.InterceptorParameters;
import org.pitest.mutationtest.build.MutationInterceptor;
import org.pitest.mutationtest.build.MutationInterceptorFactory;
import org.pitest.plugin.Feature;

/**
 * Creates a {@link ChangedLinesFilter} over the {@link ChangedLinesFile} that the system property
 * {@value #PROPERTY} names, reading the changed files under the repository that {@value
 * #REPOSITORY} names.
 *
 * <p>PIT finds this factory through {@link java.util.ServiceLoader} on its own classpath. Whatever
 * puts the factory there also sets both properties, as the Gradle {@code pitestDiff} task and the
 * Maven goal {@code cribro:pitest-diff} do. The feature is on by default so that the caller need
 * not also pass {@code --features}, and either property missing fails the run rather than letting
 * it mutate every line of the target classes. The filter writes the changed lines with bytecode to
 * PIT's report directory.
 */
public final class ChangedLinesFilterFactory implements MutationInterceptorFactory {

  private static final String PROPERTY = ChangedLinesFile.PITEST_PROPERTY;

  private static final String REPOSITORY = ChangedLinesFile.REPOSITORY_PROPERTY;

  @Override
  public String description() {
    return "Keeps only the mutants on lines the branch changed";
  }

  @Override
  public Feature provides() {
    return Feature.named("DIFF_QUALITY_CHANGED_LINES")
        .withOnByDefault(true)
        .withDescription(description() + ", as listed in the file -D" + PROPERTY + " names");
  }

  @Override
  public MutationInterceptor createInterceptor(InterceptorParameters params) {
    String file = System.getProperty(PROPERTY);
    if (file == null) {
      throw new IllegalStateException(
          "System property " + PROPERTY + " is not set; it must name the changed-lines file");
    }
    String repository = System.getProperty(REPOSITORY);
    if (repository == null) {
      throw new IllegalStateException(
          "System property "
              + REPOSITORY
              + " is not set; it must name the repository the changed-lines file's paths are"
              + " relative to");
    }
    Map<String, NavigableSet<Integer>> lines;
    Map<String, String> paths;
    try {
      lines = ChangedLinesFile.read(Path.of(file));
      paths = ChangedLinesFile.readPaths(Path.of(file));
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read the changed-lines file " + file, e);
    }
    return new ChangedLinesFilter(
        lines,
        paths,
        SourceLines.under(new File(repository)),
        Path.of(params.data().getReportDir()).resolve(ChangedLinesFile.WITH_BYTECODE));
  }
}
