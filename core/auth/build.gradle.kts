plugins { id("org.jetbrains.kotlin.jvm") }
kotlin { jvmToolchain(21) }
dependencies {
    implementation("org.bouncycastle:bcprov-jdk18on:1.83")
    testImplementation(kotlin("test"))
}
tasks.test { useJUnitPlatform() }
