import java.util.function.Predicate
import org.gradle.crypto.checksum.Checksum
import org.gradle.kotlin.dsl.register
import org.jetbrains.kotlinx.ktfmt.FilterNativeImageMetadataTask
import org.jetbrains.kotlinx.ktfmt.GenerateNativeImageAgentFilterTask
import org.jetbrains.kotlinx.ktfmt.NativeImageSmokeTestTask
import org.jetbrains.kotlinx.ktfmt.Os
import org.jetbrains.kotlinx.ktfmt.currentArch
import org.jetbrains.kotlinx.ktfmt.currentOs
import org.jetbrains.kotlinx.ktfmt.ktfmtVersion
import org.jetbrains.kotlinx.ktfmt.signingKey
import org.jetbrains.kotlinx.ktfmt.signingKeyId
import org.jetbrains.kotlinx.ktfmt.signingPassword

plugins {
  application
  signing
  org.graalvm.buildtools.native
  id("org.gradle.crypto.checksum")
}

application {
  mainClass = "org.jetbrains.kotlinx.ktfmt.cli.Main"
}

val nativeImageJavacClasspath =
    configurations.create("nativeImageJavacClasspath") {
      extendsFrom(configurations.getByName("implementation"))
      isCanBeResolved = true
    }

val nativeImageLibs = extensions.getByType<VersionCatalogsExtension>().named("nativeImageLibs")
val nativeImageDir = layout.projectDirectory.dir("src/main/native-image")

dependencies {
  nativeImageJavacClasspath(nativeImageLibs.findLibrary("graalvm-nativeimage").get())
  nativeImageClasspath(nativeImageLibs.findLibrary("jline-terminal").get())
  nativeImageClasspath(nativeImageLibs.findLibrary("jline-terminal-jansi").get())
  nativeImageClasspath(nativeImageLibs.findLibrary("jline-terminal-jna").get())
  nativeImageClasspath(nativeImageLibs.findLibrary("jline-terminal-jni").get())
}

val nativeImageSourceSet =
    sourceSets.create("nativeImageSourceSet") {
      java.srcDir(nativeImageDir.dir("java"))
      resources.srcDir(nativeImageDir.dir("resources"))
      compileClasspath += nativeImageJavacClasspath
    }

val nativeImageJar =
    tasks.register<Jar>("nativeImageJar") {
      group = "build"
      description = "Assembles Native Image jar and resources"
      from(nativeImageSourceSet.output)
      archiveClassifier = "nativeimage"
    }

val nativeCompile =
    tasks.named("nativeCompile") {
      dependsOn(nativeImageJar)
      inputs.files(
          nativeImageDir.file("initialize-at-build-time.txt"),
          nativeImageDir.file("initialize-at-run-time.txt"),
      )
    }

val nativeImageArchiveExtension = if (currentOs == Os.WINDOWS) "zip" else "tar.gz"
val nativeImageArchiveBaseName =
    "ktfmt-${currentOs.osName}-${currentArch.archName}"
        .let { name ->
          ktfmtVersion.map { "$name-$it" }
        }
val nativeImageArchiveName = nativeImageArchiveExtension.let { extension ->
  nativeImageArchiveBaseName.map { "$it.$extension" }
}
val archiveDirectory = layout.buildDirectory.dir("archive")

val archive =
    tasks.register("nativeImageArchive", if (currentOs == Os.WINDOWS) Zip::class else Tar::class) {
      description = "Packs the native image distribution into the publishable release archive"
      archiveFileName.set(nativeImageArchiveName)
      destinationDirectory.set(archiveDirectory)
      isPreserveFileTimestamps = false
      isReproducibleFileOrder = true
      if (this is Tar) compression = Compression.GZIP
      from(nativeCompile) {
        include(if (currentOs == Os.WINDOWS) "ktfmt.exe" else "ktfmt")
        into(nativeImageArchiveBaseName)
        filePermissions { unix("rwxr-xr-x") }
      }
    }

val checksum =
    tasks.register<Checksum>("nativeImageChecksum") {
      description = "Generates the SHA-256 checksum of the native image release archive"
      inputFiles.setFrom(archive.flatMap { it.archiveFile })
      outputDirectory.set(layout.buildDirectory.dir("checksums/nativeImage"))
      checksumAlgorithm.set(Checksum.Algorithm.SHA256)
    }

signing {
  val key = signingKey.orNull
  val password = signingPassword.orNull
  if (!key.isNullOrBlank() && !password.isNullOrBlank()) {
    useInMemoryPgpKeys(signingKeyId.orNull, key, password)
    sign(archive.get())
  }
}

tasks.register<Sync>("nativeImageArtifacts") {
  group = "build"
  description = "Builds and signs the native image release archive and its SHA-256 checksum"
  /**
   * We can't use `signTask` as a task provider because it may not be registered (if the signing is
   * not configured). Therefore, we have to manually wire the dependency between `signTask.map {
   * it.signatureFiles }` and `signTask`.
   */
  val signTask = archive.signTask()
  val signatures = files(signTask.map { it.signatureFiles }).builtBy(signTask)
  from(archive, checksum, signatures)
  into(layout.buildDirectory.dir("artifacts"))
}

tasks.register<NativeImageSmokeTestTask>("nativeImageSmokeTest") {
  group = "verification"
  description = "Runs the Native Image binary against the project sources"
  dependsOn(nativeCompile)

  binary =
      layout.buildDirectory.file(
          "native/nativeCompile/" + if (currentOs == Os.WINDOWS) "ktfmt.exe" else "ktfmt",
      )
  sources = layout.projectDirectory.dir("src")
  report = layout.buildDirectory.file("reports/native-image/smoke-test.txt")
}

