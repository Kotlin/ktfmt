/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.jetbrains.kotlinx.ktfmt

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.api.tasks.options.Option
import org.gradle.process.ExecOperations

/**
 * Regenerates `reachability-metadata.json` by running the ktfmt CLI and test suite under the
 * GraalVM Native Image tracing agent (`-agentlib:native-image-agent`).
 *
 * Requires `GRAALVM_HOME` or `JAVA_HOME` to point to a GraalVM JDK installation containing the
 * `native-image-agent` library.
 */
@UntrackedTask(
    because = "Regenerates checked-in reachability-metadata.json using the GraalVM tracing agent",
)
abstract class UpdateNativeImageMetadataTask : DefaultTask() {
  @get:InputFiles abstract val cliClasspath: ConfigurableFileCollection

  @get:InputFiles abstract val testClasspath: ConfigurableFileCollection

  @get:InputFiles abstract val testClassesDirs: ConfigurableFileCollection

  @get:InputDirectory abstract val sources: DirectoryProperty

  @get:Internal abstract val workingDirectory: DirectoryProperty

  @get:Internal abstract val stagingDirectory: DirectoryProperty

  @get:Input @get:Optional abstract val graalvmHome: Property<String>

  @get:Input
  @get:Option(
      option = "merge",
      description = "Merge newly traced metadata into the existing reachability-metadata.json",
  )
  abstract val mergeWithExisting: Property<Boolean>

  @get:OutputFile abstract val metadataFile: RegularFileProperty

  @get:Inject abstract val execOperations: ExecOperations

  @TaskAction
  fun updateMetadata() {
    val graalHome = resolveGraalVmHome()
    val javaExecutable = resolveJavaExecutable(graalHome)

    val stagingDir = stagingDirectory.get().asFile
    stagingDir.deleteRecursively()
    val agentOutputDir = File(stagingDir, "output").apply { mkdirs() }

    val targetMetadataFile = metadataFile.get().asFile
    val merge = mergeWithExisting.getOrElse(false)
    if (merge && targetMetadataFile.isFile) {
      Files.copy(
          targetMetadataFile.toPath(),
          File(agentOutputDir, REACHABILITY_METADATA_FILE).toPath(),
          StandardCopyOption.REPLACE_EXISTING,
      )
    }

    val filterFile = File(stagingDir, "agent-filter.json")
    writeAgentFilterFile(filterFile)

    val cliClasspathArgFile = File(stagingDir, "cli-classpath.argfile")
    writeClasspathArgFile(cliClasspathArgFile, cliClasspath.files)

    val testClasspathArgFile = File(stagingDir, "test-classpath.argfile")
    writeClasspathArgFile(testClasspathArgFile, testClasspath.files)

    // Pass 1: Trace the production CLI invocation (mirrors NativeImageSmokeTestTask).
    val cliAgentMode = if (merge) "config-merge-dir" else "config-output-dir"
    val cliAgentArg = "-agentlib:native-image-agent=$cliAgentMode=${agentOutputDir.absolutePath}"
    execOperations.exec {
      workingDir(workingDirectory.get().asFile)
      executable(javaExecutable.absolutePath)
      args(
          cliAgentArg,
          "--add-opens=java.base/java.util=ALL-UNNAMED",
          "--enable-native-access=ALL-UNNAMED",
          "@${cliClasspathArgFile.absolutePath}",
          "org.jetbrains.kotlinx.ktfmt.cli.Main",
          sources.get().asFile.absolutePath,
          "--dry-run",
          "--set-exit-if-changed",
      )
    }

    // Pass 2: Merge metadata from the full JUnit test suite, filtering out JUnit and test classes.
    val testAgentArg =
        listOf(
                "config-merge-dir=${agentOutputDir.absolutePath}",
                "caller-filter-file=${filterFile.absolutePath}",
                "access-filter-file=${filterFile.absolutePath}",
            )
            .joinToString(separator = ",", prefix = "-agentlib:native-image-agent=")

    val existingTestClassesDirs = testClassesDirs.files.filter { it.exists() }
    if (existingTestClassesDirs.isEmpty()) {
      throw GradleException("No compiled test classes directories found to trace.")
    }
    val scanClasspath = existingTestClassesDirs.joinToString(File.pathSeparator) { it.absolutePath }

    // ConsoleLauncher writes using Charset.defaultCharset() (UTF-16, required by test assertions),
    // so capture and decode its output for readable Gradle logs.
    val testStdout = ByteArrayOutputStream()
    val testStderr = ByteArrayOutputStream()
    val testResult = execOperations.exec {
      workingDir(workingDirectory.get().asFile)
      executable(javaExecutable.absolutePath)
      isIgnoreExitValue = true
      standardOutput = testStdout
      errorOutput = testStderr
      args(
          testAgentArg,
          "--add-opens=java.base/java.util=ALL-UNNAMED",
          "--enable-native-access=ALL-UNNAMED",
          "-Dfile.encoding=UTF-16",
          "@${testClasspathArgFile.absolutePath}",
          "org.junit.platform.console.ConsoleLauncher",
          "execute",
          "--scan-classpath=$scanClasspath",
          "--fail-if-no-tests",
          "--disable-banner",
          "--disable-ansi-colors",
          "--details=summary",
      )
    }
    val decodedStdout = decodeProcessOutput(testStdout.toByteArray())
    val decodedStderr = decodeProcessOutput(testStderr.toByteArray())
    if (testResult.exitValue != 0) {
      if (decodedStdout.isNotEmpty()) logger.error(decodedStdout)
      if (decodedStderr.isNotEmpty()) logger.error(decodedStderr)
      throw GradleException(
          "JUnit test tracing run failed with exit code ${testResult.exitValue}.",
      )
    }
    if (decodedStdout.isNotEmpty()) logger.info(decodedStdout)

    val generatedFile = File(agentOutputDir, REACHABILITY_METADATA_FILE)
    if (!generatedFile.isFile) {
      throw GradleException(
          "GraalVM tracing agent did not produce $REACHABILITY_METADATA_FILE in $agentOutputDir.",
      )
    }

    targetMetadataFile.parentFile.mkdirs()
    Files.copy(
        generatedFile.toPath(),
        targetMetadataFile.toPath(),
        StandardCopyOption.REPLACE_EXISTING,
    )
    logger.lifecycle("Updated native-image reachability metadata at {}", targetMetadataFile)
  }

