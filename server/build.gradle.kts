plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}
kotlin { jvmToolchain(21) }
application { mainClass.set("com.friendholdem.server.MainKt") }
dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:auth"))
    implementation(project(":core:tournament"))
    implementation(project(":core:rules"))
    implementation(project(":core:protocol"))
    implementation(project(":core:history"))
    implementation(project(":transport-jvm"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}
tasks.test { useJUnit() }
