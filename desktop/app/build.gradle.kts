plugins {
    application
}

repositories {
    mavenCentral()
}

val fxVersion = "21.0.7"
val rtcVersion = "0.20.0"

val osName = System.getProperty("os.name").lowercase()
// Có thể ép kiến trúc khi đóng gói cho máy khác: ./gradlew -Ppocketdock.arch=x86_64 (Mac Intel) hoặc aarch64
val osArch = ((findProperty("pocketdock.arch") as String?) ?: System.getProperty("os.arch")).lowercase()
val isArm = osArch.contains("aarch64") || osArch.contains("arm64")

// JavaFX: bản "mac" chỉ có mã x86_64; Mac chip Apple (M1/M2/M3...) cần "mac-aarch64"
val fxPlatform = when {
    osName.contains("win") -> "win"
    osName.contains("mac") -> if (isArm) "mac-aarch64" else "mac"
    else -> if (isArm) "linux-aarch64" else "linux"
}
val rtcClassifier = when {
    osName.contains("win") -> if (isArm) "windows-aarch64" else "windows-x86_64"
    osName.contains("mac") -> if (isArm) "macos-aarch64" else "macos-x86_64"
    else -> if (isArm) "linux-aarch64" else "linux-x86_64"
}

dependencies {
    implementation(project(":rmi-api"))
    implementation("org.openjfx:javafx-base:$fxVersion:$fxPlatform")
    implementation("org.openjfx:javafx-graphics:$fxVersion:$fxPlatform")
    implementation("org.openjfx:javafx-controls:$fxVersion:$fxPlatform")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.xerial:sqlite-jdbc:3.53.4.0")

    // WebRTC: phần Java và phần mã gốc theo hệ điều hành
    implementation("dev.onvoid.webrtc:webrtc-java:$rtcVersion@jar")
    implementation("dev.onvoid.webrtc:webrtc-java:$rtcVersion:$rtcClassifier@jar")

    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

application {
    mainClass.set("com.pocketdock.App")
    applicationDefaultJvmArgs = listOf("-Xms32m", "-Xmx384m", "-XX:MaxDirectMemorySize=128m")
}

tasks.test {
    useJUnitPlatform()
}
