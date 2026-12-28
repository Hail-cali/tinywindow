plugins {
    kotlin("jvm") version "1.9.24"
    application
}

repositories { mavenCentral() }

dependencies {
    implementation("io.github.hail-cali:tinywindow:0.1.0-SNAPSHOT")
    implementation("redis.clients:jedis:5.2.0")
}

application {
    mainClass.set("AdmissionKt")
    applicationDefaultJvmArgs = listOf("-Xms512m", "-Xmx512m")
}

tasks.register<JavaExec>("capacity") {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("CapacityKt")
}
