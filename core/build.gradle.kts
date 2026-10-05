import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

// Logique métier + accès aux API, sans UI : partagé par les applis (Android, Web) et le serveur (JVM).
plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKmpLibrary)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.kover)
}

kotlin {
    jvmToolchain(21)

    jvm()

    android {
        namespace = "com.dan.airbxl.core"
        compileSdk = 37
        minSdk = 26
    }

    @OptIn(ExperimentalWasmDsl::class)
    wasmJs { browser() }

    sourceSets {
        commonMain.dependencies {
            api(libs.ktor.client.core)
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
        // Intégration : vrai code réseau + parsing, HTTP simulé par les réponses enregistrées (testdata/api).
        jvmTest {
            resources.srcDir(rootProject.file("testdata"))
            dependencies {
                implementation(libs.ktor.client.mock)
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

kover {
    reports {
        verify {
            rule {
                minBound(80) // ne pas baisser pour faire passer un build
            }
        }
    }
}
