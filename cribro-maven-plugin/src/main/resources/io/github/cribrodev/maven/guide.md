# Diff coverage and diff mutation testing

The commands in this guide are the ones to run in this build. `<module>` is the module whose tests exercise the change,
one of those listed above, written `:artifactId` as `-pl` selects it. `-am` builds the modules it depends on, the
changed code among them.

## Diff coverage

```bash
{{mvn}} -pl <module> -am test
```

Once the build has run the tests, it prints a block like this before its summary:

```text
Diff coverage against origin/main (95aa87fb8), from the tests of guava-tests -Dtest=ImmutableListTest
  a filtered run leaves the rest of the change looking unexecuted
  ordered by uncovered changed lines, then uncovered branches

  guava/src/com/google/common/collect/ImmutableList.java
    6/7 changed lines executed, 3/4 branches covered
    uncovered changed code:
      167: 1 of 2 branches covered: if (len < 0) {
      168: not executed: throw new IllegalArgumentException("len must be non-negative, got " + len);

Total: 6/7 changed lines executed, 3/4 branches covered.
Uncovered changed code: 2 lines (1 not executed, 1 with an untaken branch)
```

Each uncovered line is a test you have not written yet, or a line you can justify leaving untested. To run some of the
tests, add `-Dtest=<test classes> -Dsurefire.failIfNoSpecifiedTests=false`: under `-am`, surefire otherwise fails the
first module that has none of those classes. The counts reflect only the tests that ran: after a filtered run, run the
module's whole suite before you treat a line as untested. A module's code counts as executed by the tests of every
module in the build, so `-am` matters when the tests live in a module of their own. The whole report is in
`target/cribro/diff-coverage.txt` of each module whose main sources the change touched, which can be a module other than
`<module>`.

The `Uncovered changed code` line counts the uncovered changed lines in two groups. A line that no test executed is in
the first group, whether or not it has branches, so that group is the changed lines the total leaves unexecuted. A line
that ran and left a branch outcome untaken is in the second.

A changed line that holds only braces, closing parentheses, semicolons, commas, and `else`, such as `}`, `} else {`, or
`});`, counts towards no total and is not listed. The instruction the compiler puts on such a line belongs to the
statement it closes, and the lines and branches of that statement show whether it ran. Two kinds of such line are still
measured: the closing brace of a method or a lambda with an empty body, which holds its only instruction, and a line
that carries a branch. The block that follows the total leaves out the same lines. The mutation testing report leaves
them out of its count of changed lines too, and counts such a line where a mutant is on it.

If an uncovered line is unreachable or not worth a test, mark it with `// diff-coverage: ignore -- <reason>`. It leaves
the list of work and stays in the counts, and the `Uncovered changed code` line ends with how many of the uncovered
lines are acknowledged:
`Uncovered changed code: 2 lines (1 not executed, 1 with an untaken branch), 1 of them acknowledged`.

The mutation testing report takes every live mutant on such a line, whether it survived or no test reached it, out
of the list of live mutants, lists it under `Live mutants on lines marked diff-coverage: ignore:`, and still counts it.
A mutant that a `mutant: equivalent` marker names is listed under `Live mutants acknowledged as equivalent` instead.

A marked changed line that the run executed and took every branch of is listed under its own heading:

`Covered changed lines marked "diff-coverage: ignore":`

The line after the `Uncovered changed code` line counts such lines, also where the console limits cut the list:
`Covered changed lines marked "diff-coverage: ignore": 1 line`.

The list is not work to clear: it shows what this run covered, and a marker you keep is listed again on each run that
covers its line while the line is still a changed line. Running a line does not check it. Remove a marker only once a
test asserts what the line does and every CI job whose tests can reach the line covers it with every branch. A local run
shows a job's coverage only where it runs the tests as that job does.

A run whose `-Dtest` differs from the job's can cover a line the job leaves uncovered: surefire runs the test classes
`-Dtest` names even where the `<includes>` or `<excludes>` of its configuration leave them out. So can a run with
another profile, or a build with more modules, since their tests also run this module's code.

### Unchanged code the change routes new inputs to

A changed `case` label, a changed condition of an `if` or a loop, and a call on a changed line can send new inputs to
lines nobody edited: the statements the label falls through to, the branches the condition guards, the body of a method
of the same file that the call reaches. The block after the total lists those methods, each by its name and parameter
types, such as `helper(int)` or `Builder.build()` for a method of a nested class, and the lines and branches of them the
run did not cover. The change does not owe them a test, but they now run under conditions the old tests may never have
set up.

After a run of the whole suite, old tests execute most of that code under the old conditions, so the block ends with
the `-Dtest` arguments that run only the test methods the change added or edited under the module's own `src`
directory. Run those: what is left uncovered then is what the change's own tests do not exercise in the code it
reaches. Write a test for a gap that the change made reachable, or say why it cannot happen. The block is built from
the changed `.java` files only; a change to a `.kt` file adds no method and no `-Dtest` argument to it.