val generateNativeImageAgentFilter =
    tasks.register<GenerateNativeImageAgentFilterTask>("generateNativeImageAgentFilter") {
      description =
          "Generates tracing-agent class filter rules for Native Image metadata collection"
      val testSourceSet = sourceSets.named("test")
      testClassesDirs.from(testSourceSet.map { it.output.classesDirs })
      outputFile = layout.buildDirectory.file("native/agent-filters/exclude-tests-filter.json")
    }

val traceNativeImageCli =
    tasks.register<JavaExec>("traceNativeImageCli") {
      group = "verification"
      description =
          "Runs the ktfmt CLI under the GraalVM tracing agent to collect reachability metadata"
      dependsOn(generateNativeImageAgentFilter)

      mainClass = "org.jetbrains.kotlinx.ktfmt.cli.Main"
      classpath(
          tasks.named<Jar>("jar").flatMap { it.archiveFile },
          configurations.named("runtimeClasspath"),
          configurations.named("nativeImageClasspath"),
      )
      workingDir = layout.projectDirectory.asFile
      inputs.dir(layout.projectDirectory.dir("src")).withPathSensitivity(PathSensitivity.RELATIVE)
      args("--dry-run", "src")
    }

val traceNativeImageTests =
    tasks.register<Test>("traceNativeImageTests") {
      group = "verification"
      description =
          "Runs the ktfmt test suite under the GraalVM tracing agent to collect reachability metadata"
      dependsOn(generateNativeImageAgentFilter)

      val testSourceSet = sourceSets.named("test")
      testClassesDirs = files(testSourceSet.map { it.output.classesDirs })
      classpath =
          files(
              testSourceSet.map { it.runtimeClasspath },
              configurations.named("nativeImageClasspath"),
          )
    }

val mergedMetadataDir = layout.buildDirectory.dir("native/agent-merged")

val metadataCopy =
    tasks.named("metadataCopy") {
      dependsOn(traceNativeImageCli, traceNativeImageTests)
    }

tasks.register<FilterNativeImageMetadataTask>("updateNativeImageMetadata") {
  group = "verification"
  description =
      "Regenerates reachability-metadata.json using the GraalVM Native Image tracing agent"
  dependsOn(metadataCopy)

  mergedMetadataFile = mergedMetadataDir.map { it.file("reachability-metadata.json") }
  cliMetadataFile =
      layout.buildDirectory.file(
          "native/agent-output/traceNativeImageCli/reachability-metadata.json",
      )
  outputFile =
      nativeImageDir.file(
          "resources/META-INF/native-image/org/jetbrains/kotlinx/ktfmt/reachability-metadata.json",
      )
}

graalvmNative {
  agent {
    enabled = true
    defaultMode = "standard"
    builtinCallerFilter = true
    builtinHeuristicFilter = true
    callerFilterFiles.from(generateNativeImageAgentFilter.flatMap { it.outputFile })
    accessFilterFiles.from(generateNativeImageAgentFilter.flatMap { it.outputFile })
    tasksToInstrumentPredicate = Predicate { task ->
      task.name == "traceNativeImageCli" || task.name == "traceNativeImageTests"
    }
    metadataCopy {
      inputTaskNames.addAll("traceNativeImageCli", "traceNativeImageTests")
      outputDirectories.add(
          mergedMetadataDir.map {
            it.asFile.relativeTo(layout.projectDirectory.asFile).invariantSeparatorsPath
          },
      )
      mergeWithExisting = false
    }
  }

  binaries.named("main") {
    imageName = "ktfmt"
    mainClass = "org.jetbrains.kotlinx.ktfmt.cli.Main"
    classpath(
        files(
            nativeImageJar.flatMap { it.archiveFile },
            tasks.named<Jar>("jar").flatMap { it.archiveFile },
            configurations.getByName("compileClasspath"),
            configurations.getByName("runtimeClasspath"),
            configurations.getByName("nativeImageClasspath"),
        ),
    )
    buildArgs.addAll(
        "-O3",
        "-march=compatibility",
        "--no-fallback",
        "--future-defaults=all",
        "--link-at-build-time=org.jetbrains.kotlinx.ktfmt",
        "--add-opens=java.base/java.util=ALL-UNNAMED",
        "--color=always",
        "--gc=serial",
        "-H:+ReportExceptionStackTraces",
        "-H:-UseContainerSupport",
        "-R:+InstallSegfaultHandler",
        "-H:+UnlockExperimentalVMOptions",
        "-H:-ReduceImplicitExceptionStackTraceInformation",
        "-H:-UnlockExperimentalVMOptions",
        "-J--enable-native-access=ALL-UNNAMED",
        "-J--illegal-native-access=allow",
        "-J--sun-misc-unsafe-memory-access=allow",
    )

    buildArgs.addAll(
        linesFromFile("initialize-at-build-time.txt").map { lines ->
          lines.map { "--initialize-at-build-time=$it" }
        },
    )
    buildArgs.addAll(
        linesFromFile("initialize-at-run-time.txt").map { lines ->
          lines.map { "--initialize-at-run-time=$it" }
        },
    )

    if (currentOs != Os.WINDOWS) {
      buildArgs.add("--static-nolibc")
    }
  }
}

fun linesFromFile(fileName: String): Provider<List<String>> {
  val file = nativeImageDir.file(fileName)
  return providers.fileContents(file).asText.map { text ->
    text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
  }
}

fun TaskProvider<out AbstractArchiveTask>.signTask(): TaskCollection<Sign> {
  val signTaskName = "sign${name.replaceFirstChar { it.uppercase() }}"
  return tasks.withType<Sign>().named { it == signTaskName }
}
