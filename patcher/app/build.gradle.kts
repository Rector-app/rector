import java.util.Properties

plugins { id("com.android.application") }

// release key of the installer itself (~/.config/rector, outside the repo); debug key otherwise
val relProps = Properties().apply {
    val f = file(System.getProperty("user.home") + "/.config/rector/patcher-release.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "io.github.rector_app.patcher"
    compileSdk = 36
    defaultConfig {
        applicationId = "io.github.rector_app.patcher"
        minSdk = 26
        targetSdk = 36
        // like Rector's bundles: versionCode = major * 1000000 + minor * 1000 + test (1.2 -> 1002000,
        // test build 1.2.1 -> 1002001; public releases are major.minor only). 1.0 and 1.1 were 1000 and 1001.
        versionCode = 1003000
        versionName = "1.3"
    }
    signingConfigs {
        if (relProps.containsKey("storeFile")) create("release") {
            storeFile = file(relProps.getProperty("storeFile"))
            storePassword = relProps.getProperty("storePassword")
            keyAlias = relProps.getProperty("keyAlias")
            keyPassword = relProps.getProperty("keyPassword")
        }
    }
    // the licence texts shown under Instellingen: the same files as in the public repo
    sourceSets["main"].assets.srcDir("build/generated/legal")
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    packaging {
        resources.excludes += listOf("META-INF/*.version", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES", "**/*.g", "**/*.stg", "**/*.tokens")
    }
}

dependencies {
    implementation(project(":engine")) {
        // build-time parts of smali's dependencies (the ANTLR tool, templates, CLI parsing)
        exclude(group = "org.antlr", module = "antlr")
        exclude(group = "org.antlr", module = "ST4")
        exclude(group = "org.antlr", module = "stringtemplate")
        exclude(group = "antlr", module = "antlr")
        exclude(group = "com.beust", module = "jcommander")
    }
    // List.copyOf & co. in the engine on Android 8-10
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
}

// LICENSE in the app: the short notice, then the licence in Dutch and in English (all from public/)
val copyLegal by tasks.registering {
    val pub = rootProject.file("public").takeIf { it.isDirectory } ?: rootProject.file("..")   // (public repo: the top folder)
    val out = layout.projectDirectory.dir("build/generated/legal").asFile
    val parts = listOf("NOTICE", "LICENSE.nl", "LICENSE").map { pub.resolve(it) }
    val notices = pub.resolve("THIRD_PARTY_NOTICES")
    inputs.files(parts + notices)
    outputs.dir(out)
    doLast {
        out.mkdirs()
        out.resolve("LICENSE").writeText(parts.joinToString("\n\n") { it.readText().trim() } + "\n")
        notices.copyTo(out.resolve("THIRD_PARTY_NOTICES"), overwrite = true)
    }
}
tasks.named("preBuild") { dependsOn(copyLegal) }
