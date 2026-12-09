plugins {
    kotlin("jvm")
    kotlin("plugin.serialization") version "2.1.0"
    application
}

repositories {
    mavenCentral()
    maven("https://jitpack.io")
}

kotlin {
    jvmToolchain(17)
}

val jsonliteTag = findProperty("jsonliteTag") as String?

dependencies {
    if (jsonliteTag != null) {
        implementation("com.github.mdmrhjz:jsonlite:$jsonliteTag")
    } else {
        implementation(project(":"))
    }

    // Competitor libraries (strictly isolated to :benchmark)
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.18.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.json:json:20240303")
}

application {
    mainClass.set("jsonlite.benchmark.BenchmarkRunnerKt")
}

tasks.named<JavaExec>("run") {
    val label = if (jsonliteTag != null) "jsonlite ($jsonliteTag)" else "jsonlite (local ${rootProject.version})"
    systemProperty("jsonlite.bench.label", label)
    jvmArgs(
        "-Xms1g",
        "-Xmx1g",
        "-XX:+UseG1GC",
        "-XX:+AlwaysPreTouch"
    )
}

tasks.register("benchAll") {
    group = "benchmark"
    description = "Runs consistent isolated-JVM benchmarks across jsonlite versions and competitor libraries"

    doLast {
        val gradleCmd = if (System.getProperty("os.name").lowercase().contains("win")) "gradlew.bat" else "./gradlew"
        val tagsToTest = listOf("v0.9.0", "v0.9.1", "v0.9.2")
        val tempDir = layout.buildDirectory.dir("bench-data").get().asFile.apply { mkdirs() }
        val resultsFile = File(tempDir, "results.tsv").apply { delete() }

        fun execBench(label: String, tag: String?, targetsArg: String) {
            println("\n>>> Benchmarking [$label] in an isolated JVM...")
            val cmd = mutableListOf(
                File(rootDir, gradleCmd).absolutePath,
                ":benchmark:run",
                "--quiet",
                "--args=--dataDir=${tempDir.absolutePath} --out=${resultsFile.absolutePath} --label=$label --targets=$targetsArg"
            )
            if (tag != null) cmd.add("-PjsonliteTag=$tag")
            val proc = ProcessBuilder(cmd).directory(rootDir).inheritIO().start()
            val exit = proc.waitFor()
            if (exit != 0) throw GradleException("Benchmark failed for $label (exit $exit)")
        }

        // 1. Generate payload once & benchmark current local code in its own isolated JVM
        execBench("current", null, "jsonlite")

        // 2. Benchmark each competitor library in its own isolated JVM
        for (competitor in listOf("jackson-map", "jackson-dto", "kotlinx-elem", "kotlinx-dto", "gson-map", "org-json")) {
            execBench(competitor, null, competitor)
        }

        // 3. Benchmark each historical JitPack tag in its own clean JVM
        for (tag in tagsToTest) {
            execBench(tag, tag, "jsonlite")
        }
    }
}
