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

import java.util.List;
import java.util.function.Function;

/**
 * Reports whether the build is running on CI, from standard CI environment variables.
 *
 * <p>A variable counts as active when its trimmed value is non-empty and neither {@code false}
 * (ignoring case) nor {@code 0}. Both the Gradle plugin and the Maven extension check {@link
 * #VARIABLES} through this class so their defaults match.
 */
public final class CiEnvironment {

  /**
   * Environment variables that CI runners set.
   *
   * <p>{@code CI} covers most runners; the remaining variables cover runners that do not set {@code
   * CI} by default (such as Jenkins, Azure Pipelines, and TeamCity) and common providers whose own
   * variable may be set on its own.
   */
  public static final List<String> VARIABLES =
      List.of(
          "CI",
          "GITHUB_ACTIONS",
          "GITLAB_CI",
          "JENKINS_URL",
          "TF_BUILD",
          "CIRCLECI",
          "BUILDKITE",
          "TEAMCITY_VERSION",
          "BITBUCKET_BUILD_NUMBER");

  private CiEnvironment() {}

  /**
   * Returns whether any variable in {@link #VARIABLES} is active in {@code lookup}.
   *
   * @param lookup returns the value of an environment variable, or {@code null} when unset
   */
  public static boolean isCi(Function<String, String> lookup) {
    for (String variable : VARIABLES) {
      if (isActive(lookup.apply(variable))) {
        return true;
      }
    }
    return false;
  }

  private static boolean isActive(String value) {
    if (value == null) {
      return false;
    }
    String trimmed = value.trim();
    return !trimmed.isEmpty() && !trimmed.equalsIgnoreCase("false") && !trimmed.equals("0");
  }
}
