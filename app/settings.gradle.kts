plugins {
    // Mac에 JDK 25가 없어도 Gradle이 알아서 받아 쓰도록 함
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "mcsi"
