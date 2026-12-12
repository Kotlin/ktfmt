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

import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Post-processes the GraalVM tracing-agent `reachability-metadata.json` to strip test-runner,
 * Gradle-worker, and JFR noise that GraalVM's class-based caller/access filters cannot suppress:
 * - Resource lookups from JUnit, SLF4J, Gradle worker IPC (`SelectorProvider`), and `jdk.jfr`.
 * - `"serializable": true` entries recorded solely during Gradle's `Test` worker IPC
 *   deserialization (`GradleWorkerMain` uses `ObjectInputStream`, and GraalVM's
 *   `SerializationProcessor` does not consult `caller-filter-file`).
 */
abstract class FilterNativeImageMetadataTask : DefaultTask() {
  @get:InputFile
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val mergedMetadataFile: RegularFileProperty

  @get:InputFile
  @get:PathSensitive(PathSensitivity.NONE)
  abstract val cliMetadataFile: RegularFileProperty

  @get:OutputFile abstract val outputFile: RegularFileProperty

  @TaskAction
  fun filter() {
    val slurper = JsonSlurper()
    val merged =
        slurper.parse(mergedMetadataFile.get().asFile) as? Map<*, *>
            ?: throw GradleException("Expected a JSON object in ${mergedMetadataFile.get().asFile}")
    val cli =
        slurper.parse(cliMetadataFile.get().asFile) as? Map<*, *>
            ?: throw GradleException("Expected a JSON object in ${cliMetadataFile.get().asFile}")

    val cliSerializableTypes =
        (cli["reflection"] as? List<*>)
            .orEmpty()
            .mapNotNull { entry ->
              val map = entry as? Map<*, *> ?: return@mapNotNull null
              if (map["serializable"] == true) map["type"] else null
            }
            .toSet()

    val filtered = LinkedHashMap<Any?, Any?>()
    for ((key, value) in merged) {
      when (key) {
        "reflection" -> {
          val entries = (value as? List<*>).orEmpty()
          val cleaned = entries.mapNotNull { entry ->
            val map = entry as? Map<*, *> ?: return@mapNotNull entry
            if (map["serializable"] == true && map["type"] !in cliSerializableTypes) {
              val withoutSerializable = LinkedHashMap(map).apply { remove("serializable") }
              if (withoutSerializable.keys == setOf("type")) null else withoutSerializable
            } else {
              map
            }
          }
          filtered[key] = cleaned
        }
        "resources" -> {
          val entries = (value as? List<*>).orEmpty()
          val cleaned = entries.filterNot { entry ->
            val map = entry as? Map<*, *> ?: return@filterNot false
            isExcludedResource(map)
          }
          filtered[key] = cleaned
        }
        else -> filtered[key] = value
      }
    }

    val out = outputFile.get().asFile
    out.parentFile?.mkdirs()
    out.writeText(formatJson(filtered) + "\n")
  }

  private fun isExcludedResource(entry: Map<*, *>): Boolean {
    val module = entry["module"] as? String
    if (module == "jdk.jfr") return true

    val glob = entry["glob"] as? String ?: return false
    return EXCLUDED_RESOURCE_GLOBS.contains(glob) ||
        EXCLUDED_RESOURCE_PREFIXES.any { glob.startsWith(it) }
  }

  private fun formatJson(value: Any?, indent: Int = 0): String {
    val pad = " ".repeat(indent)
    val childPad = " ".repeat(indent + 2)
    return when (value) {
      null -> "null"
      is Boolean,
      is Number -> value.toString()
      is String -> quoteJsonString(value)
      is List<*> -> {
        if (value.isEmpty()) {
          "[]"
        } else {
          value.joinToString(
              separator = ",\n",
              prefix = "[\n",
              postfix = "\n$pad]",
          ) {
            "$childPad${formatJson(it, indent + 2)}"
          }
        }
      }
      is Map<*, *> -> {
        if (value.isEmpty()) {
          "{}"
        } else {
          value.entries.joinToString(
              separator = ",\n",
              prefix = "{\n",
              postfix = "\n$pad}",
          ) { (k, v) ->
            "$childPad${quoteJsonString(k.toString())}: ${formatJson(v, indent + 2)}"
          }
        }
      }
      else -> quoteJsonString(value.toString())
    }
  }

  private fun quoteJsonString(value: String): String = buildString {
    append('"')
    for (ch in value) {
      when (ch) {
        '"' -> append("\\\"")
        '\\' -> append("\\\\")
        '\b' -> append("\\b")
        '\u000C' -> append("\\f")
        '\n' -> append("\\n")
        '\r' -> append("\\r")
        '\t' -> append("\\t")
        else ->
            if (ch < ' ') {
              append("\\u%04x".format(ch.code))
            } else {
              append(ch)
            }
      }
    }
    append('"')
  }

  private companion object {
    val EXCLUDED_RESOURCE_GLOBS =
        setOf(
            "junit-platform.properties",
            "META-INF/services/java.nio.channels.spi.SelectorProvider",
        )

    val EXCLUDED_RESOURCE_PREFIXES =
        listOf(
            "META-INF/services/org.junit.",
            "META-INF/services/org.slf4j.",
        )
  }
}
