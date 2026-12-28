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

import java.util.HashMap;
import java.util.Map;

/** Builds child-process environments with CI variables controlled rather than inherited from the runner. */
final class TestEnvironment {

  private TestEnvironment() {}

  /** Returns the current environment with every variable in {@link CiEnvironment#VARIABLES} removed. */
  static Map<String, String> withoutCi() {
    Map<String, String> environment = new HashMap<>(System.getenv());
    environment
        .keySet()
        .removeIf(
            key -> CiEnvironment.VARIABLES.stream().anyMatch(variable -> variable.equalsIgnoreCase(key)));
    return environment;
  }

  /** Returns {@link #withoutCi()} with {@code overrides} applied. */
  static Map<String, String> with(Map<String, String> overrides) {
    Map<String, String> environment = withoutCi();
    environment.putAll(overrides);
    return environment;
  }
}
