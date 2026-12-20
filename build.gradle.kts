import java.util.zip.ZipFile

plugins { kotlin("jvm") version "2.4.20" }
group = "io.github.gaboron.spwsmtcfix"

java { toolchain { languageVersion.set(JavaLanguageVersion.of(25)) } }
kotlin.sourceSets.test { kotlin.setSrcDirs(listOf("test/kotlin")) }
sourceSets.test {
    java.setSrcDirs(listOf("test/java"))
    resources.setSrcDirs(listOf("test/resources"))
}
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }

repositories {
    maven("https://maven-central.storage-download.googleapis.com/maven2/")
    mavenCentral()
    maven("https://jitpack.io")
}

dependencies {
    compileOnly("com.github.Moriafly.spw-workshop-api:spw-workshop-api:0.1.0-dev23") { isTransitive = false }
    compileOnly("org.pf4j:pf4j:3.12.0")
    compileOnly("org.jetbrains.kotlin:kotlin-stdlib:2.4.20")
    // Reuse SPW's JNA to avoid native-library locks during plugin updates.
    compileOnly("net.java.dev.jna:jna-platform:5.18.1")
    testImplementation(files(sourceSets.main.get().compileClasspath))
}

val confirmationCheck = tasks.register<JavaExec>("confirmationCheck") {
    group = "verification"
    description = "Verify confirmation-only restart and cancellation without Windows mutations."
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("io.github.gaboron.spwsmtcfix.RestartConfirmationChecks")
}
// The executable checks use assertions directly and do not require a test framework.
tasks.test {
    dependsOn(confirmationCheck)
    enabled = false
}
tasks.check { dependsOn(confirmationCheck) }

// PF4J invokes Plugin.delete() after closing the plugin loader. Keep every local
// cleanup dependency available even when the plugin was never started.
val cleanupIndexDirectory = layout.buildDirectory.dir("generated/cleanup-index")
val cleanupClassIndex = tasks.register("cleanupClassIndex") {
    dependsOn(tasks.compileJava)
    val compiled = sourceSets.main.get().output.classesDirs
    inputs.files(compiled)
    val index = cleanupIndexDirectory.map { it.file("unload-cleanup-classes.txt") }
    outputs.file(index)
    doLast {
        val classes = compiled.files.flatMap { root ->
            fileTree(root) { include("io/github/gaboron/spwsmtcfix/**/*.class") }
                .files.map { it.relativeTo(root).invariantSeparatorsPath.removeSuffix(".class").replace('/', '.') }
        }.sorted()
        check(classes.isNotEmpty())
        index.get().asFile.apply { parentFile.mkdirs(); writeText(classes.joinToString("\n", postfix = "\n"), Charsets.UTF_8) }
    }
}
sourceSets.main { resources.srcDir(cleanupIndexDirectory) }
tasks.processResources { dependsOn(cleanupClassIndex) }

tasks.jar {
    manifest.attributes(mapOf(
        "Plugin-Id" to "spw-smtc-fix",
        "Plugin-Class" to "io.github.gaboron.spwsmtcfix.SmtcFixPlugin",
        "Plugin-Version" to project.version.toString(),
        "Plugin-Provider" to "GaBoron",
        "Plugin-Name" to "SPW SMTC Fix",
        "Plugin-Description" to "修复 Steam 版系统媒体控制中缺失的应用名称和图标",
        "Plugin-Has-Config" to "false"
    ))
}

tasks.register<Zip>("plugin") {
    dependsOn(tasks.jar)
    archiveFileName.set("spw-smtc-fix-${project.version}.spmod")
    destinationDirectory.set(layout.buildDirectory.dir("libs"))
    into("classes") { from(tasks.jar.map { zipTree(it.archiveFile) }) }
    from("README.md", "LICENSE")
    into("assets") { from("assets/workshop-cover.jpg") }
    doLast {
        ZipFile(archiveFile.get().asFile).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            check(names.contains("classes/META-INF/MANIFEST.MF"))
            check(names.contains("classes/io/github/gaboron/spwsmtcfix/SmtcFixPlugin.class"))
            val indexed = zip.getInputStream(zip.getEntry("classes/unload-cleanup-classes.txt")).bufferedReader().use { it.readLines().filter(String::isNotBlank).toSet() }
            val actual = names.filter { it.startsWith("classes/io/github/gaboron/spwsmtcfix/") && it.endsWith(".class") }
                .map { it.removePrefix("classes/").removeSuffix(".class").replace('/', '.') }.toSet()
            check(indexed == actual) { "Unload cleanup index does not match packaged classes" }
            check(names.none { it.startsWith("lib/") || it.endsWith(".dll") || it.endsWith(".exe") })
        }
    }
}

val recoveryCheck = tasks.register<JavaExec>("recoveryCheck") {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    group = "verification"
    description = "Check Windows shortcut conflicts and recovery with an isolated identity"
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("io.github.gaboron.spwsmtcfix.RecoveryChecksKt")
    onlyIf { System.getProperty("os.name").startsWith("Windows") }
}

tasks.register<JavaExec>("identityCheck") {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    dependsOn(recoveryCheck)
    group = "verification"
    description = "Measure Windows identity transactions using a temporary shortcut and unique HKCU test identity."
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("io.github.gaboron.spwsmtcfix.IdentityChecks")
    onlyIf { System.getProperty("os.name").startsWith("Windows") }
}
