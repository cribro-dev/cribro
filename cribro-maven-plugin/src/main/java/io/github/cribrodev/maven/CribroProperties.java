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

import io.github.cribrodev.CiEnvironment;
import java.util.Properties;
import java.util.function.Function;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.project.MavenProject;

/**
 * Reads the {@code cribro.*} properties, which a user passes with {@code -D} or a project sets in
 * its {@code <properties>} or {@code .mvn/maven.config}.
 *
 * <p>The command line wins over the project, as it does for Maven's own properties.
 */
final class CribroProperties {

  private CribroProperties() {}

  /** Returns the property, or null where neither the command line nor the project sets it. */
  static String get(MavenSession session, MavenProject project, String name) {
    String value = session.getUserProperties().getProperty(name);
    if (value == null && project != null) {
      value = project.getProperties().getProperty(name);
    }
    return value;
  }

  static int intValue(MavenSession session, MavenProject project, String name, int defaultValue) {
    String value = get(session, project, name);
    if (value == null) {
      return defaultValue;
    }
    try {
      return Integer.parseInt(value.trim());
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException(name + " must be an integer, got " + value, e);
    }
  }

  /** A flag passed with no value, as in {@code -Dcribro.pitestShowAll}, reads as true. */
  static boolean flag(MavenSession session, MavenProject project, String name, boolean defaultValue) {
    String value = get(session, project, name);
    if (value == null) {
      return defaultValue;
    }
    return value.isEmpty() || Boolean.parseBoolean(value);
  }

  /**
   * Returns whether diff coverage is enabled for {@code project}: the explicit {@code
   * cribro.diffCoverageEnabled} property when set, otherwise {@code false} on CI and {@code true}
   * locally.
   */
  static boolean diffCoverageEnabled(MavenSession session, MavenProject project) {
    String value = get(session, project, "cribro.diffCoverageEnabled");
    if (value != null) {
      return value.isEmpty() || Boolean.parseBoolean(value);
    }
    return !isCi(session);
  }

  static boolean isCi(MavenSession session) {
    return CiEnvironment.isCi(environment(session));
  }

  /**
   * Returns a lookup for the session's environment variables: Maven's {@code env.*} system
   * properties where the session carries them (which {@code mvn} and {@code mvnd} populate per
   * session), and {@link System#getenv(String)} otherwise.
   */
  static Function<String, String> environment(MavenSession session) {
    Properties system = session != null ? session.getSystemProperties() : null;
    if (system != null) {
      for (String key : system.stringPropertyNames()) {
        if (key.startsWith("env.")) {
          return name -> system.getProperty("env." + name);
        }
      }
    }
    return System::getenv;
  }
}
