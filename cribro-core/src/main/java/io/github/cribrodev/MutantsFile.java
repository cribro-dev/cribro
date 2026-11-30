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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Writes and reads the mutants of one PIT run as a text file, one mutant per line.
 *
 * <p>A line holds tab-separated fields: the status PIT gave the mutant, the mutated class, the
 * method, its descriptor, the source file the class records, the line number, the mutator, the
 * index of the first instruction the mutant changes, the description, and then the tests PIT
 * recorded as covering the mutant, one per field. A tab or a line break inside a field is written
 * as a space.
 *
 * <p>The PIT listener in {@code io.github.cribrodev.pitest} writes the file inside the PIT
 * process and the build reads it, so this class depends on nothing but the JDK.
 */
public final class MutantsFile {

  /** The name of the file in PIT's report directory. */
  public static final String NAME = "mutants.tsv";

  /**
   * The {@code --outputFormats} name that makes PIT write the file.
   *
   * <p>It is declared here rather than beside the listener because the build reads it too, and the
   * build cannot load a class that implements a PIT interface.
   */
  public static final String LISTENER_FORMAT = "DIFF_QUALITY_MUTANTS";

  /** One mutant as the file holds it. */
  public static final class Mutant {
    private final String status;
    private final String mutatedClass;
    private final String method;
    private final String methodDescriptor;
    private final String sourceFile;
    private final int lineNumber;
    private final String mutator;
    private final int firstIndex;
    private final String description;
    private final List<String> tests;

    public Mutant(
        String status,
        String mutatedClass,
        String method,
        String methodDescriptor,
        String sourceFile,
        int lineNumber,
        String mutator,
        int firstIndex,
        String description,
        List<String> tests) {
      this.status = status;
      this.mutatedClass = mutatedClass;
      this.method = method;
      this.methodDescriptor = methodDescriptor;
      this.sourceFile = sourceFile;
      this.lineNumber = lineNumber;
      this.mutator = mutator;
      this.firstIndex = firstIndex;
      this.description = description;
      this.tests = tests;
    }

    /** Returns the PIT status name, such as {@code SURVIVED} or {@code NO_COVERAGE}. */
    public String status() {
      return status;
    }

    /** Returns the binary name of the mutated class, such as {@code com.x.A$Inner}. */
    public String mutatedClass() {
      return mutatedClass;
    }

    public String method() {
      return method;
    }

    /** Returns the descriptor of the method, such as {@code (I)Z}. */
    public String methodDescriptor() {
      return methodDescriptor;
    }

    public String sourceFile() {
      return sourceFile;
    }

    public int lineNumber() {
      return lineNumber;
    }

    /**
     * Returns the mutator as PIT names it, such as {@code
     * org.pitest.mutationtest.engine.gregor.mutators.RemoveConditionalMutator_EQUAL_ELSE}.
     */
    public String mutator() {
      return mutator;
    }

    /**
     * Returns the index of the first instruction the mutant changes, counted from the start of its
     * method; of two mutants a mutator makes on one line, the one with the lower index comes first
     * in the method's bytecode.
     */
    public int firstIndex() {
      return firstIndex;
    }

    public String description() {
      return description;
    }

    /** Returns the tests PIT recorded as covering the mutant, as PIT names them. */
    public List<String> tests() {
      return tests;
    }
  }

  /** The fields every line holds before the tests. */
  private static final int FIXED_FIELDS = 9;

  private MutantsFile() {}

  /** Returns the line the file holds for one mutant, without the line break. */
  public static String line(Mutant mutant) {
    List<String> fields = new ArrayList<>();
    fields.add(mutant.status());
    fields.add(mutant.mutatedClass());
    fields.add(mutant.method());
    fields.add(mutant.methodDescriptor());
    fields.add(mutant.sourceFile());
    fields.add(Integer.toString(mutant.lineNumber()));
    fields.add(mutant.mutator());
    fields.add(Integer.toString(mutant.firstIndex()));
    fields.add(mutant.description());
    fields.addAll(mutant.tests());
    List<String> cleaned = new ArrayList<>();
    for (String field : fields) {
      cleaned.add(field.replace('\t', ' ').replace('\n', ' ').replace('\r', ' '));
    }
    return String.join("\t", cleaned);
  }

  /** Returns the mutants the file holds, in the order PIT reported them. */
  public static List<Mutant> read(Path file) throws IOException {
    List<Mutant> mutants = new ArrayList<>();
    for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
      if (line.isEmpty()) {
        continue;
      }
      String[] fields = line.split("\t", -1);
      if (fields.length < FIXED_FIELDS) {
        throw new IOException(
            "Fewer than " + FIXED_FIELDS + " fields in " + file + " line: " + line);
      }
      mutants.add(
          new Mutant(
              fields[0],
              fields[1],
              fields[2],
              fields[3],
              fields[4],
              Integer.parseInt(fields[5]),
              fields[6],
              Integer.parseInt(fields[7]),
              fields[8],
              List.copyOf(Arrays.asList(fields).subList(FIXED_FIELDS, fields.length))));
    }
    return mutants;
  }
}
