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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A mutants file holds one mutant per line and reads back to the mutants it was written from. */
class MutantsFileTest {

  @TempDir Path directory;

  @Test
  void aMutantWithItsTestsReadsBackUnchanged() throws IOException {
    MutantsFile.Mutant mutant =
        new MutantsFile.Mutant(
            "SURVIVED",
            "com.x.A$Inner",
            "m",
            "(I)Z",
            "A.java",
            12,
            "org.pitest.mutationtest.engine.gregor.mutators.NegateConditionalsMutator",
            7,
            "negated conditional",
            List.of("com.x.T.a(com.x.T)", "com.x.T.b(com.x.T)"));
    Path file = directory.resolve(MutantsFile.NAME);

    Files.writeString(file, MutantsFile.line(mutant) + "\n");

    List<MutantsFile.Mutant> read = MutantsFile.read(file);
    assertEquals(1, read.size(), "mutants read");
    MutantsFile.Mutant back = read.get(0);
    assertAll(
        () -> assertEquals("SURVIVED", back.status(), "status"),
        () -> assertEquals("com.x.A$Inner", back.mutatedClass(), "mutatedClass"),
        () -> assertEquals("m", back.method(), "method"),
        () -> assertEquals("(I)Z", back.methodDescriptor(), "methodDescriptor"),
        () -> assertEquals("A.java", back.sourceFile(), "sourceFile"),
        () -> assertEquals(12, back.lineNumber(), "lineNumber"),
        () ->
            assertEquals(
                "org.pitest.mutationtest.engine.gregor.mutators.NegateConditionalsMutator",
                back.mutator(),
                "mutator"),
        () -> assertEquals(7, back.firstIndex(), "firstIndex"),
        () -> assertEquals("negated conditional", back.description(), "description"),
        () ->
            assertEquals(
                List.of("com.x.T.a(com.x.T)", "com.x.T.b(com.x.T)"), back.tests(), "tests"));
  }

  @Test
  void aTabInADescriptionIsWrittenAsASpace() {
    assertEquals(
        "KILLED\tcom.x.A\tm\t()V\tA.java\t3\tVoidMethodCallMutator\t0\tremoved call to a b",
        MutantsFile.line(
            new MutantsFile.Mutant(
                "KILLED",
                "com.x.A",
                "m",
                "()V",
                "A.java",
                3,
                "VoidMethodCallMutator",
                0,
                "removed call to a\tb",
                List.of())));
  }

  @Test
  void aMutantNoTestReachesReadsBackWithNoTests() throws IOException {
    Path file = directory.resolve(MutantsFile.NAME);
    Files.writeString(
        file, "SURVIVED\tcom.x.A\tm\t()V\tA.java\t3\tMathMutator\t0\treplaced math\n");

    assertEquals(List.of(), MutantsFile.read(file).get(0).tests());
  }

  @Test
  void aLineWithoutADescriptionIsRefusedWithTheFileAndTheLine() throws IOException {
    Path file = directory.resolve(MutantsFile.NAME);
    String line = "SURVIVED\tcom.x.A\tm\t()V\tA.java\t3\tMathMutator\t0";
    Files.writeString(file, line + "\n");

    IOException refused = assertThrows(IOException.class, () -> MutantsFile.read(file));
    assertAll(
        () -> assertTrue(refused.getMessage().contains(file.toString()), refused.getMessage()),
        () -> assertTrue(refused.getMessage().contains(line), refused.getMessage()));
  }
}
