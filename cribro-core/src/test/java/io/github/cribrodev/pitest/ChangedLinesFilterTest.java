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
package io.github.cribrodev.pitest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.cribrodev.ChangedLinesFile;
import io.github.cribrodev.SourceLines;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.ServiceLoader;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodNode;
import org.pitest.bytecode.analysis.ClassTree;
import org.pitest.classinfo.ClassName;
import org.pitest.mutationtest.build.InterceptorType;
import org.pitest.mutationtest.build.MutationInterceptorFactory;
import org.pitest.mutationtest.engine.Location;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;

/**
 * A mutant is kept when its line is a changed line of the source file its class records, found
 * through the package of the class and the file name.
 */
class ChangedLinesFilterTest {

  private static final ChangedLinesFilter FILTER =
      new ChangedLinesFilter(
          Map.of("com/x/A.java", lines(10, 11), "B.java", lines(5)),
          Map.of("com/x/A.java", "src/com/x/A.java", "B.java", "src/B.java"),
          SourceLines.under(new File("unused")),
          Path.of("unused"));

  private static NavigableSet<Integer> lines(Integer... numbers) {
    return new TreeSet<>(List.of(numbers));
  }

  private static MutationDetails mutant(String className, String file, int line) {
    Location location = new Location(ClassName.fromString(className), "m", "()V");
    return new MutationDetails(
        new MutationIdentifier(location, 0, "NEGATE_CONDITIONALS"), file, "negated", line, 0);
  }

  /** Returns the lines of the mutants the filter keeps out of one mutant at the given line. */
  private static List<Integer> kept(String className, String file, int line) {
    return FILTER.intercept(List.of(mutant(className, file, line)), null).stream()
        .map(MutationDetails::getLineNumber)
        .toList();
  }

  @Test
  void aMutantOnAChangedLineIsKept() {
    assertEquals(List.of(11), kept("com.x.A", "A.java", 11));
  }

  @Test
  void aMutantOnTheLineAfterTheChangeIsDropped() {
    assertEquals(List.of(), kept("com.x.A", "A.java", 12));
  }

  @Test
  void aMutantOnTheLineBeforeTheChangeIsDropped() {
    assertEquals(List.of(), kept("com.x.A", "A.java", 9));
  }

  /**
   * PIT's pre-scan runs only {@code PRE_SCAN_*} interceptors and skips the coverage pass when it
   * finds no mutant, so a filter of another type leaves a change with no mutable line paying for a
   * run of the whole suite.
   */
  @Test
  void theFilterRunsInThePreScan() {
    assertEquals(InterceptorType.PRE_SCAN_FILTER, FILTER.type());
  }

  @Test
  void pitFindsTheFactoryThroughServiceLoader() {
    List<String> factories = new ArrayList<>();
    ServiceLoader.load(MutationInterceptorFactory.class)
        .forEach(factory -> factories.add(factory.getClass().getName()));

    assertTrue(
        factories.contains(ChangedLinesFilterFactory.class.getName()),
        () -> "registered factories: " + factories);
  }

  @Test
  void theFactoryRefusesToStartWithoutTheRepository() {
    String changedLines = System.setProperty(ChangedLinesFile.PITEST_PROPERTY, "changed-lines.txt");
    String repository = System.clearProperty(ChangedLinesFile.REPOSITORY_PROPERTY);
    try {
      IllegalStateException e =
          assertThrows(
              IllegalStateException.class,
              () -> new ChangedLinesFilterFactory().createInterceptor(null));
      assertTrue(
          e.getMessage().contains(ChangedLinesFile.REPOSITORY_PROPERTY),
          () -> "the message must name the missing property: " + e.getMessage());
    } finally {
      restore(ChangedLinesFile.PITEST_PROPERTY, changedLines);
      restore(ChangedLinesFile.REPOSITORY_PROPERTY, repository);
    }
  }

