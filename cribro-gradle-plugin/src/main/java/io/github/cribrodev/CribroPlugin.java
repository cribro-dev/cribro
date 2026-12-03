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

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import org.gradle.api.Named;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.ArtifactCollection;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.ModuleVersionIdentifier;
import org.gradle.api.artifacts.ResolvableDependencies;
import org.gradle.api.artifacts.result.ResolvedArtifactResult;
import org.gradle.api.artifacts.result.ResolvedComponentResult;
import org.gradle.api.attributes.Attribute;
import org.gradle.api.attributes.Category;
import org.gradle.api.attributes.Usage;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;
import org.gradle.api.tasks.Delete;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.testing.Test;
import org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions;
import org.gradle.language.base.plugins.LifecycleBasePlugin;
import org.gradle.process.CommandLineArgumentProvider;
import org.gradle.testing.jacoco.plugins.JacocoPlugin;
import org.gradle.testing.jacoco.plugins.JacocoPluginExtension;
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension;
import org.gradle.testing.jacoco.tasks.JacocoBase;
import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification;
import org.gradle.testing.jacoco.tasks.JacocoReport;
import org.gradle.util.GradleVersion;

/**
 * Adds {@code diffCoverage}, {@code changedLines}, and {@code pitestDiff} to every project that
 * applies the {@code java} plugin, which the Kotlin JVM plugin does too. With automatic diff
 * coverage enabled in a Git work tree, {@code test} reports which changed lines it executed.
 * Every project gets the {@code cribroProjectElements} configuration, which tells the
 * {@code cribro} task whether the project applies the Java plugin.
 *
 * <p>{@link CribroSettingsPlugin} applies it, often from an init script to a build that knows
 * nothing about it. With automatic diff coverage enabled in a Git work tree, it overrides the
 * build's JaCoCo settings for {@code test} to produce the per-module XML report.
 */
public abstract class CribroPlugin implements Plugin<Project> {

  static final String PITEST_CONFIGURATION = "cribroPitest";

  /**
   * The consumable configuration of every project, which the {@code cribro} task of the root
   * project resolves to find the projects that apply the java plugin.
   */
  static final String PROJECT_ELEMENTS_CONFIGURATION = "cribroProjectElements";

  /**
   * The {@code Usage} and {@code Category} value of that configuration. Both are set, so that a
   * request for either attribute that names another value, as the JaCoCo and test report
   * aggregation plugins request {@code Category}, does not select it.
   */
  static final String PROJECT_USAGE = "io.github.cribrodev.project";

  /** Whether the project that owns the variant applies the java plugin. */
  static final Attribute<Boolean> APPLIES_JAVA =
      Attribute.of("io.github.cribrodev.appliesJava", Boolean.class);

  static final String JACOCO_VERSION = Versions.jacoco();

  private final List<Runnable> pendingOverrides = new ArrayList<>();

  private Provider<Git.WorkTree> buildWorkTree;

  private Provider<Boolean> checkoutMetadata;

  /** Whether {@link #projectEvaluated()} has run. */
  private boolean evaluated;

  static String version() {
    return Versions.cribro();
  }

  static String pitestVersion() {
    return Versions.pitest();
  }

  @Override
  public void apply(Project project) {
    // The cribro task of the root project resolves this configuration, because under Isolated
    // Projects a dependency is the only way one project can read another.
    project
        .getConfigurations()
        .create(
            PROJECT_ELEMENTS_CONFIGURATION,
            c -> {
              c.setCanBeConsumed(true);
              c.setCanBeResolved(false);
              c.setDescription("Whether this project applies the java plugin, for the cribro task");
              c.getAttributes()
                  .attribute(
                      Usage.USAGE_ATTRIBUTE,
                      project.getObjects().named(Usage.class, PROJECT_USAGE));
              c.getAttributes()
                  .attribute(
                      Category.CATEGORY_ATTRIBUTE,
                      project.getObjects().named(Category.class, PROJECT_USAGE));
              c.getAttributes()
                  .attributeProvider(
                      APPLIES_JAVA,
                      project.provider(() -> project.getPlugins().hasPlugin(JavaPlugin.class)));
            });
    // The overrides of the build's own settings wait until its scripts have run, or a build that
    // disables JaCoCo or its report for `test` would win.
    project
        .getPlugins()
        .withType(
            JavaPlugin.class,
            java -> {
              Runnable overrides = configure(project, buildWorkTree, checkoutMetadata);
              if (evaluated) {
                overrides.run();
              } else {
                pendingOverrides.add(overrides);
              }
            });
  }

