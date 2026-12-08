plugins { id("org.jetbrains.kotlin.jvm") }

kotlin { jvmToolchain(21) }

dependencies {
    implementation(project(":core:model"))
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}

tasks.test { useJUnit() }
