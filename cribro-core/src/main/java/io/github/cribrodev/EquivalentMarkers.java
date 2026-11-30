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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The {@code mutant: equivalent} markers of one source line, such as {@code // mutant: equivalent
 * RemoveConditionalMutator_EQUAL_ELSE#2 -- annotate only receives class and array types}.
 *
 * <p>A marker names one or more mutants of the line it sits on, by the ids the mutation report
 * prints, separated by commas, and gives the reason after {@code --}. A marker starts at a comment
 * opener, a {@code //} or a {@code /} followed by one or more {@code *}, where that opener starts a
 * comment or lies inside a line comment. Inside a block comment, it may also start at the run of
 * {@code *} that leads a line. Any other opener, such as one in a string or in the prose of a block
 * comment, starts no marker. The reason runs to the end of the comment the marker is in or of the
 * line, whichever comes first, except that a {@code /*} marker inside a line comment ends at the
 * first {@code *}{@code /} before that. An id may name the mutator with its package, as PIT does,
 * and the package is dropped.
 *
 * <p>The tokens are found in the whole file, as {@link SourceFileKey#tokens} finds them, so a
 * text block, a Kotlin raw string, or a block comment that spans lines covers each of them.
 */
final class EquivalentMarkers {

  /**
   * The start of a marker: a comment opener, then {@code mutant: equivalent}. A run of {@code *}
   * is tried once, from its first star, so a long run takes linear time.
   */
  private static final Pattern START =
      Pattern.compile("(//|/\\*++|(?<![/*])\\*++)\\s*mutant:\\s*equivalent(?![\\w-])");

  /** The {@code --} that ends the ids and starts the reason, with whitespace on both sides. */
  private static final Pattern REASON = Pattern.compile("\\s--\\s");

  /** One id, as the report prints it: any run of characters but whitespace and commas. */
  private static final Pattern ID = Pattern.compile("[^\\s,]+");

  /** How a marker is written, for a reader whose marker does not parse. */
  static final String FORM = "// mutant: equivalent <id> -- <reason>";

  private final Map<String, String> reasons;
  private final List<String> problems;
  private final String code;
  private final String text;

  private EquivalentMarkers(
      Map<String, String> reasons, List<String> problems, String code, String text) {
    this.reasons = reasons;
    this.problems = problems;
    this.code = code;
    this.text = text;
  }

  /**
   * Reads the markers of each line of a file, which may hold none.
   *
   * @param lines every line of the file, from the first
   * @param kotlin whether the file is Kotlin, whose strings hold {@code ${...}} templates
   * @return the markers of each line, in the order of the lines
   */
  static List<EquivalentMarkers> parse(List<String> lines, boolean kotlin) {
    SourceFileKey.Token[] tokens = SourceFileKey.tokens(String.join("\n", lines), kotlin);
    List<EquivalentMarkers> parsed = new ArrayList<>(lines.size());
    int start = 0;
    for (String line : lines) {
      parsed.add(parse(line, Arrays.copyOfRange(tokens, start, start + line.length())));
      start += line.length() + 1;
    }
    return parsed;
  }

  /**
   * Reads the markers of a file that has one line.
   *
   * @param kotlin whether the line is Kotlin, whose strings hold {@code ${...}} templates
   */
  static EquivalentMarkers parse(String line, boolean kotlin) {
    return parse(List.of(line), kotlin).get(0);
  }

  /**
   * Reads the markers of one line.
   *
   * @param tokens the token each position of the line belongs to
   */
  private static EquivalentMarkers parse(String line, SourceFileKey.Token[] tokens) {
    Map<String, String> reasons = new LinkedHashMap<>();
    List<String> problems = new ArrayList<>();
    StringBuilder code = new StringBuilder();
    Matcher start = START.matcher(line);
    int indent = 0;
    while (indent < line.length() && Character.isWhitespace(line.charAt(indent))) {
      indent++;
    }
    int copied = 0;
    int from = 0;
    while (from < line.length() && start.find(from)) {
      if (!opensMarker(start.group(1), start.start(), indent, tokens)) {
        from = start.start() + 1;
        continue;
      }
      int bodyEnd = start.end();
      int markerEnd;
      if (tokens[start.start()] == SourceFileKey.Token.LINE_COMMENT) {
        while (bodyEnd < line.length() && tokens[bodyEnd] == SourceFileKey.Token.LINE_COMMENT) {
          bodyEnd++;
        }
        markerEnd = bodyEnd;
        // A /* inside a line comment opens no comment, so its marker ends at the first */.
        int close = start.group(1).equals("//") ? -1 : line.indexOf("*/", start.end());
        if (close >= 0 && close + 2 <= bodyEnd) {
          bodyEnd = close;
          markerEnd = close + 2;
        }
      } else {
        while (bodyEnd < line.length() && tokens[bodyEnd] == SourceFileKey.Token.BLOCK_COMMENT) {
          bodyEnd++;
        }
        markerEnd = bodyEnd;
        while (markerEnd < line.length()
            && tokens[markerEnd] == SourceFileKey.Token.BLOCK_COMMENT_END) {
          markerEnd++;
        }
      }
      code.append(line, copied, start.start());
      copied = markerEnd;
      from = markerEnd;
      if (!readBody(line.substring(start.end(), bodyEnd), reasons)) {
        problems.add("the marker names no mutant or gives no reason; write it as " + FORM);
      }
    }
    code.append(line.substring(Math.min(copied, line.length())));
    return new EquivalentMarkers(reasons, problems, code.toString().strip(), line.strip());
  }

  /**
   * Returns whether a marker may start at the comment opener found at {@code at}.
   *
   * @param indent the index of the first character of the line other than whitespace
   */
  private static boolean opensMarker(
      String opener, int at, int indent, SourceFileKey.Token[] tokens) {
    switch (tokens[at]) {
      case LINE_COMMENT:
      case BLOCK_COMMENT_START:
        return opener.charAt(0) != '*';
      case BLOCK_COMMENT:
        return opener.charAt(0) == '*' && at == indent;
      default:
        return false;
    }
  }

  /**
   * Adds the ids the body of one marker names, each with its reason, and returns whether the body
   * holds at least one id, the {@code --}, and a reason.
   */
  private static boolean readBody(String body, Map<String, String> reasons) {
    Matcher separator = REASON.matcher(body);
    if (!separator.find()) {
      return false;
    }
    String reason = body.substring(separator.end()).strip();
    String[] ids = body.substring(0, separator.start()).split(",", -1);
    if (reason.isEmpty()) {
      return false;
    }
    List<String> named = new ArrayList<>();
    for (String id : ids) {
      String trimmed = id.strip();
      if (!ID.matcher(trimmed).matches()) {
        return false;
      }
      int hash = trimmed.indexOf('#');
      int packageEnd = trimmed.lastIndexOf('.', hash < 0 ? trimmed.length() : hash);
      String name = trimmed.substring(packageEnd + 1);
      if (name.isEmpty() || name.startsWith("#")) {
        return false;
      }
      named.add(name);
    }
    for (String id : named) {
      reasons.putIfAbsent(id, reason);
    }
    return true;
  }

  /** Returns the reason given for each id the markers name, in the order they name them. */
  Map<String, String> reasons() {
    return reasons;
  }

  /** Returns a sentence for each marker that does not parse. */
  List<String> problems() {
    return problems;
  }

  /** Returns the line without its markers, stripped, as the lists of mutants quote it. */
  String code() {
    return code;
  }

  /** Returns the line with its markers, stripped, as the list of markers to correct quotes it. */
  String text() {
    return text;
  }
}
