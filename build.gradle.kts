plugins {
    kotlin("multiplatform") version "2.1.0"
    id("com.vanniktech.maven.publish") version "0.34.0"
}

group = if (System.getenv("JITPACK") == "true") "com.github.mdmrhjz" else "io.github.mdmrhjz"
version = "0.11.0"

repositories {
    mavenCentral()
}

kotlin {
    jvmToolchain(17)

    jvm()
    iosArm64()
    iosSimulatorArm64()
    macosArm64()
    linuxX64()
    mingwX64()
    js {
        browser()
        nodejs {
            testTask {
                useMocha {
                    timeout = "60s"
                }
            }
        }
    }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        browser()
        nodejs {
            testTask {
                useMocha { timeout = "60s" }
            }
        }
    }

    sourceSets {
        val commonTest by getting {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = false)

    val hasSigningKey = project.hasProperty("signingInMemoryKey") ||
            project.hasProperty("signing.keyId") ||
            !System.getenv("ORG_GRADLE_PROJECT_signingInMemoryKey").isNullOrBlank()
    if (hasSigningKey) {
        signAllPublications()
    }

    coordinates(group.toString(), "jsonlite", version.toString())

    pom {
        val repository = "https://github.com/mdmrhjz/jsonlite"
        name.set("jsonlite")
        description.set("Zero-dependency Kotlin Multiplatform JSON toolkit for parsing, path querying, joining, shaping, mutation, streaming, and Myers LCS diffing.")
        url.set(repository)

        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                distribution.set("repo")
            }
        }
        developers {
            developer {
                id.set("mdmrhjz")
                name.set("mdmrhjz")
                url.set("https://github.com/mdmrhjz")
            }
        }
        scm {
            url.set(repository)
            connection.set("scm:git:$repository.git")
            developerConnection.set("scm:git:ssh://git@github.com/mdmrhjz/jsonlite.git")
        }
    }
}