The report measures the tests of surefire's `default-test` execution. Only `.java` and `.kt` files under the main
source directories count, the `sourceDirs` of `kotlin-maven-plugin` included; Groovy changes are not measured. A file
is matched to its counters by the package it declares and its file name, as its class files record them, not by its
directory. Two files of one name that declare one package, in one source root or in two, share one set of counters,
and the PIT report quotes the lines of both from the path that sorts first. A build that skips the tests prints no
report.

## Mutation testing

A test that executes a line can pass whatever the line does. After the changed lines are covered, run:

```bash
{{mvn}} -pl <module> -am test-compile cribro:pitest-diff -Dcribro.pitestTargetTests=<test classes>
```

PIT changes one instruction at a time on the changed lines and runs the tests against each copy. A mutant that
survives marks a changed line whose behavior no test asserts. For each live mutant, decide which case it is:

- the tests miss behavior the change defines: add or strengthen a test next to the tests the report names for that line;
- no caller can observe the difference, making the mutant's change in the source would simplify it, and the code serves
  no other purpose, such as speed, a deliberate guard, or releasing a resource: simplify the source that way, such as by
  removing a condition that the mutant replaces with `true` and that is always true there;
- no caller can observe the difference, but the previous case does not apply: the mutant is equivalent, so mark it on
  its line and say so in the pull request; if the code serves such a purpose, the marker's reason names it;
- you cannot tell: report it as unresolved.

The report ends each mutant with its id in brackets, such as `[RemoveConditionalMutator_EQUAL_ELSE#2]`: the PIT mutator,
with a number where the mutator made more than one mutant on the line. The number counts them by method and, within a
method, in bytecode order, so on `a || b` the mutant of `a` comes first.

Record an equivalent mutant on its line with `// mutant: equivalent <id> -- <why no caller can observe it>`, where
`<id>` is the text in the brackets; separate several ids with commas. A `//` marker takes the rest of the line as its
reason, so where the line goes on after the marker, write it as `/* mutant: equivalent <id> -- <reason> */`, and on a
line that also carries `// diff-coverage: ignore -- <reason>`, put the mutant marker after it. The mutant then leaves
the list of live mutants, stays in the counts, and is listed with its reason under `Live mutants acknowledged as
equivalent` each time the line changes again.

The number in an id depends on the other mutants the same mutator makes on the line, so when you change a line that
carries a marker, check that each id still names the mutant its reason is about. A marker the run cannot match is listed
under `Markers to correct:` with every id of its line, each with its status, followed by what to do with it.

The report opens with the number of mutants and of the changed lines with bytecode that carry one, such as `8 mutants
on 7 of 24 changed lines`. Mutation testing checks nothing on the other changed lines, whatever their coverage. A
parameterized test is named once per line, with the invocations that reach it, such as `CoreQuidemTest.test[1-3, 33]`.
The numbers are the indexes JUnit gives the invocations, the ones a default display name shows in brackets. Where
invocations nest, as for a dynamic test in a dynamic container or a parameterized method of a `@ParameterizedClass`
class, each level gives its index, outer level first, separated by `/`: `FooTest.cases[2/5]` is the fifth child of the
factory's second child, dynamic tests and containers counted together. A JUnit 4 parameterized test is grouped this way
when its name ends in a whole number of at most nine digits in brackets, with no sign or leading zero, such as the
default `FooTest.bar[3]`. A `@Parameters(name = ...)` name of that shape, such as `{0}` with integer parameters, is
grouped too, and the numbers printed are then those parameters; any other name gets a row of its own, so invocations
whose names are the same share one.

`cribro:pitest-diff` is not part of `test`, and a surviving mutant never fails the build. It costs one run of the target
tests plus a partial run per mutant, so narrow `-Dcribro.pitestTargetTests` to the test classes that exercise the
change (comma-separated, globs allowed). A module mutates its own changed classes and those of the modules it tests
that have no tests of their own. It is skipped when it has no compiled tests, when none of its test classes is among
those surefire's includes and excludes, or `-Dcribro.pitestTargetTests`, select, or when the branch changed no line it
mutates. Under `-am`, only the modules `-pl` names run PIT; each module `-am` adds prints a `Skipped:` line. The whole
report is in `<module>/target/cribro/pitest-diff/survivors.txt`, and PIT's own output in `pit.log`
beside it.

PIT runs the tests with surefire's classpath, JVM, `argLine`, system properties, environment variables, working
directory, groups, includes, and excludes. Where they hold `${surefire.forkNumber}` or `${surefire.threadNumber}`, the tests get 1, the number of surefire's first fork, and PIT's minions running at once share it. PIT leaves out a test that fails in its first run, silently. PIT generates no mutant on a line
that calls a logging library. When the report says no test reached the changed lines, read `pit.log` for the failing
tests: a test that needs a database or a service the machine lacks is the usual cause.

## Which lines count as changed

The changed lines are the diff between the working tree and the merge base of `HEAD` with the base ref, untracked
`.java` and `.kt` files included. The base is `-Dcribro.diffBase=<ref>` when given, else the upstream branch, else
`origin/HEAD`, `origin/main`, or `origin/master`. An upstream that is this branch pushed to a fork is skipped. For a
stacked change, pass the parent branch: `-Dcribro.diffBase=<parent>`.

