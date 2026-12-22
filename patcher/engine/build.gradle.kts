// The patch engine: plain Java, no Android APIs, so it runs on the phone (app) and on a PC (cli).
plugins { `java-library` }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
dependencies {
    api("io.github.reandroid:ARSCLib:1.4.0")
    api("com.android.tools.smali:smali:3.0.10")
    api("com.android.tools.smali:smali-baksmali:3.0.10")
    api("com.android.tools.build:apksig:9.5.3")
}
// flat copy of the dependency jars (+ sources) for quick javac builds outside Gradle
tasks.register<Copy>("flatLibs") {
    from(configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("flatlibs"))
}

// -PengineSnapshot: compile a frozen copy of the engine (build/engine-snapshot), used while other
// parts of the engine are being edited in parallel
if (project.hasProperty("engineSnapshot")) {
    sourceSets["main"].java.setSrcDirs(listOf(rootProject.file("build/engine-snapshot")))
}
