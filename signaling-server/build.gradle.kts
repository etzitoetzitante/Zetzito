plugins {
    kotlin("jvm") version "2.0.21"
    application
}

group = "com.etzito.zetzito"
version = "0.1.0"

kotlin { jvmToolchain(17) }

application {
    mainClass.set("com.etzito.zetzito.signaling.ApplicationKt")
}

dependencies {
    val ktorVersion = "3.0.3"
    implementation("io.ktor:ktor-server-core-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-netty-jvm:$ktorVersion")
    implementation("io.ktor:ktor-server-websockets-jvm:$ktorVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("ch.qos.logback:logback-classic:1.5.12")
    implementation("org.eclipse.angus:angus-mail:2.0.3")
}
