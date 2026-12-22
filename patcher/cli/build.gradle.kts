// PC command line for the engine (testing): uses java.awt for the icons, so it is not part of the app.
plugins { application }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
dependencies { implementation(project(":engine")) }
application { mainClass.set("io.github.rector_app.cli.Main") }
