import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // OpenPGP en Kotlin y Java puros, sobre Bouncy Castle: no necesita GnuPG ni otra app.
    implementation("org.pgpainless:pgpainless-core:2.0.5")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    // Sin esto Gradle daría por buena una corrida anterior aunque cambie el servidor.
    inputs.property("dovecot", providers.environmentVariable("DOVECOT_DIR").orElse(""))
}
