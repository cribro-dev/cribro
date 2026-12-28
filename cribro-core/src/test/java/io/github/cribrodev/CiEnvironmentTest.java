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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** CI detection treats any recognized variable as active unless empty, {@code false}, or {@code 0}. */
class CiEnvironmentTest {

  @Test
  void anEmptyEnvironmentIsNotCi() {
    assertFalse(CiEnvironment.isCi(name -> null), "empty environment");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "   ", "false", "FALSE", "False", " false ", "0", " 0 "})
  void inactiveValuesOfCiAreNotCi(String value) {
    Map<String, String> environment = Map.of("CI", value);

    assertFalse(CiEnvironment.isCi(environment::get), () -> "CI=" + value);
  }

  @ParameterizedTest
  @ValueSource(strings = {"true", "TRUE", "1", "yes", " true ", "github"})
  void activeValuesOfCiAreCi(String value) {
    Map<String, String> environment = Map.of("CI", value);

    assertTrue(CiEnvironment.isCi(environment::get), () -> "CI=" + value);
  }

  @ParameterizedTest
  @MethodSource("variables")
  void eachRecognizedVariableMarksTheEnvironmentAsCiWhenSet(String variable) {
    Map<String, String> environment = Map.of(variable, "true");

    assertTrue(CiEnvironment.isCi(environment::get), () -> variable + "=true");
  }

  @ParameterizedTest
  @MethodSource("variables")
  void eachRecognizedVariableIsIgnoredWhenFalseOrZeroOrEmpty(String variable) {
    for (String value : new String[] {"", "false", "0"}) {
      Map<String, String> environment = Map.of(variable, value);

      assertFalse(CiEnvironment.isCi(environment::get), () -> variable + "=" + value);
    }
  }

  @Test
  void aProviderVariableStillDetectsCiWhenCiIsFalse() {
    Map<String, String> environment = Map.of("CI", "false", "JENKINS_URL", "https://ci.example/");

    assertTrue(CiEnvironment.isCi(environment::get), "CI=false with JENKINS_URL set");
  }

  private static Stream<String> variables() {
    return CiEnvironment.VARIABLES.stream();
  }
}