## Properties

Pass a property with `-D`, or set it in `.mvn/maven.config` or in the `<properties>` of the POM, the top-level one for
`cribro.diffBase`; the command line wins.

| Property | Default | Effect |
| --- | --- | --- |
| `-Dcribro.diffBase=<ref>` | upstream, then `origin/HEAD`, `origin/main`, `origin/master` | The base of both reports |
| `-Dcribro.diffCoverageEnabled=<true\|false>` | on locally; off on CI or where no `.git` lies at or above the top-level project | Controls JaCoCo instrumentation of `test` and the diff coverage report; set `true` to opt in on CI or `false` to skip locally |
| `-Dcribro.diffCoverageShowAll` | off | Prints the whole coverage report to the console |
| `-Dcribro.diffCoverageMaxFiles=<n>`, `-Dcribro.diffCoverageMaxLinesPerFile=<n>`, `-Dcribro.diffCoverageMaxLines=<n>` | `10`, `10`, `50` | How much of the coverage report the console shows |
| `-Dcribro.pitestTargetTests=<globs>` | surefire's includes | Tests allowed to kill a mutant |
| `-Dcribro.pitestMutators=<group>` | `{{pitestMutators}}` | PIT mutator group: `DEFAULTS`, `STRONGER`, or `ALL` |
| `-Dcribro.pitestThreads=<n>` | half the cores | Mutants analyzed in parallel |
| `-Dcribro.pitestTimeoutConst=<ms>` | `4000` | Time PIT adds to a test's normal run before it calls a mutant a timeout |
| `-Dcribro.pitestShowAll` | off | Prints the whole mutation report to the console |
| `-Dcribro.pitestMaxFiles=<n>`, `-Dcribro.pitestMaxLinesPerFile=<n>`, `-Dcribro.pitestMaxLines=<n>` | `10`, `20`, `50` | How much of the mutation report the console shows |
| `-Dcribro.pitestVersion=<v>` | `{{pitestVersion}}` | PIT version |
| `-Dcribro.pitestJunit5PluginVersion=<v>` | `{{pitestJunit5PluginVersion}}` | Version of PIT's JUnit Platform plugin, added where the tests run on the JUnit Platform |
| `-Dcribro.pitestPlugins=<coordinates>` | none | Further PIT plugins on PIT's classpath, comma-separated, such as `com.arcmutate:pitest-kotlin-plugin:1.5.2` |
| `-Dcribro.jacocoVersion=<v>` | `{{jacocoVersion}}` | JaCoCo agent version for the test JVM, where the build attaches none of its own |

`cribro.diffCoverageEnabled` defaults to off when any of `CI`, `GITHUB_ACTIONS`, `GITLAB_CI`, `JENKINS_URL`, `TF_BUILD`,
`CIRCLECI`, `BUILDKITE`, `TEAMCITY_VERSION`, or `BITBUCKET_BUILD_NUMBER` is set to a value other than empty, `false`, or
`0`. Setting `cribro.diffBase` does not enable diff coverage on CI; pass `-Dcribro.diffCoverageEnabled=true` to run it
there. When diff coverage is disabled, cribro leaves surefire and any existing JaCoCo configuration unchanged.
`cribro:pitest-diff` runs whenever invoked, on CI as well.

The tests PIT runs need JDK 11 or later.

A mutant is matched to a changed file as the coverage report matches it, by the package its class declares and the
file name the class records. Kotlin's compiler emits code the source does not show, such as null checks on parameters,
and PIT drops the mutants of the cases it knows. The rest are reported as live mutants on a changed line whose text
gives no hint; Arcmutate's Kotlin plugin (https://docs.arcmutate.com/docs/kotlin.html) filters more of them: `-Dcribro.pitestPlugins` adds
it, and it needs an Arcmutate licence file, `arcmutate-licence.txt`, at the repository root.

## Limits

- Where the build attaches a JaCoCo agent of its own, as `jacoco-maven-plugin` does through `argLine`, the report
  reads that agent's file.
- Only surefire's `default-test` execution is measured; failsafe and other surefire executions are not.
- A module whose tests run in Maven's own JVM (`forkCount=0`) records no coverage, and the report says so.
- PIT cannot pass a JVM argument that contains whitespace, a quote, or a `#`, nor one that leaves a `{` open,
  nor one with a comma when it has a brace, or when another argument PIT passes has one.
  The goal leaves such arguments out and names them in its output; a test that depends on one may fail under PIT and
  drop out.
- PIT runs JUnit Jupiter tests one at a time, whatever surefire sets for parallel execution.
- `cribro:pitest-diff` has no overall time limit, and surefire's `forkedProcessTimeoutInSeconds` does not bound it. A
  test that hangs before any mutant runs keeps PIT waiting until the build is stopped; `cribro.pitestTimeoutConst`
  bounds only the runs against mutants.
