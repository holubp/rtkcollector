import java.util.Properties
import java.util.zip.ZipFile
import java.time.Instant
import org.gradle.api.GradleException

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

fun localSdkDir(): File? {
    val localProperties = rootProject.file("local.properties")
    if (localProperties.isFile) {
        val properties = Properties()
        localProperties.inputStream().use(properties::load)
        properties.getProperty("sdk.dir")
            ?.takeIf { it.isNotBlank() }
            ?.let { return file(it) }
    }
    return sequenceOf("ANDROID_HOME", "ANDROID_SDK_ROOT")
        .mapNotNull { System.getenv(it)?.takeIf(String::isNotBlank) }
        .map(::file)
        .firstOrNull { it.isDirectory }
}

val rtklibNativeBuildAvailable = localSdkDir()
    ?.resolve("ndk")
    ?.listFiles()
    ?.any { it.resolve("source.properties").isFile }
    ?: false
val rtklibNativeReleaseTaskNames = setOf(
    "assembleGooglePlayRelease",
    "bundleGooglePlayRelease",
    "validateGooglePlayReleaseBuildInputs",
    "validateGooglePlayReleaseBundle",
)
val appCompileSdkVersion = 36
val rtklibNativeReleaseRequested = gradle.startParameter.taskNames.any { taskName ->
    taskName.substringAfterLast(":") in rtklibNativeReleaseTaskNames
}

if (rtklibNativeReleaseRequested && !rtklibNativeBuildAvailable) {
    throw GradleException(
        "Release builds require Android NDK so librtkcollector_rtklib.so is packaged. " +
            "Install an Android NDK in Android Studio/SDK Manager before building a Google Play release.",
    )
}

android {
    namespace = "org.rtkcollector.app"
    compileSdk = appCompileSdkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "org.rtkcollector.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 22
        versionName = "1.0"

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // Robolectric resolves Android runtimes separately from Gradle's mavenCentral().
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
        }
    }

    if (rtklibNativeBuildAvailable) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
            }
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    buildTypes {
        release {
            ndk {
                debugSymbolLevel = "FULL"
            }
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("googlePlay") {
            dimension = "distribution"
        }
        create("sideload") {
            dimension = "distribution"
        }
    }
}