  private fun resolveGraalVmHome(): File {
    val homePath =
        graalvmHome.orNull?.takeIf { it.isNotBlank() }
            ?: throw GradleException(
                "GraalVM with native-image-agent is required. " +
                    "Set GRAALVM_HOME or JAVA_HOME to a GraalVM JDK installation.",
            )
    val homeDir = File(homePath)
    if (!hasNativeImageAgent(homeDir)) {
      throw GradleException(
          "GraalVM with native-image-agent is required to regenerate reachability metadata, " +
              "but no native-image-agent library was found under '$homeDir'. " +
              "Set GRAALVM_HOME or JAVA_HOME to a GraalVM JDK installation.",
      )
    }
    return homeDir
  }

  private fun hasNativeImageAgent(graalHome: File): Boolean = AGENT_LIBRARY_PATHS.any {
    File(graalHome, it).isFile
  }

  private fun resolveJavaExecutable(graalHome: File): File {
    val isWindows = System.getProperty("os.name").lowercase().contains("windows")
    val javaBin = File(graalHome, if (isWindows) "bin/java.exe" else "bin/java")
    if (!javaBin.isFile) {
      throw GradleException("Java executable not found at '$javaBin'.")
    }
    return javaBin
  }

  private fun writeAgentFilterFile(filterFile: File) {
    val excludedClasses = buildSet {
      add("org.junit.**")
      add("org.opentest4j.**")
      add("org.slf4j.**")
      for (root in testClassesDirs.files) {
        if (!root.isDirectory) continue
        root
            .walkTopDown()
            .filter { it.isFile && it.extension == "class" }
            .forEach { classFile ->
              val relative = classFile.relativeTo(root).path
              val className =
                  relative.removeSuffix(".class").replace(File.separatorChar, '.').replace('/', '.')
              add(className)
            }
      }
    }

    val rulesJson = buildString {
      appendLine("{")
      appendLine("  \"rules\": [")
      appendLine("    {\"includeClasses\": \"**\"},")
      val sorted = excludedClasses.sorted()
      sorted.forEachIndexed { index, pattern ->
        val comma = if (index < sorted.lastIndex) "," else ""
        appendLine("    {\"excludeClasses\": \"$pattern\"}$comma")
      }
      appendLine("  ]")
      appendLine("}")
    }
    filterFile.writeText(rulesJson)
  }

  private fun writeClasspathArgFile(argFile: File, files: Set<File>) {
    val classpath = files.joinToString(File.pathSeparator) { it.absolutePath }
    val escaped = classpath.replace("\\", "\\\\").replace("\"", "\\\"")
    argFile.writeText("-cp\n\"$escaped\"\n")
  }

  private fun decodeProcessOutput(bytes: ByteArray): String {
    if (bytes.isEmpty()) return ""
    val isUtf16Bom =
        bytes.size >= 2 &&
            ((bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) ||
                (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()))
    val charset = if (isUtf16Bom) Charsets.UTF_16 else Charsets.UTF_8
    return String(bytes, charset).trim()
  }

  private companion object {
    const val REACHABILITY_METADATA_FILE = "reachability-metadata.json"

    val AGENT_LIBRARY_PATHS =
        listOf(
            "lib/libnative-image-agent.so",
            "lib/libnative-image-agent.dylib",
            "bin/native-image-agent.dll",
            "lib/native-image-agent.dll",
        )
  }
}