  void workTree(Provider<Git.WorkTree> workTree, Provider<Boolean> checkoutMetadata) {
    buildWorkTree = workTree;
    this.checkoutMetadata = checkoutMetadata;
  }

  /**
   * Applies the overrides of the build's own settings, and applies them at once to a java plugin
   * applied later. {@link CribroSettingsPlugin} calls it from {@code Gradle.afterProject}: Gradle
   * refuses {@code Project#afterEvaluate} where it configures the project from inside a
   * task-configuration action of another project.
   */
  void projectEvaluated() {
    evaluated = true;
    pendingOverrides.forEach(Runnable::run);
    pendingOverrides.clear();
  }

  /** Registers the tasks and returns the overrides of the build's own settings. */
  private static Runnable configure(
      Project project, Provider<Git.WorkTree> buildWorkTree, Provider<Boolean> checkoutMetadata) {
    ProviderFactory providers = project.getProviders();
    File buildRoot = project.getRootDir().getAbsoluteFile();
    Provider<Git.WorkTree> selection =
        buildWorkTree != null
            ? buildWorkTree
            : providers.of(
                GitWorkTree.class, spec -> spec.getParameters().getBuildRoot().set(buildRoot));
    Provider<Boolean> inWorkTree = selection.map(tree -> true).orElse(false);
    Provider<Boolean> metadata = checkoutMetadata != null ? checkoutMetadata : providers.of(
        GitWorkTree.Metadata.class, spec -> spec.getParameters().getBuildRoot().set(buildRoot));
    Provider<File> repositoryRoot = selection.map(Git.WorkTree::root).orElse(buildRoot);
    // -Pcribro.diffCoverageEnabled=false keeps the tasks and drops the instrumentation of `test`, which
    // costs about 20% of its wall time, for a run that is not about coverage.
    boolean diffCoverageRequested =
        providers
            .gradleProperty("cribro.diffCoverageEnabled")
            .map(it -> it.isEmpty() || Boolean.parseBoolean(it))
            .getOrElse(true);
    Provider<String> diffBase = providers.gradleProperty("cribro.diffBase");

    String jacocoVersion = providers.gradleProperty("cribro.jacocoVersion").getOrNull();

    project
        .getGradle()
        .getSharedServices()
        .registerIfAbsent(
            DiffCoverageTask.GIT_SERVICE,
            GitService.class,
            spec -> {
              spec.getParameters().getRepositoryRoot().fileProvider(repositoryRoot);
              spec.getParameters().getWorkTree().set(selection);
              spec.getParameters().getInWorkTree().set(inWorkTree);
            });

    SourceSetContainer sourceSets = project.getExtensions().getByType(SourceSetContainer.class);
    SourceSet main = sourceSets.getByName(SourceSet.MAIN_SOURCE_SET_NAME);
    SourceSet test = sourceSets.getByName(SourceSet.TEST_SOURCE_SET_NAME);
    // The main source roots relative to the repository root, the form git diff prints paths in. A
    // root outside the repository, such as a generated one under build/, holds no changed line.
    Provider<List<String>> mainSourceRoots =
        providers.provider(
            () -> {
              File root = repositoryRoot.get();
              List<String> roots = new ArrayList<>();
              for (File dir : sourceDirs(main)) {
                Path relative = SourceLines.relativeTo(root, dir);
                if (relative != null) {
                  roots.add(relative.toString().replace(File.separatorChar, '/'));
                }
              }
              return roots;
            });

    TaskProvider<Test> testTask = project.getTasks().named(JavaPlugin.TEST_TASK_NAME, Test.class);
    Provider<List<String>> testFilterPatterns =
        providers.provider(() -> testFilterPatterns(testTask.get()));
    String projectPath = project.getPath();
    TaskProvider<DiffCoverageTask> diffCoverage =
        project
            .getTasks()
            .register(
                "diffCoverage",
                DiffCoverageTask.class,
                task -> {
                  task.setDescription(
                      "Reports which of the lines this branch changed the last test run executed");
                  task.setGroup(LifecycleBasePlugin.VERIFICATION_GROUP);
                  if (inWorkTree.get()) {
                    // Read without a dependency on jacocoTestReport, so that running diffCoverage on its
                    // own reports on the last test run instead of running the tests again.
                    task.getReportFiles()
                        .from(
                            providers.provider(
                                () ->
                                    project
                                        .getTasks()
                                        .named("jacocoTestReport", JacocoReport.class)
                                        .get()
                                        .getReports()
                                        .getXml()
                                        .getOutputLocation()
                                        .get()));
                  }
                  task.getSourceRoots().set(mainSourceRoots);
                  // A filtered run leaves the rest of the change looking unexecuted, so the scope is
                  // printed beside the counts rather than left for the reader to remember.
                  task.getScopeDescription()
                      .set(
                          testFilterPatterns.map(
                              patterns ->
                                  patterns.isEmpty()
                                      ? projectPath + ":test"
                                      : projectPath
                                          + ":test --tests "
                                          + String.join(" --tests ", patterns)));
                  task.getFiltered().set(testFilterPatterns.map(it -> !it.isEmpty()));
                  task.getMaxFiles().set(intProperty(providers, "cribro.diffCoverageMaxFiles", 10));
                  task.getMaxLinesPerFile()
                      .set(intProperty(providers, "cribro.diffCoverageMaxLinesPerFile", 10));
                  task.getMaxLinesTotal().set(intProperty(providers, "cribro.diffCoverageMaxLines", 50));
                  task.getShowAll().set(flag(providers, "cribro.diffCoverageShowAll"));
                  task.getOutputFile()
                      .set(project.getLayout().getBuildDirectory().file("reports/diff-coverage/test.txt"));
                  task.getBaseRef().set(diffBase);
                });

    Runnable overrides =
        () -> configureJacoco(
            project, testTask, diffCoverage, inWorkTree, metadata, diffCoverageRequested, jacocoVersion);

    TaskProvider<ChangedLinesTask> changedLines =
        project
            .getTasks()
            .register(
                "changedLines",
                ChangedLinesTask.class,
                task -> {
                  task.setDescription(
                      "Writes the lines this branch changed in the main sources, for pitestDiff");
                  task.getSourceRoots().set(mainSourceRoots);
                  task.getBaseRef().set(diffBase);
                  task.getOutputFile()
                      .set(project.getLayout().getBuildDirectory().file("diff/changed-lines.txt"));
                });

    Configuration pitest =
        project
            .getConfigurations()
            .create(
                PITEST_CONFIGURATION,
                c -> {
                  c.setCanBeConsumed(false);
                  c.setCanBeResolved(true);
                  c.setDescription("PIT and its test framework plugin, for pitestDiff");
                });
    // Prefixed, since a build may set pitestVersion for a PIT plugin of its own.
    String pitestVersion =
        providers
            .gradleProperty("cribro.pitestVersion")
            .getOrElse(pitestVersion());
    String pitestJunit5Version =
        providers
            .gradleProperty("cribro.pitestJunit5PluginVersion")
            .getOrElse(Versions.pitestJunit5Plugin());
    List<String> pitestPlugins =
        PitestRun.plugins(providers.gradleProperty("cribro.pitestPlugins").getOrNull());
    pitest.defaultDependencies(
        deps -> {
          deps.add(
              project
                  .getDependencies()
                  .create("org.pitest:pitest-command-line:" + pitestVersion));
          // PIT finds JUnit 4 tests on its own and JUnit Platform tests only through this plugin.
          if (testTask.get().getOptions() instanceof JUnitPlatformOptions) {
            deps.add(
                project
                    .getDependencies()
                    .create("org.pitest:pitest-junit5-plugin:" + pitestJunit5Version));
          }
          for (String plugin : pitestPlugins) {
            deps.add(project.getDependencies().create(plugin));
          }
        });

    project
        .getTasks()
        .register(
            "pitestDiff",
            PitestDiffTask.class,
            task -> {
              task.setDescription("Runs PIT mutation testing over the lines this branch changed");
              task.setGroup(LifecycleBasePlugin.VERIFICATION_GROUP);
              task.getChangedLinesFile().set(changedLines.flatMap(ChangedLinesTask::getOutputFile));
              task.getReportDir()
                  .set(project.getLayout().getBuildDirectory().dir("reports/pitest-diff"));
              task.getRepositoryRoot().fileProvider(repositoryRoot);
              boolean checkout = inWorkTree.get();
              task.onlyIf(
                  checkout
                      ? "the branch changed lines of a class in the main sources of this module"
                      : "the build is in a git work tree",
                  it -> {
                    try {
                      return ((PitestDiffTask) it).hasTargetsOrClearsReports(checkout);
                    } catch (IOException e) {
                      throw new UncheckedIOException(e);
                    }
                  });
              if (!checkout) {
                // Configuration cache serialization resolves task inputs before checking onlyIf.
                return;
              }
              // Read while pitestDiff is configured: a provider derived from the test task's
              // provider would make pitestDiff run the whole test suite first.
              Test t = testTask.get();
              Provider<PitestJvmArgs> jvmArgs =
                  providers.provider(
                      () -> PitestJvmArgs.of(t.getJvmArgs(), t.getSystemProperties(), t.getMaxHeapSize()));
              task.getTestJvmArgs().set(jvmArgs.map(PitestJvmArgs::value));
              task.getLeftOutJvmArgs().set(jvmArgs.map(PitestJvmArgs::leftOutByReason));
              // PIT runs the tests on the JVM the `test` task runs them on.
              task.getJavaLauncher().set(t.getJavaLauncher());
              // The configuration cache can resolve PIT before changedLines writes its result.
              // Only a task that has targets needs to report an unresolved PIT dependency.
              ArtifactCollection pitArtifacts = pitest.getIncoming()
                  .artifactView(view -> view.setLenient(true)).getArtifacts();
              task.getPitestDependencyFailures().set(providers.provider(
                  () -> pitArtifacts.getFailures().stream().map(Throwable::getMessage)
                      .collect(Collectors.toList())));
              // The plugin jar carries the changed-lines interceptor and the mutants listener.
              task.getPitestClasspath().from(pitArtifacts.getArtifactFiles(), pluginJar());
              task.getTestRuntimeClasspath().from(test.getRuntimeClasspath());
              // pitest-junit5-plugin leaves the launcher to the tests, and a Gradle 8 build may
              // rely on the launcher Gradle injects into the test JVM, which PIT never sees. PIT
              // starts the tests with this classpath and only its own plugins from its launch one.
              Configuration testRuntime =
                  project.getConfigurations().getByName(test.getRuntimeClasspathConfigurationName());
              task.getTestRuntimeClasspath()
                  .from(
                      project.files(
                          (Callable<Object>) () -> missingLauncher(project, testRuntime, t)));
              task.getMainClassesDirs().from(main.getOutput().getClassesDirs());
              task.getMainArtifacts().from(mainVariantArtifacts(testRuntime));
              task.getMainSourceDirs().from((Callable<Set<File>>) () -> sourceDirs(main));
              task.getTargetTests().set(providers.gradleProperty("cribro.pitestTargetTests"));
              task.getMutators()
                  .set(
                      providers
                          .gradleProperty("cribro.pitestMutators")
                          .orElse(PitestRun.DEFAULT_MUTATORS));
              task.getThreads()
                  .set(
                      intProperty(
                          providers,
                          "cribro.pitestThreads",
                          Math.max(1, Runtime.getRuntime().availableProcessors() / 2)));
              task.getTimeoutConst().set(intProperty(providers, "cribro.pitestTimeoutConst", 4000));
              task.getMaxFiles().set(intProperty(providers, "cribro.pitestMaxFiles", 10));
              // A change usually lives in one or two files, so one file may take most of the lines.
              task.getMaxLinesPerFile().set(intProperty(providers, "cribro.pitestMaxLinesPerFile", 20));
              task.getMaxLines().set(intProperty(providers, "cribro.pitestMaxLines", 50));
              task.getShowAll().set(flag(providers, "cribro.pitestShowAll"));
            });
    return overrides;
  }

