package io.github.gaboron.spwsmtcfix

import java.io.IOException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.Base64
import java.util.Properties

/** Keep one visible launcher. The original bytes and file names survive a crash or plugin upgrade. */
internal class StartMenuShortcutLease(private val directory: Path, private val roots: List<Path>) {
    private val fallback = roots.first().resolve("SPW SMTC Fix/Salt Player for Windows.lnk")
    private val urlBackup = directory.resolve("original-shortcut.url")

    fun prepare(state: Properties, host: HostApplication) {
        val original = StartMenuEntries.find(host, roots, fallback)?.let(::checked)
        val mode = when {
            original == null -> "created"
            original.fileName.toString().endsWith(".url", true) -> "converted"
            else -> "bound"
        }
        val target = checked(when {
            original == null -> fallback
            mode == "converted" -> original.resolveSibling(original.fileName.toString().dropLast(4) + ".lnk")
            else -> original
        })
        if (mode != "bound" && Files.exists(target, NOFOLLOW_LINKS)) {
            throw IOException("开始菜单已有同名文件，未覆盖 $target")
        }
        if (mode == "converted" && Files.exists(urlBackup, NOFOLLOW_LINKS)) {
            throw IOException("尚有待恢复的原入口 $urlBackup")
        }
        if (original != null) {
            if (Files.size(original) > 2097152 || !Files.isWritable(original) || !Files.isWritable(original.parent)) {
                throw IOException("开始菜单入口过大或不可写 $original")
            }
            state.setProperty("menu.original.path", original.toString())
            state.putBytes("menu.before", Files.readAllBytes(original))
        }
        state.setProperty("menu.mode", mode)
        state.setProperty("menu.path", target.toString())
        state.setProperty("menu.directory.created", Files.notExists(target.parent).toString())

        val prepared = Files.createTempFile(directory, "prepared-", ".lnk")
        try {
            WindowsShellLink().use { shell ->
                if (mode == "bound") {
                    Files.write(prepared, state.bytes("menu.before"))
                    val current = shell.readDestination(prepared)
                    if (current.target.equals(host.executable.toString(), ignoreCase = true)) {
                        shell.bindExisting(prepared, host)
                    } else shell.retargetExisting(prepared, host)
                } else shell.write(prepared, host)
                val identity = shell.readIdentity(prepared, host.icon)
                val destination = identity.destination
                check(identity.appId == host.appId && identity.iconMatches &&
                    Path.of(destination.target).toAbsolutePath().normalize() == host.executable) {
                    "快捷方式身份绑定校验失败"
                }
                state.setProperty("menu.target", destination.target)
                state.setProperty("menu.arguments", destination.arguments)
            }
            state.putBytes("menu.after", Files.readAllBytes(prepared))
        } finally {
            Files.deleteIfExists(prepared)
        }
    }

    fun activate(state: Properties) {
        val mode = state.getProperty("menu.mode")
        val target = state.path("menu.path")
        Files.createDirectories(target.parent)
        if (mode != "created") {
            val original = state.path("menu.original.path")
            if (!StartMenuEntries.matches(original, state.bytes("menu.before"))) {
                throw IOException("开始菜单入口已改变，未覆盖 $original")
            }
            if (mode == "converted") {
                Files.move(original, urlBackup)
                StartMenuEntries.notifyShell(original, 4)
            }
        }
        StartMenuEntries.publish(target, state.bytes("menu.after"), mode == "bound")
    }

    fun validate(state: Properties) {
        val mode = state.getProperty("menu.mode")
        if (mode == null) {
            // Early standalone builds only recorded a plugin-created fallback.
            require("menu.path" !in state)
            if (state.getProperty("shortcut.created") != "false") state.bytes("shortcut")
            return
        }
        val target = state.path("menu.path")
        state.bytes("menu.after")
        if (mode == "created") {
            require(target == fallback)
            return
        }
        require(mode == "converted" || mode == "bound")
        val name = target.fileName.toString()
        require(name.endsWith(".lnk", true))
        val expected = if (mode == "bound") target else target.resolveSibling(name.dropLast(4) + ".url")
        require(state.path("menu.original.path") == expected)
        state.bytes("menu.before")
    }

