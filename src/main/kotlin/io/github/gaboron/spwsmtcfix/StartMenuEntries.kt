package io.github.gaboron.spwsmtcfix

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE

/** Only accept an actual player or Steam launch target, never an unrelated program with a matching argument. */
internal object StartMenuEntries {
    private val steamLaunch = Regex("""(?i)(?:^|\s)-applaunch\s+3009140(?:\s|$)""")
    private val steamUrl = Regex("""(?i)steam://(?:rungameid|run)/3009140/?""")

    fun find(host: HostApplication, roots: List<Path>, fallback: Path): Path? {
        for (root in roots) {
            if (!Files.isDirectory(root)) continue
            Files.walk(root).use { paths ->
                for (path in paths.iterator()) {
                    if (path == fallback || !Files.isRegularFile(path, NOFOLLOW_LINKS)) continue
                    try {
                        val name = path.fileName.toString()
                        if (name.endsWith(".url", true) && isSteamUrl(path)) return path
                        if (name.endsWith(".lnk", true)) {
                            val dest = WindowsShellLink().use { it.readDestination(path) }
                            if (isPlayerLauncher(dest, host)) return path
                        }
                    } catch (_: IOException) {
                        // Ignore inaccessible launchers for other applications.
                    } catch (_: RuntimeException) {
                        // Shell links can also refer to virtual folders.
                    }
                }
            }
        }
        return null
    }

    fun isPlayerLauncher(dest: WindowsShellLink.Destination, host: HostApplication): Boolean {
        if (steamUrl.matches(dest.target)) return true
        if (dest.target.isBlank()) return false
        val target = Path.of(dest.target).toAbsolutePath().normalize()
        if (target == host.executable) return !dest.arguments.contains("--workshop-publisher", true)
        return target.fileName.toString().equals("steam.exe", true) &&
            (steamLaunch.containsMatchIn(dest.arguments) || steamUrl.matches(dest.arguments.trim().trim('"')))
    }

    fun isSteamUrl(path: Path): Boolean {
        if (Files.size(path) > 65536) return false
        val bytes = Files.readAllBytes(path)
        val utf16 = bytes.size >= 2 && bytes[0] == (-1).toByte() && bytes[1] == (-2).toByte()
        return bytes.toString(if (utf16) Charsets.UTF_16LE else Charsets.UTF_8)
            .removePrefix("\uFEFF").lineSequence().map { it.trim() }
            .any { it.startsWith("URL=", true) && steamUrl.matches(it.substring(4).trim()) }
    }

    fun matches(path: Path, expected: ByteArray) = Files.isRegularFile(path, NOFOLLOW_LINKS) &&
        Files.size(path) == expected.size.toLong() && Files.readAllBytes(path).contentEquals(expected)

    fun publish(target: Path, bytes: ByteArray, replace: Boolean) {
        val temp = Files.createTempFile(target.parent, ".spw-smtc-", ".tmp")
        try {
            Files.write(temp, bytes)
            FileChannel.open(temp, WRITE).use { it.force(true) }
            if (replace) Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING)
            else Files.move(temp, target) // ATOMIC_MOVE may silently replace a competing file.
        } finally {
            Files.deleteIfExists(temp)
        }
        notifyShell(target, if (replace) 0x2000 else 2)
    }

    fun notifyShell(path: Path, event: Int) {
        shell.SHChangeNotify(event, 5 or 0x1000, WString(path.toString()), null)
    }

    private val shell = Native.load("shell32", ShellChanges::class.java)
    private interface ShellChanges : StdCallLibrary {
        fun SHChangeNotify(event: Int, flags: Int, path: WString, other: Pointer?)
    }
}