  /**
   * Returns the files of this project's main variant, the one with the capability {@code
   * <group>:<name>}, that {@code configuration} resolves to, such as the jar {@code
   * java-test-fixtures} puts on the test runtime classpath, whatever task builds it. The test
   * fixtures' jar is left out: its variant carries the capability {@code
   * <group>:<name>-test-fixtures}.
   */
  private static Provider<List<File>> mainVariantArtifacts(Configuration configuration) {
    ResolvableDependencies incoming = configuration.getIncoming();
    return incoming
        .getArtifacts()
        .getResolvedArtifacts()
        .zip(
            incoming.getResolutionResult().getRootComponent(),
            (artifacts, root) -> {
              ModuleVersionIdentifier self = root.getModuleVersion();
              List<File> files = new ArrayList<>();
              for (ResolvedArtifactResult artifact : artifacts) {
                if (artifact.getId().getComponentIdentifier().equals(root.getId())
                    && self != null
                    && artifact.getVariant().getCapabilities().stream()
                        .anyMatch(
                            c ->
                                c.getGroup().equals(self.getGroup())
                                    && c.getName().equals(self.getName()))) {
                  files.add(artifact.getFile());
                }
              }
              return files;
            });
  }

  /**
   * Returns the JUnit Platform launcher matching the engine on the test runtime classpath, or
   * nothing where the tests do not run on the JUnit Platform or bring a launcher of their own.
   */
  private static Object missingLauncher(Project project, Configuration testRuntime, Test test) {
    if (!(test.getOptions() instanceof JUnitPlatformOptions)) {
      return List.of();
    }
    String engineVersion = null;
    for (ResolvedComponentResult component :
        testRuntime.getIncoming().getResolutionResult().getAllComponents()) {
      ModuleVersionIdentifier id = component.getModuleVersion();
      if (id == null || !id.getGroup().equals("org.junit.platform")) {
        continue;
      }
      if (id.getName().equals("junit-platform-launcher")) {
        return List.of();
      }
      if (id.getName().equals("junit-platform-engine")) {
        engineVersion = id.getVersion();
      }
    }
    if (engineVersion == null) {
      return List.of();
    }
    return project
        .getConfigurations()
        .detachedConfiguration(
            project
                .getDependencies()
                .create("org.junit.platform:junit-platform-launcher:" + engineVersion));
  }

