// Automatic tests for Rector's own code (mod/java), run on the PC in a simulated Android (Robolectric).
// Run with tools/test.sh; tools/bundle.sh does that before every build.
plugins { id("com.android.application") version "9.4.0" }
android {
    namespace = "nl.magistermod.tests"
    compileSdk = 36
    defaultConfig { minSdk = 26; targetSdk = 36 }
    sourceSets["main"].java.srcDirs("../mod/java", "../mod/stubs")
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    testOptions.unitTests.isIncludeAndroidResources = true
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}
tasks.withType<Test>().configureEach {
    maxParallelForks = 1
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
