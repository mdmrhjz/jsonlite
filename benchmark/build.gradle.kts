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
        implementation("com.github.mdmrhjz.jsonlite:jsonlite:$jsonliteTag")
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
    val label = if (jsonliteTag != null) "jsonlite-$jsonliteTag" else "jsonlite (local ${rootProject.version})"
    systemProperty("jsonlite.bench.label", label)
    jvmArgs(
        "-Xms1g",
        "-Xmx1g",
        "-XX:+UseG1GC",
        "-XX:+AlwaysPreTouch"
    )
    val benchArgs = mutableListOf<String>()
    (findProperty("benchDataDir") as String?)?.let { benchArgs += "--dataDir=$it" }
    (findProperty("benchOut") as String?)?.let { benchArgs += "--out=$it" }
    (findProperty("benchLabel") as String?)?.let { benchArgs += "--label=$it" }
    (findProperty("benchTargets") as String?)?.let { benchArgs += "--targets=$it" }
    (findProperty("benchProfiles") as String?)?.let { benchArgs += "--profiles=$it" }
    (findProperty("benchSuites") as String?)?.let { benchArgs += "--suites=$it" }
    (findProperty("benchWarmup") as String?)?.let { benchArgs += "--warmup=$it" }
    (findProperty("benchBatches") as String?)?.let { benchArgs += "--batches=$it" }
    if (benchArgs.isNotEmpty()) args(benchArgs)
}