val buildIdentityDir = layout.buildDirectory.dir("generated/rtk-build-identity")
val identityLabel = providers.environmentVariable("RTK_BUILD_LABEL").orElse("")
val identitySha = providers.environmentVariable("RTK_BUILD_SHA").orElse("")
val identityUtc = providers.environmentVariable("RTK_BUILD_UTC").orElse("")
val generateBuildIdentity = tasks.register("generateBuildIdentity") {
    inputs.property("label", identityLabel)
    inputs.property("sha", identitySha)
    inputs.property("utc", identityUtc)
    outputs.dir(buildIdentityDir)
    doLast {
        val directory = buildIdentityDir.get().asFile
        directory.mkdirs()
        val output = directory.resolve("rtk-build.json")
        val label = identityLabel.get()
        val sha = identitySha.get()
        val utc = identityUtc.get()
        if (listOf(label, sha, utc).all { it.isEmpty() }) {
            output.delete()
        } else {
            require(label.matches(Regex("(?:development|1\\.0(?:-RC[1-9][0-9]*)?)")))
            require(sha.matches(Regex("[0-9a-f]{40}")))
            require(utc.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z")))
            require(Instant.parse(utc).toString() == utc)
            output.writeText("""{"label":"$label","revision":"$sha","utc":"$utc"}""")
        }
    }
}
android.sourceSets.getByName("main").assets.srcDir(buildIdentityDir)
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach {
    dependsOn(generateBuildIdentity)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.05.00"))
    implementation("androidx.activity:activity-compose:1.12.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation(project(":core:capture"))
    implementation(project(":core:correction"))
    implementation(project(":core:quality"))
    implementation(project(":core:session"))
    implementation(project(":core:transport"))
    implementation(project(":core:workflow"))
    implementation(project(":core:rtklib"))
    implementation(project(":receiver:api"))
    implementation(project(":receiver:unicore-n4"))
    implementation(project(":receiver:ublox-m8"))
    implementation(project(":core:solution"))
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation(platform("androidx.compose:compose-bom:2026.05.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation(kotlin("test-junit5"))
    testImplementation("org.junit.jupiter:junit-jupiter-api:5.14.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testRuntimeOnly("org.junit.jupiter:junit-jupiter-engine:5.14.1")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:5.14.1")
}

tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.register("unitTestClasses") {
    group = "build"
    description = "Compatibility alias for tools that request JVM-style unit test classes in the Android app module."
    dependsOn("compileSideloadDebugUnitTestKotlin", "compileSideloadDebugUnitTestJavaWithJavac", "processSideloadDebugUnitTestJavaRes")
}

tasks.register("androidTestClasses") {
    group = "build"
    description = "Compatibility alias for tools that request Android instrumentation test classes in the app module."
    dependsOn("compileSideloadDebugAndroidTestSources")
}

val termuxDebugUnitTestClasses = files(
    layout.buildDirectory.dir("intermediates/built_in_kotlinc/sideloadDebugUnitTest/compileSideloadDebugUnitTestKotlin/classes"),
    layout.buildDirectory.dir("intermediates/javac/sideloadDebugUnitTest/compileSideloadDebugUnitTestJavaWithJavac/classes"),
)
val termuxDebugMainClasses = files(
    layout.buildDirectory.dir("intermediates/built_in_kotlinc/sideloadDebug/compileSideloadDebugKotlin/classes"),
    layout.buildDirectory.dir("intermediates/javac/sideloadDebug/compileSideloadDebugJavaWithJavac/classes"),
    layout.buildDirectory.file("intermediates/compile_r_class_jar/sideloadDebug/generateSideloadDebugRFile/R.jar"),
    layout.buildDirectory.dir("intermediates/java_res/sideloadDebugUnitTest/processSideloadDebugUnitTestJavaRes/out"),
)
val termuxAndroidJar = localSdkDir()?.resolve("platforms/android-$appCompileSdkVersion/android.jar")

tasks.register<org.gradle.api.tasks.testing.Test>("termuxTestDebugUnitTest") {
    group = "verification"
    description = "Runs debug JVM tests from compiled classes without Android resource linking."
    dependsOn("unitTestClasses")
    doFirst {
        require(termuxAndroidJar?.isFile == true) {
            "Termux unit tests require the Android $appCompileSdkVersion platform android.jar."
        }
    }
    testClassesDirs = termuxDebugUnitTestClasses
    classpath = termuxDebugUnitTestClasses + termuxDebugMainClasses + files(provider {
        configurations.getByName("sideloadDebugUnitTestRuntimeClasspath")
            .incoming
            .artifactView {
                attributes.attribute(
                    org.gradle.api.attributes.Attribute.of("artifactType", String::class.java),
                    "android-classes-jar",
                )
                componentFilter { identifier ->
                    identifier !is org.gradle.api.artifacts.component.ProjectComponentIdentifier ||
                        identifier.projectPath != project.path
                }
            }
            .files
            .files
    }) + files(termuxAndroidJar)
    useJUnitPlatform()
    filter {
        excludeTestsMatching("org.rtkcollector.app.mocklocation.MockLocationPublisherTest")
        excludeTestsMatching("org.rtkcollector.app.ui.dashboard.DashboardServiceMapperTest")
        excludeTestsMatching("org.rtkcollector.app.ui.imports.SettingsImportIntentReaderTest")
        excludeTestsMatching("org.rtkcollector.app.profile.NtripProfileStoreSecurityTest")
        excludeTestsMatching("org.rtkcollector.app.profile.ActiveSelectionsStoreTest")
        excludeTestsMatching("org.rtkcollector.app.profile.FixedBaseHandoffRecreationTest")
        excludeTestsMatching("org.rtkcollector.app.profile.NtripSecretAvailabilityTest")
        excludeTestsMatching("org.rtkcollector.app.recording.ServiceNtripIntentParserTest")
        excludeTestsMatching("org.rtkcollector.app.alarms.AlarmSettingsStoreTest")
        excludeTestsMatching("org.rtkcollector.app.alarms.AlarmPlatformTest")
        excludeTestsMatching("org.rtkcollector.app.recording.RecordingAlarmServiceTest")
        excludeTestsMatching("org.rtkcollector.app.recording.MockGpsServiceTest")
        excludeTestsMatching("org.rtkcollector.app.recording.SafSolutionWriterIsolationTest")
        excludeTestsMatching("org.rtkcollector.app.ui.profiles.ReorderControlsTest")
        excludeTestsMatching("org.rtkcollector.app.ui.dashboard.HomeHeaderRenderTest")
        excludeTestsMatching("org.rtkcollector.app.ui.ntrip.NtripSwitchingRenderTest")
        excludeTestsMatching("org.rtkcollector.app.ui.profiles.SavedPasswordRevealTest")
        excludeTestsMatching("org.rtkcollector.app.recording.Rc20RecordingMatrixTest")
    }
}

fun validateReleaseBundleNativeLibrary(bundleFile: File) {
    if (!bundleFile.isFile) {
        throw GradleException("Release bundle was not created at ${bundleFile.path}.")
    }
    ZipFile(bundleFile).use { zip ->
        val rtklibEntries = listOf(
            "base/lib/armeabi-v7a/librtkcollector_rtklib.so",
            "base/lib/arm64-v8a/librtkcollector_rtklib.so",
        )
        val missingEntries = rtklibEntries.filter { zip.getEntry(it) == null }
        if (missingEntries.isNotEmpty()) {
            throw GradleException(
                "Release bundle is missing RTKLIB native libraries: ${missingEntries.joinToString()}.",
            )
        }
    }
}

val validateGooglePlayReleaseBuildInputs = tasks.register("validateGooglePlayReleaseBuildInputs") {
    group = "verification"
    description = "Checks that Google Play release builds cannot silently omit the RTKLIB native backend."
    doLast {
        if (!rtklibNativeBuildAvailable) {
            throw GradleException(
                "Android NDK was not found. Release bundles must include librtkcollector_rtklib.so.",
            )
        }
        val rtklibSource = rootProject.file("third_party/rtklib-ex/upstream/src/rtklib.h")
        if (!rtklibSource.isFile) {
            throw GradleException(
                "RTKLIB-EX source checkout is missing at ${rtklibSource.path}. Run tools/update_rtklib_ex.py first.",
            )
        }
    }
}

tasks.matching { it.name == "assembleGooglePlayRelease" }.configureEach {
    dependsOn(validateGooglePlayReleaseBuildInputs)
}

tasks.matching { it.name == "bundleGooglePlayRelease" }.configureEach {
    dependsOn(validateGooglePlayReleaseBuildInputs)
    doLast {
        val bundleFile = layout.buildDirectory.file("outputs/bundle/googlePlayRelease/app-googlePlay-release.aab").get().asFile
        validateReleaseBundleNativeLibrary(bundleFile)
    }
}

tasks.register("validateGooglePlayReleaseBundle") {
    group = "verification"
    description = "Builds the release AAB and verifies it contains the RTKLIB native library for Play delivery."
    dependsOn("bundleGooglePlayRelease")
}
