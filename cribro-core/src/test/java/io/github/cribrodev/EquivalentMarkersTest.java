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

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EquivalentMarkersTest {

  private static final String MALFORMED =
      "the marker names no mutant or gives no reason; write it as " + EquivalentMarkers.FORM;

  private static EquivalentMarkers java(String line) {
    return EquivalentMarkers.parse(line, false);
  }

  private static EquivalentMarkers kotlin(String line) {
    return EquivalentMarkers.parse(line, true);
  }

  @Test
  void aLineCommentGivesEachIdItNamesTheReasonThatRunsToTheEndOfTheLine() {
    EquivalentMarkers markers =
        java(
            "  if (a || b) { // mutant: equivalent NegateConditionalsMutator#2,"
                + " RemoveConditionalMutator_EQUAL_ELSE -- b is false, see https://x/1 // more");

    assertAll(
        () ->
            assertEquals(
                Map.of(
                    "NegateConditionalsMutator#2", "b is false, see https://x/1 // more",
                    "RemoveConditionalMutator_EQUAL_ELSE", "b is false, see https://x/1 // more"),
                markers.reasons(),
                "reasons"),
        () -> assertEquals(List.of(), markers.problems(), "problems"),
        () -> assertEquals("if (a || b) {", markers.code(), "code"));
  }

  @Test
  void aBlockCommentEndsTheReasonAndKeepsTheCodeAfterIt() {
    EquivalentMarkers markers =
        java("if (a /* mutant: equivalent MathMutator -- a is never 0 */ > 0) { // done");

    assertAll(
        () -> assertEquals(Map.of("MathMutator", "a is never 0"), markers.reasons(), "reasons"),
        () -> assertEquals("if (a  > 0) { // done", markers.code(), "code"));
  }

  @Test
  void anIdWithThePackageOfItsMutatorNamesTheMutatorAlone() {
    assertEquals(
        Map.of("RemoveConditionalMutator_EQUAL_ELSE#1", "why"),
        java("// mutant: equivalent"
                + " org.pitest.mutationtest.engine.gregor.mutators."
                + "RemoveConditionalMutator_EQUAL_ELSE#1 -- why")
            .reasons());
  }

  @Test
  void anIdMayHoldAnyCharacterButWhitespaceAndComma() {
    assertEquals(
        Map.of("remove-check", "why", "Kotlin$Null#2", "why", "Check#fast#2", "why"),
        java("x(); // mutant: equivalent custom.remove-check, Kotlin$Null#2, custom.Check#fast#2"
                + " -- why")
            .reasons());
  }

  @Test
  void aLongListOfIdsIsRead() {
    StringBuilder line = new StringBuilder("x(); // mutant: equivalent M0");
    for (int i = 1; i < 5000; i++) {
      line.append(", M").append(i);
    }
    line.append(" -- why");

    assertEquals(5000, java(line.toString()).reasons().size(), "ids read from 5000 named");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "return b; // mutant: equivalent",
        "return b; // mutant: equivalent MathMutator",
        "return b; // mutant: equivalent MathMutator --",
        "return b; // mutant: equivalent -- why",
        "return b; // mutant: equivalent Math Mutator -- why",
        "return b; // mutant: equivalent MathMutator. -- why",
        "return b; // mutant: equivalent pkg.#2 -- why",
        "return b; // mutant: equivalent MathMutator, -- why",
      })
  void aMarkerWithoutAnIdOrAReasonAcknowledgesNothingAndIsReported(String line) {
    EquivalentMarkers markers = java(line);

    assertAll(
        () -> assertEquals(Map.of(), markers.reasons(), "reasons"),
        () -> assertEquals(List.of(MALFORMED), markers.problems(), "problems"),
        () -> assertEquals("return b;", markers.code(), "code"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "String s = \"// mutant: equivalent MathMutator -- why\";",
        "String s = \"a\\\" // mutant: equivalent MathMutator -- why\";",
        "x(); // mutant: equivalents MathMutator -- why",
        "x(); // a mutant: equivalent? no",
      })
  void textThatIsNoMarkerIsLeftInTheCode(String line) {
    EquivalentMarkers markers = java(line);

    assertAll(
        () -> assertEquals(Map.of(), markers.reasons(), "reasons"),
        () -> assertEquals(List.of(), markers.problems(), "problems"),
        () -> assertEquals(line, markers.code(), "code"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "s(\"a\\\"b\"); // mutant: equivalent MathMutator -- why",
        "c('\"'); // mutant: equivalent MathMutator -- why",
        "c('\\''); s(\"x\"); // mutant: equivalent MathMutator -- why",
        "/* don't say \"a */ y(); // mutant: equivalent MathMutator -- why",
        "s(\"x\") /* mutant: equivalent MathMutator -- why */;",
        "s(\"${\"); // mutant: equivalent MathMutator -- why",
      })
  void aMarkerAfterALiteralThatClosesOnTheLineCountsInJava(String line) {
    assertEquals(Map.of("MathMutator", "why"), java(line).reasons(), line);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "val s = \"\"\"a\"b\"\"\" // mutant: equivalent MathMutator -- why",
        "val s = \"\"\"C:\\\"\"\" // mutant: equivalent MathMutator -- why",
        "val s = \"\"\"a\"\"\"\" // mutant: equivalent MathMutator -- why",
        "val s = \"${'\"'}\" // mutant: equivalent MathMutator -- why",
        "val s = \"${f(\"}\")}\" // mutant: equivalent MathMutator -- why",
        "val s = \"$x\" // mutant: equivalent MathMutator -- why",
      })
  void aMarkerAfterAKotlinStringThatClosesOnTheLineCounts(String line) {
    assertEquals(Map.of("MathMutator", "why"), kotlin(line).reasons(), line);
  }

  @Test
  void aKotlinNameInBackticksMayHoldAQuote() {
    assertEquals(
        Map.of("MathMutator", "why"),
        kotlin("fun `doesn't change`(x: Int) = x + 1 // mutant: equivalent MathMutator -- why")
            .reasons());
  }

  @Test
  void aKotlinBlockCommentEndsAtTheCloseThatMatchesItsOpen() {
    String line = "/* a /* b */ \" */ x() // mutant: equivalent MathMutator -- why";
    assertAll(
        () -> assertEquals(Map.of("MathMutator", "why"), kotlin(line).reasons(), "Kotlin"),
        () -> assertEquals(Map.of(), java(line).reasons(), "Java, whose comments do not nest"));
  }

  /** Returns the reasons each line of the file gives, one map per line. */
  private static List<Map<String, String>> reasons(boolean kotlin, String... lines) {
    return EquivalentMarkers.parse(List.of(lines), kotlin).stream()
        .map(EquivalentMarkers::reasons)
        .collect(Collectors.toList());
  }

  @Test
  void aJavaTextBlockIsALiteralOnEveryLineItSpans() {
    assertEquals(
        List.of(Map.of(), Map.of(), Map.of("MathMutator", "why")),
        reasons(
            false,
            "int n = \"\"\"",
            "    // mutant: equivalent MathMutator -- data",
            "    \"\"\".length() + 1; // mutant: equivalent MathMutator -- why"));
  }

  @Test
  void anEscapedQuoteDoesNotCloseAJavaTextBlock() {
    assertEquals(
        List.of(Map.of(), Map.of(), Map.of(), Map.of("MathMutator", "why")),
        reasons(
            false,
            "String s = \"\"\"",
            "    a \\\"\"\" b",
            "    \"\"\";",
            "return s.length() + 1; // mutant: equivalent MathMutator -- why"));
  }

  @Test
  void aKotlinRawStringAndItsTemplatesSpanLines() {
    assertEquals(
        List.of(Map.of(), Map.of(), Map.of(), Map.of(), Map.of("MathMutator", "why")),
        reasons(
            true,
            "val s = \"\"\"${f(",
            "  \"// mutant: equivalent MathMutator -- a string in a template\")",
            "} // mutant: equivalent MathMutator -- data",
            "  // mutant: equivalent MathMutator -- data",
            "\"\"\".length + 1 // mutant: equivalent MathMutator -- why"));
  }

  @Test
  void aKotlinStringWithADollarPrefixOpensATemplateOnlyAfterAsManyDollars() {
    assertEquals(
        List.of(Map.of("MathMutator", "one"), Map.of("MathMutator", "two")),
        reasons(
            true,
            "val s = $$\"\"\"a ${ b\"\"\" // mutant: equivalent MathMutator -- one",
            "fun g() = x + 1 // mutant: equivalent MathMutator -- two"));
  }

  @Test
  void aStringInDoubleQuotesThatDoesNotCloseEndsWithItsLine() {
    assertEquals(
        List.of(Map.of(), Map.of("MathMutator", "why")),
        reasons(false, "s(\"a", "x(); // mutant: equivalent MathMutator -- why"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "val s = \"\"\"// mutant: equivalent MathMutator -- why\"\"\"",
        "val s = \"${x} // mutant: equivalent MathMutator -- why\"",
      })
  void aMarkerInsideAKotlinStringIsNoMarker(String line) {
    assertEquals(Map.of(), kotlin(line).reasons(), line);
  }
}
