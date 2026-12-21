import java.util.HexFormat
import groovy.json.JsonSlurper
import java.security.MessageDigest

plugins {
    `java-library`
    `maven-publish`
    jacoco
}

group = "cn.lihongjie"
version = "1.0.0"
repositories { mavenCentral() }
java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
    withSourcesJar()
    withJavadocJar()
}
tasks.withType<JavaCompile>().configureEach {
    options.release.set(8)
    options.compilerArgs.add("-Xlint:-options")
    options.encoding = "UTF-8"
}
tasks.javadoc {
    options.encoding = "UTF-8"
    (options as StandardJavadocDocletOptions).addBooleanOption("Xdoclint:all,-missing", true)
}
dependencies {
    testImplementation(platform("org.junit:junit-bom:5.14.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.apache.pdfbox:pdfbox:3.0.8")
}

val os = when {
    System.getProperty("os.name").startsWith("Windows") -> "windows"
    System.getProperty("os.name").startsWith("Mac") -> "macos"
    System.getProperty("os.name") == "Linux" -> "linux"
    else -> error("Unsupported OS")
}
val arch = when (System.getProperty("os.arch")) {
    "amd64", "x86_64" -> "x86_64"
    "aarch64", "arm64" -> "aarch64"
    else -> error("Unsupported architecture")
}
// Cross-compilation is for packaging only. Run integration tests on the target JVM.
val mingw = providers.gradleProperty("mingw").isPresent
val platform = if (mingw) "windows-x86_64" else "$os-$arch"
val targetTriple = "x86_64-pc-windows-gnu"
val release = providers.gradleProperty("release").isPresent
val profile = if (release) "release" else "debug"
val libName = if (mingw) "typst_java.dll" else System.mapLibraryName("typst_java")
val staging = layout.buildDirectory.dir("native/$profile/$platform")
val cargoMetadata = providers.exec {
    commandLine("cargo", "metadata", "--format-version", "1", "--no-deps", "--locked")
}.standardOutput.asText
val cargoBuild by tasks.registering(Exec::class) {
    commandLine("cargo", "build", "--locked", "-p", "typst-java")
    if (release) args("--release")
    if (mingw) args("--target", targetTriple)
    doLast {
        val target = (JsonSlurper().parseText(cargoMetadata.get()) as Map<*, *>)["target_directory"]
        val output = staging.get().file(libName).asFile
        val root = if (mingw) "$target/$targetTriple" else target
        file("$root/$profile/$libName").copyTo(output, overwrite = true)
        val hash = MessageDigest.getInstance("SHA-256").digest(output.readBytes())
        file("$output.sha256").writeText(HexFormat.of().formatHex(hash))
    }
}
val nativeJar by tasks.registering(Jar::class) {
    dependsOn(cargoBuild)
    archiveClassifier.set(platform)
    from(staging) { into("native/$platform") }
    from("native/notices") { into("META-INF/licenses") }
}
tasks.withType<Jar>().configureEach {
    from("LICENSE") { into("META-INF") }
}
tasks.assemble { dependsOn(nativeJar) }
publishing {
    publications.create<MavenPublication>("sdk") {
        from(components["java"])
        artifact(nativeJar)
        pom {
            name.set("typst-java")
            description.set("Java 8+ JNI bindings for Typst PDF, PNG and SVG rendering")
            url.set("https://github.com/lihongjie0209/typst-java")
            licenses {
                license {
                    name.set("MIT License")
                    url.set("https://opensource.org/license/mit")
                    distribution.set("repo")
                }
            }
            developers {
                developer {
                    id.set("lihongjie0209")
                    name.set("lihongjie0209")
                    url.set("https://github.com/lihongjie0209")
                }
            }
            scm {
                url.set("https://github.com/lihongjie0209/typst-java")
                connection.set("scm:git:https://github.com/lihongjie0209/typst-java.git")
                developerConnection.set("scm:git:ssh://git@github.com/lihongjie0209/typst-java.git")
            }
        }
    }
}
val rustTest by tasks.registering(Exec::class) {
    commandLine("cargo", "test", "--workspace", "--locked")
    if (release) args("--release")
}
tasks.test {
    useJUnitPlatform()
    exclude("**/*IT.class")
}
val integrationTest by tasks.registering(Test::class) {
    dependsOn(tasks.jar, nativeJar, tasks.testClasses)
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = files(sourceSets.test.get().output, tasks.jar, nativeJar, configurations.testRuntimeClasspath)
    useJUnitPlatform()
    include("**/*IT.class")
    jvmArgs("-Xcheck:jni", "-Xss4m")
    val font = providers.environmentVariable("TYPST_TEST_FONT").orElse("").get()
    inputs.property("testFont", font)
    environment("TYPST_TEST_FONT", font)
}
jacoco { toolVersion = "0.8.14" }
tasks.jacocoTestReport {
    dependsOn(tasks.test, integrationTest)
    executionData(integrationTest.get())
    reports { xml.required.set(true) }
}

tasks.jacocoTestCoverageVerification {
    dependsOn(tasks.test, integrationTest)
    executionData(integrationTest.get())
    violationRules {
        rule {
            limit {
                counter = "LINE"
                minimum = "0.90".toBigDecimal()
            }
            limit {
                counter = "BRANCH"
                minimum = "0.85".toBigDecimal()
            }
        }
    }
}
tasks.check { dependsOn(rustTest, tasks.jacocoTestReport, tasks.jacocoTestCoverageVerification) }

tasks.register<JavaExec>("benchmark") {
    dependsOn(tasks.jar, nativeJar, tasks.testClasses)
    classpath = integrationTest.get().classpath
    mainClass.set("io.typstjava.Benchmark")
    args(providers.gradleProperty("iterations").orElse("100").get())
}

val testJava = providers.gradleProperty("testJava").orElse("21").get().toInt()
tasks.withType<Test>().configureEach {
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(testJava))
    })
}
