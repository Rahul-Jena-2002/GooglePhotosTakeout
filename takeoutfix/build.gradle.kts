import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

plugins {
    java
    kotlin("jvm") version "2.1.0"
    id("org.jetbrains.compose") version "1.7.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.0"
}

group = "com.takeoutfix"
version = "3.0.3"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

kotlin {
    jvmToolchain(21)
}

repositories {
    mavenCentral()
    google()
    maven("https://maven.pkg.jetbrains.space/public/p/compose/dev")
}

val javafxVersion = "21.0.11"
val osName = System.getProperty("os.name").lowercase()
val javafxClassifier = when {
    osName.contains("win") -> "win"
    osName.contains("mac") -> if (System.getProperty("os.arch") == "aarch64") "mac-aarch64" else "mac"
    else -> "linux"
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)

    implementation("org.springframework.boot:spring-boot-starter:4.1.3") {
        exclude(group = "ch.qos.logback", module = "logback-classic")
    }
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("org.json:json:20260814")
    implementation("org.xerial:sqlite-jdbc:3.54.1.0")
    implementation("com.formdev:flatlaf:3.7.2")
    implementation("com.formdev:flatlaf-extras:3.7.2")
    implementation("org.slf4j:slf4j-api:2.0.17")
    implementation("org.slf4j:slf4j-simple:2.0.17")
    implementation("com.github.javakeyring:java-keyring:1.0.4")

    // Kept until legacy JavaFX classes are retired
    implementation("org.openjfx:javafx-base:$javafxVersion:$javafxClassifier")
    implementation("org.openjfx:javafx-controls:$javafxVersion:$javafxClassifier")
    implementation("org.openjfx:javafx-fxml:$javafxVersion:$javafxClassifier")
    implementation("org.openjfx:javafx-graphics:$javafxVersion:$javafxClassifier")
    implementation("io.github.mkpaz:atlantafx-base:2.0.1")

    testImplementation("org.junit.jupiter:junit-jupiter:5.12.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation(compose.desktop.uiTestJUnit4)
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:5.12.0")
}

tasks.processResources {
    inputs.property("appVersion", project.version.toString())
    val buildNumber = System.getenv("BUILD_NUMBER") ?: "0"
    val buildTimestamp = DateTimeFormatter.ISO_INSTANT.format(Instant.now().atOffset(ZoneOffset.UTC))

    filesMatching("version.properties") {
        filter { line ->
            line.replace("\${app.version}", project.version.toString())
                .replace("\${build.number}", buildNumber)
                .replace("\${app.build.timestamp}", buildTimestamp)
        }
    }

    from("../webapp/public") {
        include("hero-graphic-light.webp", "hero-graphic-dark.webp")
        into("illustrations")
    }

    from("../webapp/public/samples") {
        include("takeout-sample.zip")
        into("samples")
    }
}

tasks.test {
    useJUnitPlatform()
    // Gradle offline mode alone doesn't cover HTTP clients in the test JVM.
    if (gradle.startParameter.isOffline) {
        for (protocol in listOf("http", "https")) {
            systemProperty("$protocol.proxyHost", "127.0.0.1")
            systemProperty("$protocol.proxyPort", "1")
        }
        systemProperty("http.nonProxyHosts", "localhost|127.*|[::1]")
    }
    inputs.files("../webapp/public/samples/split-takeout-001.zip", "../webapp/public/samples/split-takeout-002.zip")
    systemProperty("java.awt.headless", "false")
}

compose.desktop {
    application {
        mainClass = "com.takeoutfix.compose.TakeoutComposeApplicationKt"
        jvmArgs(
            "-Xmx2g",
            "-Dskiko.vsync.enabled=true"
        )
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Dmg, TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "TakeoutFix"
            packageVersion = project.version.toString()
            description = "TakeoutFix 3.0 — Photo Restoration, Migration & Data Integrity Workspace"
            vendor = "TakeoutFix"
            licenseFile.set(project.file("../LICENSE"))
            includeAllModules = true
            windows {
                menuGroup = "TakeoutFix"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                iconFile.set(project.file("src/main/resources/icons/icon.ico"))
            }
            macOS {
                bundleID = "com.takeoutfix.desktop"
                iconFile.set(project.file("src/main/resources/icons/icon.icns"))
            }
            linux {
                iconFile.set(project.file("src/main/resources/icons/icon.png"))
            }
        }
    }
}

val pluginIds = listOf("metadata-editor", "duplicate-finder", "folder-compare", "image-fixer", "video-encoder")
val pluginJarTasks = pluginIds.map { pluginId ->
    val ssName = "plugin_" + pluginId.replace("-", "_")
    val ss = sourceSets.create(ssName) {
        kotlin.srcDir("src/plugins/$pluginId/kotlin")
        resources.srcDir("src/plugins/$pluginId/resources")
        compileClasspath += sourceSets.main.get().output + configurations.compileClasspath.get()
        runtimeClasspath += output + compileClasspath
    }
    tasks.register<Jar>("packagePlugin_$ssName") {
        group = "distribution"
        description = "Packages external plugin JAR for $pluginId"
        dependsOn(tasks.named(ss.classesTaskName))
        from(ss.output)
        archiveFileName.set("$pluginId.jar")
        destinationDirectory.set(layout.projectDirectory.dir("../webapp/public/plugins"))
    }
}

// Exercise plugin screens in Compose tests without packaging or publishing their JARs.
dependencies {
    testImplementation(sourceSets["plugin_metadata_editor"].output.classesDirs)
    testImplementation(sourceSets["plugin_folder_compare"].output.classesDirs)
    testImplementation(sourceSets["plugin_duplicate_finder"].output.classesDirs)
    testImplementation(sourceSets["plugin_image_fixer"].output.classesDirs)
    testImplementation(sourceSets["plugin_video_encoder"].output.classesDirs)
}

tasks.register("buildPluginJars") {
    group = "distribution"
    description = "Builds all external downloadable TakeoutFix plugin JARs"
    dependsOn(pluginJarTasks)
}

tasks.withType<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>().configureEach {
    if (name.contains("Exe", ignoreCase = true) || name.contains("Msi", ignoreCase = true)) {
        freeArgs.addAll("--resource-dir", project.file("src/main/resources/wix").absolutePath)
    }
}
