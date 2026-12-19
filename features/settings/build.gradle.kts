plugins {
    id("what.kmp.feature")
}

abstract class GenerateTechStackTask : DefaultTask() {
    @get:InputFile
    abstract val catalogFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val text = catalogFile.get().asFile.readText(Charsets.UTF_8)
        val versions = linkedMapOf<String, String>()
        val libraries = linkedMapOf<String, Triple<String, String, String>>() // alias -> (group, artifact, version)

        var section = ""
        for (rawLine in text.lines()) {
            val line = rawLine.substringBefore('#').trim()
            if (line.isBlank()) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.removeSurrounding("[", "]").trim()
                continue
            }
            val eqIdx = line.indexOf('=')
            if (eqIdx <= 0) continue
            val key = line.substring(0, eqIdx).trim()
            val value = line.substring(eqIdx + 1).trim()

            when (section) {
                "versions" -> {
                    val v = value.removeSurrounding("\"")
                    if (v.isNotBlank()) versions[key] = v
                }
                "libraries" -> {
                    val moduleMatch = Regex("""module\s*=\s*"([^":]+):([^"]+)"""").find(value)
                    val groupMatch = Regex("""group\s*=\s*"([^"]+)"""").find(value)
                    val nameMatch = Regex("""name\s*=\s*"([^"]+)"""").find(value)
                    val verRefMatch = Regex("""version\.ref\s*=\s*"([^"]+)"""").find(value)
                    val verMatch = Regex("""version\s*=\s*"([^"]+)"""").find(value)

                    val group = moduleMatch?.groupValues?.get(1) ?: groupMatch?.groupValues?.get(1) ?: continue
                    val artifact = moduleMatch?.groupValues?.get(2) ?: nameMatch?.groupValues?.get(1) ?: continue
                    val resolvedVer = verRefMatch?.groupValues?.get(1)?.let { versions[it] }
                        ?: verMatch?.groupValues?.get(1)
                        ?: continue

                    // Исключаем сборочные плагины и тестовые зависимости
                    val lowerKey = key.lowercase()
                    if (lowerKey.contains("gradleplugin") || lowerKey.contains("plugin") ||
                        lowerKey.contains("junit") || lowerKey.contains("espresso") ||
                        lowerKey.contains("test")
                    ) continue

                    libraries[key] = Triple(group, artifact, resolvedVer)
                }
            }
        }

        // Добавляем ключевые рантайм-платформы из [versions], которые не идут как отдельная library-строка
        val entries = buildList {
            versions["kotlin"]?.let { add(Triple("kotlin", "org.jetbrains.kotlin:kotlin-stdlib", it)) }
            versions["compose-multiplatform"]?.let { add(Triple("compose-multiplatform", "org.jetbrains.compose:compose-multiplatform", it)) }
            libraries.forEach { (alias, triple) ->
                add(Triple(alias, "${triple.first}:${triple.second}", triple.third))
            }
        }
            .distinctBy { it.second }
            .sortedBy { it.second }

        fun String.escapeKt() = replace("\\", "\\\\").replace("\"", "\\\"")

        val outFile = outputDir.get().asFile
            .resolve("app/what/schedule/features/settings/generated/GeneratedTechStack.kt")
        outFile.parentFile.mkdirs()

        val sb = StringBuilder()
        sb.appendLine("package app.what.schedule.features.settings.generated")
        sb.appendLine()
        sb.appendLine("data class GeneratedLibraryEntry(")
        sb.appendLine("    val alias: String,")
        sb.appendLine("    val coordinate: String,")
        sb.appendLine("    val version: String")
        sb.appendLine(")")
        sb.appendLine()
        sb.appendLine("object GeneratedTechStack {")
        sb.appendLine("    val libraries: List<GeneratedLibraryEntry> = listOf(")
        entries.forEachIndexed { idx, (alias, coord, ver) ->
            val comma = if (idx < entries.lastIndex) "," else ""
            sb.appendLine("        GeneratedLibraryEntry(\"${alias.escapeKt()}\", \"${coord.escapeKt()}\", \"${ver.escapeKt()}\")$comma")
        }
        sb.appendLine("    )")
        sb.appendLine("}")
        outFile.writeText(sb.toString(), Charsets.UTF_8)
    }
}

val generatedTechStackDir = layout.buildDirectory.dir("generated/techStack/commonMain/kotlin")

val generateTechStack = tasks.register<GenerateTechStackTask>("generateTechStack") {
    catalogFile.set(rootProject.layout.projectDirectory.file("gradle/libs.versions.toml"))
    outputDir.set(generatedTechStackDir)
}

kotlin {
    sourceSets {
        commonMain {
            kotlin.srcDir(generatedTechStackDir)
            dependencies {
                implementation(libs.foundation.delivery)
                implementation(libs.foundation.theming)
                implementation(libs.foundation.auth)
                implementation(project(":features:onboarding"))
            }
        }
    }
}

tasks.matching { it.name.startsWith("compile") }.configureEach {
    dependsOn(generateTechStack)
}

android {
    namespace = "app.what.features.settings"
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }
}
