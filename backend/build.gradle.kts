plugins {
    java
    id("org.springframework.boot") version "3.5.16"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "app.rubblemesh"
version = "1"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

repositories {
    mavenCentral()
}

// Key generation lives in its own source set so the HQ server never has rescuer key material on its classpath.
val keygen: SourceSet by sourceSets.creating

/** One pinned Tink version for the whole project; android/app/build.gradle.kts pins the same one. */
val tinkVersion = "1.24.0"

dependencies {
    implementation("app.rubblemesh:protocol")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    // AI analysis tab (SPEC §14): HQ-side only, needs ANTHROPIC_API_KEY and internet; everything else works without it.
    implementation("com.anthropic:anthropic-java:3.16.0")
    runtimeOnly("com.h2database:h2")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    "keygenImplementation"("com.google.crypto.tink:tink:$tinkVersion")
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<JavaExec>("generateKeys") {
    group = "rubblemesh"
    description = "Writes keys/public (commit) and keys/private/rescuer_bundle.json (never commit). Run once per team."
    classpath = keygen.runtimeClasspath
    mainClass.set("app.rubblemesh.keygen.GenerateKeys")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    args(rootDir.resolve("../keys").absolutePath)
}