  /** Without the file, the factory would have no lines to keep, and PIT would mutate every line. */
  @Test
  void theFactoryRefusesToStartWithoutTheChangedLinesFile(@TempDir Path dir) {
    String changedLines = System.clearProperty(ChangedLinesFile.PITEST_PROPERTY);
    String repository =
        System.setProperty(ChangedLinesFile.REPOSITORY_PROPERTY, dir.toString());
    try {
      IllegalStateException e =
          assertThrows(
              IllegalStateException.class,
              () -> new ChangedLinesFilterFactory().createInterceptor(null));
      assertTrue(
          e.getMessage().contains(ChangedLinesFile.PITEST_PROPERTY),
          () -> "the message must name the missing property: " + e.getMessage());
    } finally {
      restore(ChangedLinesFile.PITEST_PROPERTY, changedLines);
      restore(ChangedLinesFile.REPOSITORY_PROPERTY, repository);
    }
  }

  private static void restore(String property, String value) {
    if (value == null) {
      System.clearProperty(property);
    } else {
      System.setProperty(property, value);
    }
  }

  /** Returns a class compiled from the given file, with the given methods. */
  private static ClassTree compiled(String name, String sourceFile, MethodNode... methods) {
    ClassNode node = new ClassNode();
    node.name = name;
    node.sourceFile = sourceFile;
    node.methods.addAll(List.of(methods));
    return new ClassTree(node);
  }

  /** Returns a method whose line table records the given lines. */
  private static MethodNode method(String name, int access, Integer... lines) {
    MethodNode method = new MethodNode(access, name, "()V", null, null);
    for (int line : lines) {
      LabelNode label = new LabelNode();
      method.instructions.add(label);
      method.instructions.add(new LineNumberNode(line, label));
      method.instructions.add(new InsnNode(Opcodes.NOP));
    }
    return method;
  }

  @Test
  void theLinesWithBytecodeAreTheChangedLinesTheCompilerDidNotGenerate(@TempDir Path dir)
      throws IOException {
    Path withBytecode = dir.resolve("changed-lines-with-bytecode.txt");
    new ChangedLinesFilter(
            Map.of("com/x/A.java", lines(10, 12, 13, 14, 15)),
            Map.of("com/x/A.java", "src/com/x/A.java"),
            SourceLines.under(dir.toFile()),
            withBytecode)
        .writeLinesWithBytecode(
            Stream.of(
                compiled(
                    "com/x/A",
                    "A.java",
                    method("m", Opcodes.ACC_PUBLIC, 10, 11),
                    method("m", Opcodes.ACC_BRIDGE | Opcodes.ACC_SYNTHETIC, 12),
                    method("access$000", Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, 13)),
                compiled(
                    "com/x/A$Inner",
                    "A.java",
                    method("lambda$m$0", Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC, 14)),
                compiled("com/y/A", "A.java", method("m", Opcodes.ACC_PUBLIC, 15))));

    assertEquals(
        Map.of("com/x/A.java", lines(10, 14)),
        ChangedLinesFile.read(withBytecode),
        "lines with bytecode");
    assertEquals(
        Map.of("com/x/A.java", "src/com/x/A.java"), ChangedLinesFile.readPaths(withBytecode));
  }

  @Test
  void aClassInTheDefaultPackageRecordsItsLinesUnderItsFileName(@TempDir Path dir)
      throws IOException {
    Path withBytecode = dir.resolve("changed-lines-with-bytecode.txt");
    new ChangedLinesFilter(
            Map.of("B.java", lines(5)),
            Map.of("B.java", "src/B.java"),
            SourceLines.under(dir.toFile()),
            withBytecode)
        .writeLinesWithBytecode(
            Stream.of(compiled("B", "B.java", method("m", Opcodes.ACC_PUBLIC, 5))));

    assertEquals(Map.of("B.java", lines(5)), ChangedLinesFile.read(withBytecode));
  }

  /** Writes a file under the directory and returns the directory. */
  private static Path write(Path dir, String path, String text) throws IOException {
    Path file = dir.resolve(path);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
    return dir;
  }

