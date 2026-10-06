import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import java.util.Properties

// Logique métier + accès aux API, sans UI : partagé par les applis (Android, Web) et le serveur (JVM).
plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKmpLibrary)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.kover)
}

/**
 * Traductions : i18n/messages_{fr,nl,en}.properties (racine du dépôt) → code Kotlin généré.
 *
 * Pourquoi générer du code plutôt que lire les .properties à l'exécution : les mêmes textes servent
 * sur Android, dans le navigateur (Wasm, où java.util.Properties n'existe pas) et sur le serveur.
 * Une seule source, des fichiers éditables par un traducteur, et des garanties au build :
 *  - les 3 langues ont exactement les mêmes clés ;
 *  - chaque traduction contient les mêmes {0}, {1}… que le français ;
 *  - chaque clé devient une constante (K.ADVICE_RAIN) : une faute de frappe ne compile pas.
 */
abstract class GenerateMessages : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val langs = listOf("fr", "nl", "en") // fr = référence
        val messages = langs.associateWith { lang ->
            val file = sourceDir.file("messages_$lang.properties").get().asFile
            Properties().apply { file.reader(Charsets.UTF_8).use { load(it) } }
                .entries.associate { (k, v) -> k.toString() to v.toString() }
        }
        val reference = messages.getValue("fr")
        val placeholders = Regex("""\{\d+}""")
        val errors = mutableListOf<String>()
        for (lang in langs.drop(1)) {
            val m = messages.getValue(lang)
            (reference.keys - m.keys).sorted().forEach { errors += "messages_$lang : clé manquante « $it »" }
            (m.keys - reference.keys).sorted().forEach { errors += "messages_$lang : clé inconnue « $it » (absente du français)" }
            for (key in reference.keys intersect m.keys) {
                val expected = placeholders.findAll(reference.getValue(key)).map { it.value }.toSortedSet()
                val actual = placeholders.findAll(m.getValue(key)).map { it.value }.toSortedSet()
                if (expected != actual) errors += "messages_$lang : « $key » a $actual au lieu de $expected"
            }
        }
        if (errors.isNotEmpty()) throw GradleException("Traductions incohérentes :\n" + errors.joinToString("\n"))

        fun lit(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
            .replace("\n", "\\n") + "\""
        val keys = reference.keys.sorted()
        val out = buildString {
            appendLine("// GÉNÉRÉ par la tâche :core:generateMessages depuis i18n/messages_*.properties — NE PAS MODIFIER.")
            appendLine("package com.dan.airbxl.i18n")
            appendLine()
            appendLine("/** Clés des textes (voir i18n/messages_fr.properties pour le texte de référence). */")
            appendLine("object K {")
            keys.forEach { k ->
                appendLine("    /** ${reference.getValue(k).take(80).replace("*/", "* /").replace("\n", " ")} */")
                appendLine("    const val ${k.uppercase().replace('.', '_').replace('-', '_')} = ${lit(k)}")
            }
            appendLine("}")
            for (lang in langs) {
                appendLine()
                appendLine("internal val messages${lang.replaceFirstChar { it.uppercase() }}: Map<String, String> = mapOf(")
                keys.forEach { k -> appendLine("    ${lit(k)} to ${lit(messages.getValue(lang).getValue(k))},") }
                appendLine(")")
            }
        }
        val target = outputDir.file("com/dan/airbxl/i18n/Messages.kt").get().asFile
        target.parentFile.mkdirs()
        target.writeText(out)
    }
}

val generateMessages by tasks.registering(GenerateMessages::class) {
    sourceDir = rootProject.layout.projectDirectory.dir("i18n")
    outputDir = layout.buildDirectory.dir("generated/i18n")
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
        commonMain {
            kotlin.srcDir(generateMessages)
        }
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
