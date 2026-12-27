plugins {
    kotlin("jvm")
}

dependencies {
    // Android supplies org.json at runtime; the host verifier uses the matching JSON API.
    compileOnly("org.json:json:20250517")
    testImplementation("org.json:json:20250517")
    testImplementation(platform("org.junit:junit-bom:5.11.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
