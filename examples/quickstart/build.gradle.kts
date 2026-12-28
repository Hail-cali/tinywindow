plugins {
    kotlin("jvm") version "1.9.24"
    application
}
repositories { mavenCentral() }
dependencies { implementation("io.github.hail-cali:tinywindow:0.1.0-SNAPSHOT") }
application { mainClass.set("MainKt") }
tasks.register<JavaExec>("javaDemo") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("JavaDemo")
}
