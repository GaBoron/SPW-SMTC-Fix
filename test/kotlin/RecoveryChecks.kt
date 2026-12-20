package io.github.gaboron.spwsmtcfix

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import java.awt.Desktop
import java.io.IOException
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.UUID

/** Opt-in integration exercise. Use real COM and HKCU, never the actual app ID or Programs folder. */
fun main() {
    val exe = Path.of(System.getProperty("java.home"), "bin", "java.exe")
    val host = HostApplication(exe, exe, "Salt.Test." + UUID.randomUUID())
    val hive = WinReg.HKEY_CURRENT_USER
    val key = "Software\\Classes\\AppUserModelId\\" + host.appId
    check(!Advapi32Util.registryKeyExists(hive, key))
    val root = Files.createTempDirectory("salt-smtc-test-").toRealPath()
    try {
        checkLauncherTargets(host)
        exerciseIdentity(root, host)
        println("Windows identity, conflict protection, rollback and recovery passed")
    } finally {
        if (Advapi32Util.registryKeyExists(hive, key)) Advapi32Util.registryDeleteKey(hive, key)
        check(root == root.toRealPath() && Desktop.getDesktop().moveToTrash(root.toFile())) { root }
    }
}

private fun checkLauncherTargets(host: HostApplication) {
    fun matches(target: String, args: String) =
        StartMenuEntries.isPlayerLauncher(WindowsShellLink.Destination(target, args), host)
    check(!matches("other.exe", "steam://rungameid/3009140"))
    check(!matches(host.executable.toString(), "--workshop-publisher"))
    check(!matches("steam.exe", "-applaunch 30091401"))
    check(matches("steam.exe", "-applaunch 3009140"))
    check(matches("steam.exe", "steam://run/3009140/"))
}

private fun exerciseIdentity(root: Path, host: HostApplication) {
    val programs = Files.createDirectory(root.resolve("Programs"))
    val state = root.resolve("state")
    val journal = state.resolve("identity.properties")
    val registry = UserIdentityRegistry(host.appId)
    val previous = UserIdentityRegistry.Value.text("before")
    registry.write("DisplayName", previous)
    fun install() = ShellIdentityRegistration.install(host, state, listOf(programs))
    fun saved() = Properties().apply { Files.newInputStream(journal).use { load(it) } }
    fun persist(data: Properties) = Files.newOutputStream(journal).use { data.store(it, null) }

    val link = programs.resolve("Player.lnk")
    val other = HostApplication(host.executable, host.icon, "Other." + host.appId)
    WindowsShellLink().use { it.write(link, other) }
    val original = Files.readAllBytes(link)
    install().use {
        check(it.changedThisRun)
        check(runCatching { install().close() }.exceptionOrNull() is OverlappingFileLockException)
        WindowsShellLink().use { shell ->
            val bound = shell.readIdentity(link, host.icon)
            check(bound.appId == host.appId && bound.iconMatches)
        }
    }

    // A standalone v0.1.1 journal has no owner field. Migration must keep the actual original backup.
    persist(saved().apply { remove("owner") })
    install().use { check(!it.changedThisRun) }
    val healthy = Files.readAllBytes(journal)
    // Uninstalling the standalone plugin must not undo a repair already adopted by Salt Enhancement.
    val retired = install()
    retired.close()
    persist(saved().apply { setProperty("owner", "dev.gaboron.enhancement") })
    val adopted = Files.readAllBytes(journal)
    retired.revoke()
    check(runCatching { install().close() }.exceptionOrNull() is IOException)
    check(adopted.contentEquals(Files.readAllBytes(journal)))
    Files.write(journal, healthy)
    install().use { check(!it.changedThisRun) }
    check(healthy.contentEquals(Files.readAllBytes(journal)))
    val updated = UserIdentityRegistry.Value.text("updated")
    registry.write("DisplayName", updated)
    install().use { check(it.changedThisRun) }
    check(UserIdentityRegistry.same(registry.read("DisplayName"), UserIdentityRegistry.Value.text("Salt Player for Windows")))

    val ready = saved()
    val bound = Files.readAllBytes(link)
    persist(saved().apply { remove("IconUri.before") })
    check(runCatching { install().close() }.exceptionOrNull() is IOException)
    check(bound.contentEquals(Files.readAllBytes(link)) && registry.read("IconUri") != null)
    persist(ready.apply { remove("phase") })
    val recovered = install()
    check(recovered.changedThisRun)
    recovered.close()
    recovered.revoke()
    check(original.contentEquals(Files.readAllBytes(link)))
    check(UserIdentityRegistry.same(registry.read("DisplayName"), updated))
    check(registry.read("IconUri") == null)

    // Even an unreadable replacement belongs to the user. Never guess it is disposable damage.
    install().close()
    val changed = "external edit".toByteArray()
    Files.write(link, changed)
    val backup = Files.readAllBytes(journal)
    check(runCatching { install().close() }.exceptionOrNull() is IOException)
    check(changed.contentEquals(Files.readAllBytes(link)) && backup.contentEquals(Files.readAllBytes(journal)))
    Files.move(link, root.resolve("edited.lnk"))
    install().use { it.revoke() }
    check(original.contentEquals(Files.readAllBytes(link)))
    Files.move(link, root.resolve("original.lnk"))

    val url = programs.resolve("Player.url")
    val launcher = "[InternetShortcut]\r\nURL=steam://rungameid/3009140\r\n".toByteArray()
    Files.write(url, launcher)
    install().use {
        check(Files.notExists(url) && Files.isRegularFile(link))
        registry.write("DisplayName", previous)
        it.revoke()
    }
    check(Files.notExists(link) && launcher.contentEquals(Files.readAllBytes(url)))
    check(UserIdentityRegistry.same(registry.read("DisplayName"), previous))
    Files.move(url, root.resolve("original.url"))

    val fallback = programs.resolve("SPW SMTC Fix/Salt Player for Windows.lnk")
    install().use {
        check(Files.isRegularFile(fallback))
        it.revoke()
    }
    check(Files.notExists(fallback.parent))
}