tasks.register("benchAll") {
    group = "benchmark"
    description = "Runs consistent isolated-JVM multi-profile benchmarks across jsonlite versions and competitor libraries"
    dependsOn("classes")

    doLast {
        val isWin = System.getProperty("os.name").lowercase().contains("win")
        val gradleCmd = if (isWin) "gradlew.bat" else "./gradlew"
        val runTask = tasks.named<JavaExec>("run").get()
        val javaExe = runTask.javaLauncher.orNull?.executablePath?.asFile?.absolutePath
            ?: File(System.getProperty("java.home"), if (isWin) "bin/java.exe" else "bin/java").absolutePath
        val localClasspath = sourceSets.named("main").get().runtimeClasspath.asPath

        val tagsProp = findProperty("benchTags") as String?
        val tagsToTest = if (tagsProp != null) {
            tagsProp.split(",").map { it.trim() }.filter { it.isNotEmpty() && it != "none" }
        } else {
            listOf("v0.9.0", "v0.9.1", "v0.9.2", "v0.9.3")
        }
        val competitorsProp = findProperty("benchCompetitors") as String?
        val competitors = if (competitorsProp != null) {
            competitorsProp.split(",").map { it.trim() }.filter { it.isNotEmpty() && it != "none" }
        } else {
            listOf("jackson-map", "jackson-dto", "kotlinx-elem", "kotlinx-dto", "gson-map", "org-json")
        }
        val profilesProp = findProperty("benchProfiles") as String?
        val suitesProp = findProperty("benchSuites") as String?
        val warmupProp = findProperty("benchWarmup") as String?
        val batchesProp = findProperty("benchBatches") as String?

        val tempDir = layout.buildDirectory.dir("bench-data").get().asFile.apply { mkdirs() }
        listOf("tiny.json", "medium.json", "utf8.json", "telemetry.json", "orders.json").forEach {
            File(tempDir, it).delete()
        }
        val resultsFile = File(tempDir, "results.tsv").apply { delete() }
        val summaryFile = File(tempDir, "summary.md").apply { delete() }

        fun runProcess(cmd: List<String>, label: String) {
            println("\n>>> Benchmarking [$label] in an isolated JVM...")
            val proc = ProcessBuilder(cmd)
                .directory(rootDir)
                .redirectErrorStream(true)
                .start()
            proc.outputStream.close()
            proc.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { println(it) }
            }
            val exit = proc.waitFor()
            if (exit != 0) throw GradleException("Benchmark failed for $label (exit $exit)")
        }

        // Launch java directly for local code & competitors (zero nested Gradle daemon overhead)
        fun execLocalJvm(label: String, targetsArg: String) {
            val cmd = mutableListOf(
                javaExe,
                "-Xms1g",
                "-Xmx1g",
                "-XX:+UseG1GC",
                "-XX:+AlwaysPreTouch",
                "-cp",
                localClasspath,
                "jsonlite.benchmark.BenchmarkRunnerKt",
                "--dataDir=${tempDir.absolutePath}",
                "--out=${resultsFile.absolutePath}",
                "--label=$label",
                "--targets=$targetsArg"
            )
            if (profilesProp != null) cmd += "--profiles=$profilesProp"
            if (suitesProp != null) cmd += "--suites=$suitesProp"
            if (warmupProp != null) cmd += "--warmup=$warmupProp"
            if (batchesProp != null) cmd += "--batches=$batchesProp"
            runProcess(cmd, label)
        }

        // Historical JitPack tags need their own classpath, so use --no-daemon and no spaces/parens
        fun execHistoricalTag(tag: String) {
            val label = "jsonlite-$tag"
            val cmd = mutableListOf(
                File(rootDir, gradleCmd).absolutePath,
                ":benchmark:run",
                "--no-daemon",
                "--console=plain",
                "-PjsonliteTag=$tag",
                "-PbenchDataDir=${tempDir.absolutePath}",
                "-PbenchOut=${resultsFile.absolutePath}",
                "-PbenchLabel=$label",
                "-PbenchTargets=jsonlite"
            )
            if (profilesProp != null) cmd += "-PbenchProfiles=$profilesProp"
            if (suitesProp != null) cmd += "-PbenchSuites=$suitesProp"
            if (warmupProp != null) cmd += "-PbenchWarmup=$warmupProp"
            if (batchesProp != null) cmd += "-PbenchBatches=$batchesProp"
            runProcess(cmd, label)
        }

        // 1. Local jsonlite in its own clean JVM
        execLocalJvm("jsonlite (local)", "jsonlite")

        // 2. Each competitor in its own clean JVM
        for (competitor in competitors) {
            execLocalJvm(competitor, competitor)
        }

        // 3. Each historical JitPack tag in its own clean JVM
        for (tag in tagsToTest) {
            execHistoricalTag(tag)
        }

        // 4. Print & save unified Markdown comparison tables
        if (resultsFile.exists()) {
            val rows = resultsFile.readLines().filter { it.isNotBlank() }.map { it.split("\t") }
            val bySuite = rows.groupBy { it[0] }
            val report = buildString {
                appendLine("# Isolated-JVM Multi-Profile Benchmark Summary")
                appendLine()
                for ((suite, suiteRows) in bySuite) {
                    val hasMbps = suiteRows.any { it.size >= 6 && it[5] != "-" }
                    appendLine("### $suite")
                    if (hasMbps) {
                        appendLine("| Target | Median (µs/op) | Throughput (MB/s) | Alloc (KB/op) |")
                        appendLine("| :--- | ---: | ---: | ---: |")
                        for (r in suiteRows) {
                            val mbps = if (r.size >= 6) r[5] else "-"
                            appendLine("| ${r[2]} | ${r[3]} | $mbps | ${r[4]} |")
                        }
                    } else {
                        appendLine("| Target | Median (µs/op) | Alloc (KB/op) |")
                        appendLine("| :--- | ---: | ---: |")
                        for (r in suiteRows) {
                            appendLine("| ${r[2]} | ${r[3]} | ${r[4]} |")
                        }
                    }
                    appendLine()
                }
            }
            summaryFile.writeText(report, Charsets.UTF_8)
            println("\n==========================================================================")
            println(report)
            println("Saved Markdown report to: ${summaryFile.absolutePath}")
            println("==========================================================================")
        }
    }
}
