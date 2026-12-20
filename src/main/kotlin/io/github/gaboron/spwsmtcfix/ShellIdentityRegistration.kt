package io.github.gaboron.spwsmtcfix

import com.sun.jna.platform.win32.KnownFolders
import com.sun.jna.platform.win32.Shell32Util
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import java.util.Properties

/** Keep the original backup across restarts and hand it over when Salt Enhancement takes over. */
internal class ShellIdentityRegistration private constructor(
    private val directory: Path,
    private val roots: List<Path>
) : AutoCloseable {
    private val journal = directory.resolve("identity.properties")
    private val menu = StartMenuShortcutLease(directory, roots)
    private val channel: FileChannel
    var changedThisRun = false
        private set

    fun stateDirectory() = directory
    fun changedThisRun() = changedThisRun

    init {
        Files.createDirectories(directory)
        channel = FileChannel.open(directory.resolve("identity.lock"), CREATE, WRITE)
        try {
            if (channel.tryLock() == null) throw IOException("另一椒盐进程正在使用此身份修复")
        } catch (error: Throwable) {
            channel.close()
            throw error
        }
    }

    private fun apply(host: HostApplication, wanted: Map<String, UserIdentityRegistry.Value>) {
        val registry = UserIdentityRegistry(host.appId)
        val state = Properties()
        state.setProperty("active", "true")
        state.setProperty("appId", host.appId)
        state.setProperty("owner", OWNER)
        menu.prepare(state, host)
        for ((name, value) in wanted) {
            state.setProperty("$name.before", registry.read(name)?.encode() ?: "absent")
            state.setProperty("$name.after", value.encode())
        }
        save(state) // Persist the backup before publishing either change.
        try {
            for ((name, value) in wanted) registry.write(name, value)
            menu.activate(state)
            state.setProperty("phase", "applied")
            save(state)
            changedThisRun = true
        } catch (failure: Throwable) {
            runCatching { restore(state) }.onFailure(failure::addSuppressed)
            throw failure
        }
    }

    private fun install(host: HostApplication) {
        val wanted = mapOf(
            "DisplayName" to UserIdentityRegistry.Value.text("Salt Player for Windows"),
            "IconUri" to UserIdentityRegistry.Value.text(host.icon.toString())
        )
        val state = readJournal()
        if (state != null && state.getProperty("owner", OWNER) != OWNER) {
            throw IOException("SMTC 修复已由 Salt Enhancement 管理，请停用独立插件")
        }
        if (state == null || state.getProperty("phase") != "applied" || state.getProperty("appId") != host.appId ||
            wanted.any { (name, value) -> state.getProperty("$name.after") != value.encode() } ||
            !menu.canResume(state, host)) {
            if (state != null) restore(state)
            apply(host, wanted)
            return
        }
        val registry = UserIdentityRegistry(host.appId)
        var saveBackup = state.getProperty("owner") != OWNER
        val repairs = wanted.filter { (name, value) ->
            val current = registry.read(name)
            if (UserIdentityRegistry.same(current, value)) return@filter false
            // A third party may have supplied a newer value since our last run.
            if (current != null && current.encode() != state.getProperty("$name.before")) {
                state.setProperty("$name.before", current.encode())
                saveBackup = true
            }
            true
        }
        if (saveBackup) {
            state.setProperty("owner", OWNER)
            save(state)
        }
        for ((name, value) in repairs) registry.write(name, value)
        changedThisRun = repairs.isNotEmpty()
    }

    private fun readJournal(): Properties? {
        if (Files.notExists(journal)) return null
        val state = Properties()
        try {
            Files.newInputStream(journal).use { state.load(it) }
            if (state.getProperty("active") == "false" && state.size == 1) return null
            require(state.getProperty("active") == "true" && state.getProperty("phase", "applied") == "applied")
            HostApplication.checkedAppId(state.getProperty("appId"))
            for (name in fields) {
                // Missing backup data must never authorize deleting a registry value.
                val before = requireNotNull(state.getProperty("$name.before"))
                UserIdentityRegistry.Value.decode(before)
                requireNotNull(UserIdentityRegistry.Value.decode(state.getProperty("$name.after")))
            }
            menu.validate(state)
            return state
        } catch (error: RuntimeException) {
            throw IOException("SMTC 恢复记录不完整，已保留原文件", error)
        }
    }

    private fun restore(state: Properties) {
        val registry = UserIdentityRegistry(state.getProperty("appId"))
        for (name in fields) {
            val expected = UserIdentityRegistry.Value.decode(state.getProperty("$name.after"))
            if (UserIdentityRegistry.same(registry.read(name), expected)) {
                registry.write(name, UserIdentityRegistry.Value.decode(state.getProperty("$name.before")))
            }
        }
        menu.restore(state)
        save(Properties().apply { setProperty("active", "false") })
    }

    private fun save(state: Properties) {
        val next = Files.createTempFile(directory, "identity-", ".tmp")
        try {
            Files.newOutputStream(next).use { state.store(it, "SPW SMTC Fix recovery state") }
            FileChannel.open(next, WRITE).use { it.force(true) }
            Files.move(next, journal, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(next)
        }
    }

    @Synchronized
    fun revoke() {
        // PF4J may have stopped the plugin and released its lock before disable/delete arrives.
        val session = if (channel.isOpen) this else ShellIdentityRegistration(directory, roots)
        session.use {
            val state = it.readJournal() ?: return
            if (state.getProperty("owner", OWNER) == OWNER) it.restore(state)
        }
    }

    @Synchronized
    override fun close() = channel.close()

    companion object {
        private const val OWNER = "spw-smtc-fix"
        private val fields = listOf("DisplayName", "IconUri")

        private fun statePath(): Path {
            val local = Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_LocalAppData)
            return Path.of(local, "spw-smtc-fix")
        }

        private fun programRoots(): List<Path> {
            val programs = Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Programs)
            val common = Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_CommonPrograms)
            return listOf(Path.of(programs), Path.of(common))
        }

        @JvmStatic
        fun revokePersisted() {
            val directory = statePath()
            if (Files.isRegularFile(directory.resolve("identity.properties"))) {
                ShellIdentityRegistration(directory, programRoots()).revoke()
            }
        }

        @JvmStatic
        fun install(host: HostApplication, timing: PhaseTiming): ShellIdentityRegistration {
            val directory = statePath()
            val roots = programRoots()
            timing.mark("folders")
            return install(host, directory, roots)
        }

        @JvmStatic
        @Throws(IOException::class)
        fun install(host: HostApplication, state: Path, programs: Path) = install(host, state, listOf(programs))

        @JvmStatic
        fun install(host: HostApplication, state: Path, programs: Path, roots: List<Path>, timing: PhaseTiming):
            ShellIdentityRegistration {
            require(roots.first() == programs)
            return install(host, state, roots).also { timing.mark("identity") }
        }

        fun install(host: HostApplication, directory: Path, roots: List<Path>): ShellIdentityRegistration {
            val session = ShellIdentityRegistration(directory, roots)
            try {
                session.install(host)
                return session
            } catch (failure: Throwable) {
                runCatching { session.close() }.onFailure(failure::addSuppressed)
                throw failure
            }
        }
    }
}
