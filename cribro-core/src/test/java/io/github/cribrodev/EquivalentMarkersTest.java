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
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class EquivalentMarkersTest {

  private static final String MALFORMED =
      "the marker does not parse; write it as " + EquivalentMarkers.FORM;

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
        "return b; // mutant: equivalent #2.MathMutator -- why",
        "return b; // mutant: equivalent MathMutator -- ",
        "return b; /* mutant: equivalent MathMutator -- */",
      })
  void aMarkerThatDoesNotParseAcknowledgesNothingAndIsReported(String line) {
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
        "x(); /* see // mutant: equivalent MathMutator -- why */",
        "x(); /* see * mutant: equivalent MathMutator -- why */",
        "x(); /* see ** mutant: equivalent MathMutator -- why */",
        "x() * mutant: equivalent MathMutator -- why",
        "x(); // a * mutant: equivalent MathMutator -- why",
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
        "val s = \"${x}// mutant: equivalent MathMutator -- why\"",
        "val s = \"\"\"${x}// mutant: equivalent MathMutator -- why\"\"\"",
        "val s = \"${x}/* mutant: equivalent MathMutator -- why */\"",
      })
  void aMarkerInsideAKotlinStringIsNoMarker(String line) {
    EquivalentMarkers markers = kotlin(line);

    assertAll(
        () -> assertEquals(Map.of(), markers.reasons(), "reasons"),
        () -> assertEquals(List.of(), markers.problems(), "problems"),
        () -> assertEquals(line, markers.code(), "code"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "x(); // diff-coverage: ignore -- r // mutant: equivalent MathMutator -- why",
        "x(); // see /* mutant: equivalent MathMutator -- why */",
        "x(); /* mutant: equivalent MathMutator -- why",
        "x(); /** mutant: equivalent MathMutator -- why */",
        "x(); /*** mutant: equivalent MathMutator -- why",
      })
  void aMarkerStartsWhereACommentOpensOrInsideALineComment(String line) {
    assertEquals(Map.of("MathMutator", "why"), java(line).reasons(), line);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "x(); // mutant: equivalent MathMutator -- why */ y | why */ y | x();",
        "x(); // see /* mutant: equivalent MathMutator -- why */ y(); | why | x(); // see  y();",
        "x(); // see /* mutant: equivalent MathMutator -- why | why | x(); // see",
      })
  void aMarkerInALineCommentEndsAtTheEndOfTheLineOrAtTheFirstCloseAfterASlashStar(
      String line, String reason, String code) {
    EquivalentMarkers markers = java(line);

    assertAll(
        () -> assertEquals(Map.of("MathMutator", reason), markers.reasons(), "reasons"),
        () -> assertEquals(code, markers.code(), "code"));
  }

  @Test
  void textInsideABlockCommentStartsNoMarker() {
    List<EquivalentMarkers> markers =
        EquivalentMarkers.parse(
            List.of(
                "/**",
                " * such as {@code // mutant: equivalent MathMutator#2 -- b is checked}, or",
                " * {@code /* mutant: equivalent} without an id.",
                " * mutant: equivalent MathMutator -- why",
                " ** mutant: equivalent VoidMethodCallMutator -- two",
                " * mutant: equivalent MathMutator -- why */ x = a + b;"),
            false);

    assertAll(
        () ->
            assertEquals(
                List.of(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of()),
                markers.stream().map(EquivalentMarkers::reasons).collect(Collectors.toList()),
                "reasons"),
        () ->
            assertEquals(
                List.of(List.of(), List.of(), List.of(), List.of(), List.of(), List.of()),
                markers.stream().map(EquivalentMarkers::problems).collect(Collectors.toList()),
                "problems"));
  }

  @Test
  void aMarkerOnALaterLineIsReadAtTheColumnsOfThatLine() {
    assertEquals(
        List.of(Map.of(), Map.of("MathMutator", "two"), Map.of("MathMutator", "three")),
        reasons(
            false,
            "s(\"abc",
            "/* mutant: equivalent MathMutator -- two */ x();",
            "/* mutant: equivalent MathMutator -- three */ y();"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aQuoteInALineCommentOpensNoLiteral(boolean kotlin) {
    assertEquals(
        List.of(Map.of(), Map.of("MathMutator", "why")),
        reasons(kotlin, "// see \"\"\" and it's", "x(); // mutant: equivalent MathMutator -- why"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aTextBlockThatNeverClosesIsALiteralToTheEndOfTheFile(boolean kotlin) {
    assertEquals(
        List.of(Map.of(), Map.of()),
        reasons(kotlin, "s = \"\"\"", "  // mutant: equivalent MathMutator -- data"));
  }

  @Test
  void aQuoteWrittenAsAUnicodeEscapeOpensAndClosesAJavaString() {
    assertEquals(
        List.of(Map.of(), Map.of("MathMutator", "why"), Map.of()),
        reasons(
            false,
            "int n = x + \\u0022// mutant: equivalent MathMutator -- data\\u0022.length();",
            "s(\"a\\u0022); // mutant: equivalent MathMutator -- why",
            "s(\"a\\\\u0022 // mutant: equivalent MathMutator -- data\");"));
  }

  @Test
  void aUnicodeEscapeInKotlinIsReadAsWritten() {
    assertEquals(
        Map.of("MathMutator", "why"),
        kotlin("val n = x + \\u0022// mutant: equivalent MathMutator -- why").reasons());
  }

  @Test
  void aCommentInTheCodeOfAKotlinTemplateIsAComment() {
    assertEquals(
        List.of(
            Map.of(),
            Map.of("MathMutator", "line"),
            Map.of("NegateConditionalsMutator", "block"),
            Map.of(),
            Map.of()),
        reasons(
            true,
            "fun f(x: Int) = \"${",
            "  x + 1 // mutant: equivalent MathMutator -- line",
            "}\" + \"${x /* mutant: equivalent NegateConditionalsMutator -- block */}\" + \"${",
            "  \"// mutant: equivalent MathMutator -- a string in a template\"}\"",
            "val s = \"${x /* mutant: equivalent MathMutator -- the string never closes */}"));
  }

  @Test
  void aKotlinStringWithTwoDollarsBeforeItsQuoteTakesNoTemplateAfterOneDollar() {
    assertEquals(
        Map.of(),
        kotlin("val t = $$\"${x /* mutant: equivalent MathMutator -- no template */}\"").reasons());
  }

  @Test
  void aJavaStringHoldsNoTemplate() {
    assertEquals(
        Map.of(),
        java("s(\"${x /* mutant: equivalent MathMutator -- data */}\");").reasons());
  }

  @Test
  void aJavaBlockCommentClosedByAUnicodeEscapeEndsTheMarkerThere() {
    EquivalentMarkers markers = java("int n = x + 1 /* mutant: equivalent MathMutator -- \\u002a/;");

    assertAll(
        () -> assertEquals(Map.of(), markers.reasons(), "reasons"),
        () -> assertEquals(List.of(MALFORMED), markers.problems(), "problems"),
        () -> assertEquals("int n = x + 1 ;", markers.code(), "code"));
  }

  @Test
  void aMarkerInANestedKotlinCommentRunsToTheOutermostClose() {
    EquivalentMarkers markers = kotlin("/* mutant: equivalent MathMutator -- a /* b */ c */ y()");

    assertAll(
        () -> assertEquals(Map.of("MathMutator", "a /* b */ c"), markers.reasons(), "reasons"),
        () -> assertEquals("y()", markers.code(), "code"));
  }

  @Test
  void aMarkerInAJavaCommentRunsToTheFirstClose() {
    EquivalentMarkers markers = java("/* mutant: equivalent MathMutator -- a /* b */ c */ y()");

    assertAll(
        () -> assertEquals(Map.of("MathMutator", "a /* b"), markers.reasons(), "reasons"),
        () -> assertEquals("c */ y()", markers.code(), "code"));
  }

  @Test
  void aJavaLineCommentEndedByAUnicodeEscapeEndsTheMarkerThere() {
    EquivalentMarkers markers =
        java("x(); // mutant: equivalent MathMutator -- why \\u000a y(); // mutant: equivalent"
            + " NegateConditionalsMutator -- because");

    assertAll(
        () ->
            assertEquals(
                Map.of("MathMutator", "why", "NegateConditionalsMutator", "because"),
                markers.reasons(),
                "reasons"),
        () -> assertEquals("x(); \\u000a y();", markers.code(), "code"));
  }

  @Test
  void aSlashStarMarkerInAJavaLineCommentEndedByAUnicodeEscapeEndsAtTheEscape() {
    EquivalentMarkers markers =
        java("x(); // see /* mutant: equivalent MathMutator -- why \\u000a y(); /* z */");

    assertAll(
        () -> assertEquals(Map.of("MathMutator", "why"), markers.reasons(), "reasons"),
        () -> assertEquals("x(); // see \\u000a y(); /* z */", markers.code(), "code"));
  }

  @Test
  void aLongRunOfStarsIsReadInLinearTime() {
    String line = "/*" + "*".repeat(200000) + "/";

    EquivalentMarkers markers =
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> java(line), "200000 stars");
    assertEquals(Map.of(), markers.reasons());
  }

  @Test
  void manyMarkerTextsInsideABlockCommentAreReadInLinearTime() {
    String line = "/* x" + " // mutant: equivalent".repeat(100000) + " */";

    EquivalentMarkers markers =
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> java(line), "100000 openers");
    assertEquals(Map.of(), markers.reasons());
  }
}
