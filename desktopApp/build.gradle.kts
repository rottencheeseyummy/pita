import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose)
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation(libs.coroutines.swing)

}

// Mesin audio Windows (WinRT MediaPlayer + SMTC) ditulis dalam Rust. Hasil build disalin ke resources.
val nativeDir = rootProject.file("native")
val buildNative = tasks.register<Exec>("buildNative") {
    workingDir = nativeDir
    commandLine("cargo", "+stable-x86_64-pc-windows-gnu", "build", "--release")
    // Tanpa ini DLL memuat jalur folder pengguna komputer yang membangunnya.
    environment("RUSTFLAGS", "--remap-path-prefix=${System.getProperty("user.home")}=~")
    inputs.files(fileTree(nativeDir) { include("src/**", "Cargo.toml", "Cargo.lock") })
    outputs.file(File(nativeDir, "target/release/pita_engine.dll"))
}
val copyNative = tasks.register<Copy>("copyNative") {
    dependsOn(buildNative)
    from(File(nativeDir, "target/release/pita_engine.dll"))
    into(layout.projectDirectory.dir("appResources/windows-x64"))
}
// Tanpa Rust, DLL yang sudah ada di appResources dipakai apa adanya.
val hasCargo = System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, "cargo.exe").exists() }
if (hasCargo) tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(copyNative) }

compose.desktop {
    application {
        mainClass = "app.pita.desktop.MainKt"
        jvmArgs += listOf("-Xms48m", "-Xmx384m", "-XX:+UseSerialGC", "-XX:MinHeapFreeRatio=10", "-XX:MaxHeapFreeRatio=25", "-Dfile.encoding=UTF-8")
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "Pita"
            packageVersion = "1.0.0"
            description = "Pita - pemutar musik"
            vendor = "Pita"
            modules("java.net.http", "jdk.crypto.ec", "jdk.httpserver", "java.sql", "jdk.unsupported", "java.naming")
            appResourcesRootDir.set(project.layout.projectDirectory.dir("appResources"))
            windows {
                iconFile.set(project.file("icon.ico"))
                menu = true
                shortcut = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "6f3b0f7e-0f0c-4d2a-9f55-2d3a7f6f1c11"
            }
        }
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}
