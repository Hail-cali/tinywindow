import java.io.File

plugins {
    kotlin("jvm") version "1.9.24"
    `java-library`
    `maven-publish`
    signing
}

group = "io.github.hail-cali"
version = "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")
    testImplementation(kotlin("test"))
    testImplementation("org.springframework:spring-context:6.2.19")
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// --- Platform detection ---

val currentOs: String = when {
    org.gradle.internal.os.OperatingSystem.current().isMacOsX -> "darwin"
    org.gradle.internal.os.OperatingSystem.current().isWindows -> "windows"
    else -> "linux"
}

val currentArch: String = when (System.getProperty("os.arch")) {
    "amd64", "x86_64" -> "amd64"
    "aarch64", "arm64" -> "aarch64"
    else -> System.getProperty("os.arch")
}

val platformClassifier = "$currentOs-$currentArch"

tasks.test {
    useJUnitPlatform()
    jvmArgs("--add-opens", "java.base/java.lang=ALL-UNNAMED")
    systemProperty("java.library.path", layout.buildDirectory.dir("natives/$platformClassifier").get().asFile.absolutePath)
}

// --- Native library build via CMake ---

val nativeDir = layout.buildDirectory.dir("natives")
val platformNativeDir = layout.buildDirectory.dir("natives/$platformClassifier")
val coreDir = rootProject.layout.projectDirectory.dir("../core")

val cmakeConfigure by tasks.registering(Exec::class) {
    group = "native"
    description = "Configure CMake build for tinywindow core"
    workingDir = layout.buildDirectory.dir("cmake-build").get().asFile
    doFirst { workingDir.mkdirs() }
    commandLine("cmake",
        "-DCMAKE_BUILD_TYPE=Release",
        coreDir.asFile.absolutePath
    )
}

val cmakeBuild by tasks.registering(Exec::class) {
    group = "native"
    description = "Build tinywindow native library"
    dependsOn(cmakeConfigure)
    workingDir = layout.buildDirectory.dir("cmake-build").get().asFile
    commandLine("cmake", "--build", ".", "--parallel")
    doLast {
        val nDir = platformNativeDir.get().asFile
        nDir.mkdirs()
        workingDir.listFiles()?.filter {
            it.name.endsWith(".so") || it.name.endsWith(".dylib") || it.name.endsWith(".dll")
        }?.forEach { it.copyTo(File(nDir, it.name), overwrite = true) }
    }
}

// --- JNI header generation ---

val jniDir = layout.projectDirectory.dir("src/main/c")

val compileJni by tasks.registering(Exec::class) {
    group = "native"
    description = "Compile JNI bridge"
    dependsOn(cmakeBuild)
    val javaHome = System.getProperty("java.home") ?: System.getenv("JAVA_HOME") ?: "/usr/lib/jvm/default"
    val outputLib = when (currentOs) {
        "darwin" -> "libtinywindow_jni.dylib"
        "windows" -> "tinywindow_jni.dll"
        else -> "libtinywindow_jni.so"
    }
    val nDir = platformNativeDir.get().asFile
    doFirst { nDir.mkdirs() }

    val cmakeBuildDir = layout.buildDirectory.dir("cmake-build").get().asFile.absolutePath
    val osInclude = if (currentOs == "darwin") "darwin" else "linux"
    commandLine("cc", "-shared", "-fPIC", "-O2", "-pthread",
        "-I", "${coreDir.asFile.absolutePath}/include",
        "-I", "$javaHome/include",
        "-I", "$javaHome/include/$osInclude",
        jniDir.file("tinywindow_jni.c").asFile.absolutePath,
        "$cmakeBuildDir/libtinywindow.a",
        "-lm",
        "-o", "${nDir.absolutePath}/$outputLib"
    )
}

tasks.named("compileKotlin") {
    dependsOn(compileJni)
}

// Include native libs in JAR (preserves native/{os}-{arch}/ structure)
tasks.named<Jar>("jar") {
    from(nativeDir) {
        into("native")
    }
}

kotlin {
    jvmToolchain(17)
}

java {
    withSourcesJar()
    withJavadocJar()
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            pom {
                name.set("tinywindow")
                description.set("Time-windowed probabilistic frequency counting for JVM")
                url.set("https://github.com/Hail-cali/tinywindow")
                licenses {
                    license {
                        name.set("Apache License 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0")
                    }
                }
                developers {
                    developer {
                        id.set("hail-cali")
                        name.set("Hail Yong")
                    }
                }
                scm {
                    connection.set("scm:git:git://github.com/Hail-cali/tinywindow.git")
                    developerConnection.set("scm:git:ssh://github.com:Hail-cali/tinywindow.git")
                    url.set("https://github.com/Hail-cali/tinywindow")
                }
            }
        }
    }

    repositories {
        maven {
            name = "OSSRH"
            val releasesUrl = uri("https://s01.oss.sonatype.org/service/local/staging/deploy/maven2/")
            val snapshotsUrl = uri("https://s01.oss.sonatype.org/content/repositories/snapshots/")
            url = if (version.toString().endsWith("SNAPSHOT")) snapshotsUrl else releasesUrl

            credentials {
                username = findProperty("ossrhUsername") as String? ?: ""
                password = findProperty("ossrhPassword") as String? ?: ""
            }
        }
    }
}

signing {
    sign(publishing.publications["maven"])
}
