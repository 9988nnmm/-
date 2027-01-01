plugins { kotlin("jvm") version "2.3.10" }

repositories { mavenCentral() }
kotlin { jvmToolchain(17) }

sourceSets.main {
    kotlin.srcDirs("../app/src/main/java", "src/main/kotlin")
    kotlin.include("com/fish/mags/ClientSafetyRules.kt", "com/fish/mags/ClientSafetyRulesTest.kt")
}

val contractTest by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Run Android-independent behavioral regression tests"
    dependsOn(tasks.classes)
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("com.fish.mags.ClientSafetyRulesTestKt")
}
tasks.check { dependsOn(contractTest) }
