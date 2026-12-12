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

import java.io.File
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction

/**
 * Generates a GraalVM tracing-agent filter file that excludes Gradle's test worker, JUnit, and all
 * compiled test classes.
 *
 * Intentionally omits `{"includeClasses": "**"}` so GraalVM's built-in caller filter remains in
 * effect when passed as a `caller-filter-file`, while stacking cleanly after the GraalVM Gradle
 * plugin's default `access-filter.json` when passed as an `access-filter-file`.
 */
@CacheableTask
abstract class GenerateNativeImageAgentFilterTask : DefaultTask() {
  @get:Classpath abstract val testClassesDirs: ConfigurableFileCollection

  @get:OutputFile abstract val outputFile: RegularFileProperty

  @TaskAction
  fun generate() {
    val excludedClasses = buildSet {
      add("org.gradle.**")
      add("worker.org.gradle.**")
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
      val sorted = excludedClasses.sorted()
      sorted.forEachIndexed { index, pattern ->
        val comma = if (index < sorted.lastIndex) "," else ""
        appendLine("    {\"excludeClasses\": \"$pattern\"}$comma")
      }
      appendLine("  ]")
      appendLine("}")
    }

    val file = outputFile.get().asFile
    file.parentFile?.mkdirs()
    file.writeText(rulesJson)
  }
}
