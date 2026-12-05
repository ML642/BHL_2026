plugins {
    `java-library`
}

group = "app.rubblemesh"
version = "1"

repositories {
    mavenCentral()
}

// Android (minSdk 26) consumes this jar: no records, no List.of, no java.util.HexFormat in main code.
tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
    options.encoding = "UTF-8"
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.11.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}
