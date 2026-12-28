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
package io.github.cribrodev.maven;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Properties;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.project.MavenProject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Diff coverage defaults to enabled locally and disabled on CI, read from the session's {@code
 * env.*} system properties when Maven populates them; an explicit {@code cribro.diffCoverageEnabled}
 * property wins over the environment.
 */
class CribroPropertiesTest {

  private static MavenSession session(Map<String, String> env, Map<String, String> userProperties) {
    DefaultMavenExecutionRequest request = new DefaultMavenExecutionRequest();
    Properties system = new Properties();
    // Maven populates env.* with every environment variable; include one unrelated entry so a test
    // with no CI variable still exercises the session's env.* lookup rather than System.getenv.
    system.setProperty("env.PATH", "/usr/bin");
    env.forEach((name, value) -> system.setProperty("env." + name, value));
    request.setSystemProperties(system);
    Properties user = new Properties();
    user.putAll(userProperties);
    request.setUserProperties(user);
    return new MavenSession(null, null, request, new DefaultMavenExecutionResult());
  }

  @Test
  void diffCoverageIsEnabledByDefaultWhenNoCiVariableIsSet() {
    MavenSession session = session(Map.of(), Map.of());

    assertTrue(CribroProperties.diffCoverageEnabled(session, new MavenProject()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "false", "FALSE", "0"})
  void inactiveCiValuesKeepDiffCoverageEnabledByDefault(String value) {
    MavenSession session = session(Map.of("CI", value), Map.of());

    assertTrue(
        CribroProperties.diffCoverageEnabled(session, new MavenProject()), () -> "CI=" + value);
  }

  @Test
  void ciDisablesDiffCoverageByDefault() {
    MavenSession session = session(Map.of("CI", "true"), Map.of());

    assertFalse(CribroProperties.diffCoverageEnabled(session, new MavenProject()));
  }

  @Test
  void aProviderVariableDisablesDiffCoverageByDefault() {
    MavenSession session = session(Map.of("JENKINS_URL", "https://ci.example/"), Map.of());

    assertFalse(CribroProperties.diffCoverageEnabled(session, new MavenProject()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"true", ""})
  void explicitDiffCoverageEnabledOnTheCommandLineOverridesCi(String value) {
    MavenSession session = session(Map.of("CI", "true"), Map.of("cribro.diffCoverageEnabled", value));

    assertTrue(
        CribroProperties.diffCoverageEnabled(session, new MavenProject()),
        () -> "-Dcribro.diffCoverageEnabled=" + value);
  }

  @Test
  void explicitDiffCoverageEnabledInThePomOverridesCi() {
    MavenSession session = session(Map.of("CI", "true"), Map.of());
    MavenProject project = new MavenProject();
    project.getProperties().setProperty("cribro.diffCoverageEnabled", "true");

    assertTrue(CribroProperties.diffCoverageEnabled(session, project));
  }

  @Test
  void explicitDiffCoverageDisabledOnTheCommandLineOverridesLocalDefault() {
    MavenSession session = session(Map.of(), Map.of("cribro.diffCoverageEnabled", "false"));

    assertFalse(CribroProperties.diffCoverageEnabled(session, new MavenProject()));
  }

  @Test
  void diffBaseAloneDoesNotEnableDiffCoverageOnCi() {
    MavenSession session = session(Map.of("CI", "true"), Map.of("cribro.diffBase", "origin/main"));
    MavenProject project = new MavenProject();
    project.getProperties().setProperty("cribro.diffBase", "base");

    assertFalse(CribroProperties.diffCoverageEnabled(session, project));
  }
}