    /** Reuse the verified image without loading COM on healthy launches. Never rewrite an edited link. */
    fun canResume(state: Properties, host: HostApplication): Boolean {
        val mode = state.getProperty("menu.mode") ?: return false
        val executable = state.getProperty("menu.target") ?: return false
        if (Path.of(executable).toAbsolutePath().normalize() != host.executable) return false
        if (mode == "converted" && (Files.exists(state.path("menu.original.path"), NOFOLLOW_LINKS) ||
                !StartMenuEntries.matches(urlBackup, state.bytes("menu.before")))) return false

        val target = state.path("menu.path")
        val image = state.bytes("menu.after")
        if (StartMenuEntries.matches(target, image)) return true
        if (Files.exists(target, NOFOLLOW_LINKS)) {
            if (mode == "bound" && StartMenuEntries.matches(target, state.bytes("menu.before"))) return false
            throw IOException("开始菜单入口已被修改，已保留文件和恢复记录 $target")
        }
        // A missing link can be reconstructed from the original rather than trusting a saved executable image.
        return false
    }

    fun restore(state: Properties) {
        val mode = state.getProperty("menu.mode")
        if (mode == null) {
            if (state.getProperty("shortcut.created", "true") == "true") {
                removeLink(checked(fallback), state.bytes("shortcut"))
            }
            if (state.getProperty("directory.created").toBoolean()) removeFolder()
            return
        }
        val target = state.path("menu.path")
        if (mode == "bound") {
            val before = state.bytes("menu.before")
            if (StartMenuEntries.matches(target, before)) return
            val exists = Files.exists(target, NOFOLLOW_LINKS)
            if (exists) verify(target, state.bytes("menu.after"))
            StartMenuEntries.publish(target, before, exists)
            return
        }
        if (mode == "converted") {
            val original = state.path("menu.original.path")
            val before = state.bytes("menu.before")
            val exists = Files.exists(original, NOFOLLOW_LINKS)
            if (exists && !StartMenuEntries.matches(original, before) && !StartMenuEntries.isSteamUrl(original)) {
                throw IOException("保留已有 URL 入口 $original")
            }
            val backup = Files.exists(urlBackup, NOFOLLOW_LINKS)
            if (backup) verify(urlBackup, before)
            removeLink(target, state.bytes("menu.after"))
            when {
                exists && backup -> {
                    // Steam recreated its URL. Preserve that entry and recycle the redundant user backup.
                    if (!java.awt.Desktop.getDesktop().moveToTrash(urlBackup.toFile())) {
                        throw IOException("无法回收旧备份 $urlBackup")
                    }
                }
                !exists && backup -> {
                    Files.move(urlBackup, original)
                    StartMenuEntries.notifyShell(original, 2)
                }
                !exists -> StartMenuEntries.publish(original, before, false)
            }
        } else {
            removeLink(target, state.bytes("menu.after"))
            if (state.getProperty("menu.directory.created").toBoolean()) removeFolder()
        }
    }

    private fun removeLink(path: Path, expected: ByteArray) {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return
        verify(path, expected)
        Files.delete(path)
        StartMenuEntries.notifyShell(path, 4)
    }

    private fun verify(path: Path, expected: ByteArray) {
        if (!StartMenuEntries.matches(path, expected)) throw IOException("保留已修改的文件和恢复记录 $path")
    }

    private fun removeFolder() {
        try {
            Files.deleteIfExists(checked(fallback.parent))
        } catch (_: DirectoryNotEmptyException) {
            // Another application now uses this folder too.
        }
    }

    private fun Properties.path(key: String) = checked(Path.of(getProperty(key)))

    private fun checked(path: Path): Path {
        val normalized = path.toAbsolutePath().normalize()
        val root = roots.firstOrNull { normalized.startsWith(it) && normalized != it }
            ?: throw IOException("路径不在开始菜单范围内 $path")
        var parent = normalized.parent
        while (parent != root && Files.notExists(parent, NOFOLLOW_LINKS)) parent = parent.parent
        if (Files.isSymbolicLink(normalized) || !parent.toRealPath().startsWith(root.toRealPath())) {
            throw IOException("开始菜单路径指向预期范围之外 $path")
        }
        return normalized
    }

    private fun Properties.putBytes(key: String, data: ByteArray) = setProperty(key, Base64.getEncoder().encodeToString(data))
    private fun Properties.bytes(key: String) = Base64.getDecoder().decode(getProperty(key)).also { require(it.isNotEmpty()) }
}