  @Test
  void aLineOfBracesAndElseIsLeftOutUnlessItStartsAMethod(@TempDir Path dir) throws IOException {
    write(
        dir,
        "lib/src/main/java/com/x/A.java",
        """
        package com.x;
        class A {
          void f(boolean b) {
            if (b) {
              x();
            } else {
              y();
            }
          }
          void g() {
          }
        }
        """);
    Path withBytecode = dir.resolve("changed-lines-with-bytecode.txt");
    new ChangedLinesFilter(
            Map.of("com/x/A.java", lines(4, 5, 6, 7, 8, 9, 10, 11)),
            Map.of("com/x/A.java", "lib/src/main/java/com/x/A.java"),
            SourceLines.under(dir.toFile()),
            withBytecode)
        .writeLinesWithBytecode(
            Stream.of(
                compiled(
                    "com/x/A",
                    "A.java",
                    method("f", Opcodes.ACC_PUBLIC, 4, 5, 6, 7, 9),
                    method("g", Opcodes.ACC_PUBLIC, 11))));

    assertEquals(Map.of("com/x/A.java", lines(4, 5, 7, 11)), ChangedLinesFile.read(withBytecode));
  }

  @Test
  void aBraceLineOfAFileThatIsNotUtf8IsLeftOut(@TempDir Path dir) throws IOException {
    Path file = dir.resolve("src/com/x/A.java");
    Files.createDirectories(file.getParent());
    Files.write(
        file,
        ("// \u00a9 2020 Acme\n"
                + "package com.x;\n"
                + "class A {\n"
                + "  void f(boolean b) {\n"
                + "    if (b) {\n"
                + "      x();\n"
                + "    }\n"
                + "  }\n"
                + "}\n")
            .getBytes(StandardCharsets.ISO_8859_1));
    Path withBytecode = dir.resolve("changed-lines-with-bytecode.txt");
    new ChangedLinesFilter(
            Map.of("com/x/A.java", lines(5, 6, 7)),
            Map.of("com/x/A.java", "src/com/x/A.java"),
            SourceLines.under(dir.toFile()),
            withBytecode)
        .writeLinesWithBytecode(
            Stream.of(compiled("com/x/A", "A.java", method("f", Opcodes.ACC_PUBLIC, 5, 6, 7))));

    assertEquals(Map.of("com/x/A.java", lines(5, 6)), ChangedLinesFile.read(withBytecode));
  }

  /**
   * The directory {@code other} holds a file of the same name and package whose line 4 holds code,
   * so reading it would keep line 4.
   */
  @Test
  void theTextIsReadFromTheFileTheChangedLinesFileNames(@TempDir Path dir) throws IOException {
    write(dir, "other/src/main/kotlin/A.kt", "package com.x\nfun f() {\n  x()\n  y()\n");
    write(dir, "lib/src/main/kotlin/A.kt", "package com.x\nfun f() {\n  x()\n}\n");
    Path withBytecode = dir.resolve("changed-lines-with-bytecode.txt");
    new ChangedLinesFilter(
            Map.of("com/x/A.kt", lines(3, 4)),
            Map.of("com/x/A.kt", "lib/src/main/kotlin/A.kt"),
            SourceLines.under(dir.toFile()),
            withBytecode)
        .writeLinesWithBytecode(
            Stream.of(compiled("com/x/AKt", "A.kt", method("f", Opcodes.ACC_PUBLIC, 3, 4))));

    assertEquals(Map.of("com/x/A.kt", lines(3)), ChangedLinesFile.read(withBytecode));
  }

  @Test
  void aChangedFileWithNoLineWithBytecodeLeavesTheFileEmpty(@TempDir Path dir)
      throws IOException {
    Path withBytecode = dir.resolve("changed-lines-with-bytecode.txt");
    new ChangedLinesFilter(
            Map.of("com/x/A.java", lines(3)),
            Map.of("com/x/A.java", "src/com/x/A.java"),
            SourceLines.under(dir.toFile()),
            withBytecode)
        .writeLinesWithBytecode(
            Stream.of(compiled("com/x/A", "A.java", method("m", Opcodes.ACC_PUBLIC, 4))));

    assertEquals(Map.of(), ChangedLinesFile.read(withBytecode));
  }

  @Test
  void aNestedClassIsMatchedThroughTheFileItRecords() {
    assertEquals(List.of(10), kept("com.x.A$Inner", "A.java", 10));
  }

  @Test
  void aFileOfTheSameNameInAnotherPackageIsDropped() {
    assertEquals(List.of(), kept("com.y.A", "A.java", 10));
  }

  @Test
  void aClassInTheDefaultPackageIsMatchedByFileNameAlone() {
    assertEquals(List.of(5), kept("B", "B.java", 5));
  }
}