  /** Returns this plugin's jar, or its classes directory when it runs from a build. */
  private static File pluginJar() {
    try {
      return new File(
          ChangedLinesFile.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    } catch (URISyntaxException e) {
      throw new IllegalStateException("cannot locate the cribro plugin jar", e);
    }
  }

  private static void configureJacoco(
      Project project,
      TaskProvider<Test> testTask,
      TaskProvider<DiffCoverageTask> diffCoverage,
      Provider<Boolean> inWorkTree,
      Provider<Boolean> checkoutMetadata,
      boolean diffCoverageRequested,
      String jacocoVersion) {
    // Apply after the build scripts so we can tell whether the project owns its JaCoCo setup.
    boolean buildAppliesJacoco = project.getPluginManager().hasPlugin("jacoco");
    if (!buildAppliesJacoco) {
      project.getPluginManager().apply(JacocoPlugin.class);
      project.getTasks().withType(Test.class).configureEach(t -> {
        JacocoTaskExtension agent = t.getExtensions().getByType(JacocoTaskExtension.class);
        keepJacocoAgentLazy(project.getProviders(), t, agent);
        if (!JavaPlugin.TEST_TASK_NAME.equals(t.getName())) {
          agent.setEnabled(false);
        }
      });
    }
    JacocoPluginExtension jacoco = project.getExtensions().getByType(JacocoPluginExtension.class);
    // Gradle may realize Test while applying JaCoCo. Set defaults without starting Git.
    boolean checkout = checkoutMetadata.get();
    boolean overrideJacoco = !buildAppliesJacoco || checkout;
    if (overrideJacoco) {
      configureJacocoVersion(project, jacoco, jacocoVersion);
    }
    TaskProvider<JacocoReport> jacocoTestReport =
        project.getTasks().named("jacocoTestReport", JacocoReport.class);
    ProviderFactory providers = project.getProviders();
    TaskProvider<Delete> removeOldJacocoXml = buildAppliesJacoco ? null : project.getTasks().register(
          "cribroRemoveOldJacocoXml",
          Delete.class,
          cleanup -> cleanup.delete(providers.provider(
              () -> jacocoTestReport.get().getReports().getXml().getOutputLocation().get().getAsFile())));
    if (removeOldJacocoXml != null) {
      diffCoverage.configure(report -> {
        if (!inWorkTree.get()) {
          report.dependsOn(removeOldJacocoXml);
        }
      });
      jacocoTestReport.configure(report -> {
        if (!inWorkTree.get()) {
          report.dependsOn(removeOldJacocoXml);
        }
      });
    }
    testTask.configure(t -> {
      JacocoTaskExtension agent = t.getExtensions().getByType(JacocoTaskExtension.class);
      if (overrideJacoco) {
        agent.setEnabled(checkout && diffCoverageRequested);
      }
      if (!diffCoverageRequested && !checkout && removeOldJacocoXml != null) {
        t.dependsOn(removeOldJacocoXml);
      }
      t.finalizedBy(providers.provider(() -> {
        if (!diffCoverageRequested) {
          return List.of();
        }
        // A build script can realize test even for help. Select its finalizer with the task graph.
        if (inWorkTree.get()) {
          return List.of(jacocoTestReport);
        }
        return List.of(diffCoverage);
      }));
    });
    jacocoTestReport.configure(report -> {
      if (buildAppliesJacoco ? overrideJacoco : inWorkTree.get()) {
        report.setEnabled(diffCoverageRequested);
        report.getReports().getXml().getRequired().set(true);
        if (diffCoverageRequested) {
          report.finalizedBy(providers.provider(
              () -> inWorkTree.get() ? List.of(diffCoverage) : List.of()));
        }
      } else if (!buildAppliesJacoco) {
        disableJacocoTask(project, report);
      }
    });
    if (!buildAppliesJacoco) {
      project.getTasks().named("jacocoTestCoverageVerification", JacocoCoverageVerification.class)
          .configure(verification -> {
            if (!inWorkTree.get()) {
              disableJacocoTask(project, verification);
            }
          });
    }
  }

  private static void disableJacocoTask(Project project, JacocoBase task) {
    task.setEnabled(false);
    task.setJacocoClasspath(project.files());
  }

  private static void keepJacocoAgentLazy(
      ProviderFactory providers, Test task, JacocoTaskExtension extension) {
    var arguments = task.getJvmArgumentProviders().listIterator();
    while (arguments.hasNext()) {
      CommandLineArgumentProvider argument = arguments.next();
      if (argument instanceof Named && "jacocoAgent".equals(((Named) argument).getName())) {
        // The configuration cache snapshots the provider's value, so a disabled agent stays lazy.
        arguments.set(new LazyJacocoAgent(providers.provider(
            () -> extension.isEnabled() ? argument : null)));
        return;
      }
    }
  }

  /** Exposes Gradle's agent and its task inputs only when the test enables instrumentation. */
  public static final class LazyJacocoAgent implements CommandLineArgumentProvider, Named {
    private final Provider<CommandLineArgumentProvider> agent;

    private LazyJacocoAgent(Provider<CommandLineArgumentProvider> agent) {
      this.agent = agent;
    }

    @Nested
    @Optional
    public Provider<CommandLineArgumentProvider> getAgent() {
      return agent;
    }

    @Override
    @Internal
    public String getName() {
      return "jacocoAgent";
    }

    @Override
    public Iterable<String> asArguments() {
      CommandLineArgumentProvider enabled = agent.getOrNull();
      return enabled == null ? List.of() : enabled.asArguments();
    }
  }

  private static void configureJacocoVersion(
      Project project, JacocoPluginExtension jacoco, String jacocoVersion) {
    String bundled = bundledJacocoVersion(JacocoPlugin.class);
    if (jacocoVersion != null) {
      jacoco.setToolVersion(jacocoVersion);
    } else if (bundled == null) {
      project.getLogger().info(
          "cribro left the JaCoCo version at {}, since Gradle {} has no public"
              + " JacocoPlugin.DEFAULT_JACOCO_VERSION to tell its default from a version"
              + " the build chose; set cribro.jacocoVersion to choose one",
          jacoco.getToolVersion(), GradleVersion.current().getVersion());
    } else if (bundled.equals(jacoco.getToolVersion())
        && compareVersions(jacoco.getToolVersion(), JACOCO_VERSION) < 0) {
      jacoco.setToolVersion(JACOCO_VERSION);
    }
  }

  /**
   * Returns the JaCoCo version that the Gradle running this build bundles, or null where {@code
   * jacocoPlugin} has no public {@code DEFAULT_JACOCO_VERSION} field.
   *
   * <p>{@link JacocoPlugin#DEFAULT_JACOCO_VERSION} is a compile-time constant, so javac replaces a
   * direct reference to it with the value from the Gradle that compiles cribro. The field is read
   * reflectively so that the value comes from the Gradle that runs the build.
   *
   * @param jacocoPlugin {@link JacocoPlugin}, or another class in a test
   */
  static String bundledJacocoVersion(Class<?> jacocoPlugin) {
    try {
      return (String) jacocoPlugin.getField("DEFAULT_JACOCO_VERSION").get(null);
    } catch (ReflectiveOperationException e) {
      return null;
    }
  }

  /** Compares dotted numeric versions; a non-numeric part, as in a snapshot, counts as 0. */
  static int compareVersions(String a, String b) {
    String[] left = a.split("[.-]");
    String[] right = b.split("[.-]");
    for (int i = 0; i < Math.max(left.length, right.length); i++) {
      int diff = Integer.compare(part(left, i), part(right, i));
      if (diff != 0) {
        return diff;
      }
    }
    return 0;
  }

  private static int part(String[] parts, int index) {
    if (index >= parts.length) {
      return 0;
    }
    try {
      return Integer.parseInt(parts[index]);
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  private static Provider<Integer> intProperty(
      ProviderFactory providers, String name, int defaultValue) {
    return providers.gradleProperty(name).map(Integer::parseInt).orElse(defaultValue);
  }

  /**
   * Returns the directories of the source set that hold sources: those of {@code allJava}, which
   * the Kotlin Gradle plugin adds its own directories to, so {@code src/main/kotlin} is among them
   * on a Kotlin build.
   *
   * <p>{@code java.srcDirs} alone would miss {@code src/main/kotlin}, and a directory that the
   * build also names as a resources directory, for files kept beside the classes, stays a source
   * directory.
   */
  static Set<File> sourceDirs(SourceSet sourceSet) {
    return sourceSet.getAllJava().getSrcDirs();
  }

  /** A flag passed with no value, as in {@code -Pcribro.diffCoverageShowAll}, reads as true. */
  private static Provider<Boolean> flag(ProviderFactory providers, String name) {
    return providers
        .gradleProperty(name)
        .map(it -> it.isEmpty() || Boolean.parseBoolean(it))
        .orElse(false);
  }

  /**
   * Returns the patterns that narrow the test run, including those from {@code --tests}, which
   * Gradle keeps apart from the build script's and exposes only on its internal filter class.
   */
  private static List<String> testFilterPatterns(Test test) {
    List<String> patterns = new ArrayList<>(test.getFilter().getIncludePatterns());
    try {
      Method commandLine = test.getFilter().getClass().getMethod("getCommandLineIncludePatterns");
      Object value = commandLine.invoke(test.getFilter());
      if (value instanceof Collection<?>) {
        for (Object pattern : (Collection<?>) value) {
          patterns.add(String.valueOf(pattern));
        }
      }
    } catch (ReflectiveOperationException e) {
      // A Gradle version without the method keeps --tests patterns among the include patterns.
    }
    return patterns;
  }
}
