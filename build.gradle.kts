import java.util.zip.ZipFile

plugins { java }
group = "io.github.gaboron.spwsmtcfix"

java { toolchain { languageVersion.set(JavaLanguageVersion.of(25)) } }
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
}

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
            check(names.none { it.startsWith("lib/") || it.endsWith(".dll") || it.endsWith(".exe") })
        }
    }
}
