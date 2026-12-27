import java.util.Properties

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose)
}

// Kredensial opsional dibaca dari pita.local.properties (tidak pernah di-commit) atau environment.
val pitaProps = Properties().apply {
    val f = rootProject.file("pita.local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun cfg(key: String) = (pitaProps.getProperty(key) ?: System.getenv("PITA_" + key.uppercase().replace('.', '_')) ?: "").trim()

val generateConfig = tasks.register("generatePitaConfig") {
    val out = layout.buildDirectory.dir("generated/pitaConfig")
    val values = mapOf(
        "GOOGLE_DESKTOP_CLIENT_ID" to cfg("google.desktop.clientId"),
        "GOOGLE_DESKTOP_CLIENT_SECRET" to cfg("google.desktop.clientSecret"),
        "GOOGLE_ANDROID_ENABLED" to cfg("google.android.enabled"),
        "JAMENDO_CLIENT_ID" to cfg("jamendo.clientId"),
        "CONTACT_URL" to cfg("app.contactUrl"),
    )
    inputs.properties(values)
    outputs.dir(out)
    doLast {
        val f = out.get().file("app/pita/BuildConfig.kt").asFile
        f.parentFile.mkdirs()
        f.writeText("package app.pita\n\ninternal object BuildConfig {\n" +
            values.entries.joinToString("\n") { "    const val ${it.key} = \"${it.value.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")}\"" } + "\n}\n")
    }
}

kotlin {
    android {
        namespace = "app.pita.shared"
        compileSdk = libs.versions.compileSdk.get().toInt()
        minSdk = libs.versions.minSdk.get().toInt()
        androidResources { enable = true }
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    }
    jvm { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

    compilerOptions { freeCompilerArgs.addAll("-Xexpect-actual-classes", "-opt-in=kotlin.time.ExperimentalTime,kotlin.uuid.ExperimentalUuidApi,androidx.compose.foundation.ExperimentalFoundationApi,androidx.compose.foundation.layout.ExperimentalLayoutApi") }

    sourceSets {
        commonMain {
            kotlin.srcDir(generateConfig)
            dependencies {
                api("org.jetbrains.compose.runtime:runtime:${libs.versions.compose.get()}")
                api("org.jetbrains.compose.foundation:foundation:${libs.versions.compose.get()}")
                api("org.jetbrains.compose.ui:ui:${libs.versions.compose.get()}")
                api("org.jetbrains.compose.components:components-resources:${libs.versions.compose.get()}")
                api(libs.coroutines.core)
                api(libs.serialization.json)
                api(libs.datetime)
                api(libs.ktor.core)
                implementation(libs.ktor.okhttp)
                implementation(libs.ktor.negotiation)
                implementation(libs.ktor.encoding)
                implementation(libs.ktor.json)
                api(libs.innertubex)
                api(libs.coil.compose)
                implementation(libs.coil.ktor)
                api(libs.sqlite)
                implementation(libs.sqlite.bundled)
            }
        }
        androidMain.get().kotlin.srcDir("src/jvmAndAndroidMain/kotlin")
        jvmMain.get().kotlin.srcDir("src/jvmAndAndroidMain/kotlin")
        androidMain.dependencies {
            implementation(libs.coroutines.android)
            implementation(libs.activity.compose)
            implementation(libs.androidx.core)
            implementation(libs.media3.exoplayer)
            implementation(libs.media3.session)
            implementation(libs.media3.okhttp)
            implementation(libs.okhttp.tls)
            implementation(libs.play.auth)
        }
        jvmMain.dependencies {
            implementation(libs.coroutines.swing)
            implementation(libs.jna)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
            implementation(libs.ktor.mock)
        }
        jvmTest.dependencies {
            implementation("org.jetbrains.compose.ui:ui-test-junit4:${libs.versions.compose.get()}")
            implementation(compose.desktop.currentOs)
        }
    }
}

compose.resources { packageOfResClass = "app.pita.res"; publicResClass = true }

tasks.withType<Test>().configureEach {
    // ./gradlew :shared:jvmTest -Ppita.screens=1 merender layar ke shared/build/screens (butuh internet).
    providers.gradleProperty("pita.screens").orNull?.let { systemProperty("pita.screens", it) }
    providers.gradleProperty("pita.live").orNull?.let { systemProperty("pita.live", it) }
    systemProperty("pita.volume", "0")
    maxHeapSize = "1g"
}
