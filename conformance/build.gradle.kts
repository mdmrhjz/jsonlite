import org.gradle.api.tasks.testing.AbstractTestTask

plugins {
    kotlin("multiplatform")
}

repositories {
    mavenCentral()
}

// Conformance directories (single source of truth)
val fixturesDir = layout.projectDirectory.dir("jsontestsuite")
val parsingFixturesDir = fixturesDir.dir("test_parsing")
val transformFixturesDir = fixturesDir.dir("test_transform")
val generatedFixturesDir = layout.buildDirectory.dir("generated/jsontestsuite/commonTest/kotlin")
val reportDir = layout.buildDirectory.dir("reports/jsontestsuite")

kotlin {
    jvmToolchain(17)

    jvm()
    iosArm64()
    iosSimulatorArm64()
    macosArm64()
    linuxX64()
    mingwX64()
    js {
        nodejs {
            testTask { useMocha { timeout = "120s" } }
        }
    }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        nodejs {
            testTask { useMocha { timeout = "120s" } }
        }
    }

    sourceSets {
        val commonMain by getting { dependencies { implementation(project(":")) } }
        val commonTest by getting { dependencies { implementation(kotlin("test")) } }
    }
}

tasks.withType<AbstractTestTask>().configureEach {
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }
}

val jvmMain = kotlin.jvm().compilations.getByName("main")
val jvmRuntimeCp = files(jvmMain.output.allOutputs, configurations.named("jvmRuntimeClasspath"))

val generateJsonTestSuiteFixtures by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Generates KMP commonTest fixtures from JSONTestSuite."
    classpath(jvmRuntimeCp)
    mainClass.set("jsonlite.GenerateJsonTestSuiteFixtures")
    inputs.dir(fixturesDir).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(generatedFixturesDir)
    args(
        parsingFixturesDir.asFile.absolutePath,
        transformFixturesDir.asFile.absolutePath,
        generatedFixturesDir.get().asFile.absolutePath
    )
}

kotlin.sourceSets.named("commonTest") {
    kotlin.srcDir(generateJsonTestSuiteFixtures.map { generatedFixturesDir.get() })
}

tasks.register<JavaExec>("generateReport") {
    group = "verification"
    description = "Generates JSONTestSuite HTML conformance reports."
    classpath(jvmRuntimeCp)
    mainClass.set("jsonlite.ConformanceReportGenerator")
    inputs.dir(parsingFixturesDir).withPathSensitivity(PathSensitivity.RELATIVE)
    val customOut = providers.gradleProperty("reportOut").orNull
    val reportAll = providers.gradleProperty("reportAll").orNull == "true"
    val outputDir = customOut?.let { layout.projectDirectory.dir(it) } ?: reportDir.get()
    outputs.dir(outputDir)
    args(buildList {
        add(parsingFixturesDir.asFile.absolutePath)
        add(outputDir.asFile.absolutePath)
        if (reportAll) add("--all")
    })
}
