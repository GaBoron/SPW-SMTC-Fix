package io.github.gaboron.spwsmtcfix;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.logging.Logger;

/** Bind one visible launcher to SMTC, preserving the original entry for stop/uninstall recovery. */
final class StartMenuShortcutLease {
    private static final Logger LOG = Logger.getLogger("SPW SMTC Fix");
    private final Path stateDirectory;
    private final Path programs;
    private final Path fallback;
    private final Path urlBackup;
    private final List<Path> roots;

    StartMenuShortcutLease(Path stateDirectory, Path programs, List<Path> roots) {
        this.stateDirectory = stateDirectory;
        this.programs = programs;
        fallback = programs.resolve("SPW SMTC Fix/Salt Player for Windows.lnk");
        urlBackup = stateDirectory.resolve("original-shortcut.url");
        this.roots = roots.stream().map(path -> path.toAbsolutePath().normalize()).toList();
    }

    void prepare(Properties state, HostApplication host) throws IOException {
        Path original = ExistingStartMenuEntry.find(host, roots, fallback).orElse(null);
        String mode = original == null ? "created"
                : original.toString().toLowerCase(Locale.ROOT).endsWith(".url") ? "converted" : "bound";
        Path target = original == null ? fallback : mode.equals("converted")
                ? original.resolveSibling(original.getFileName().toString().replaceFirst("(?i)\\.url$", ".lnk")) : original;
        target = checkedPath(target.toString());
        if (original != null) {
            original = checkedPath(original.toString());
            if (Files.size(original) > 2097152) throw new IOException("开始菜单入口过大，保留原文件：" + original);
        }
        if (!mode.equals("bound") && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("保留现有文件，无法绑定开始菜单入口：" + target);
        }
        if (mode.equals("converted") && Files.exists(urlBackup)) throw new IOException("尚有待恢复的原入口：" + urlBackup);
        if (original != null && (!Files.isWritable(original) || !Files.isWritable(original.getParent()))) {
            throw new IOException("已有开始菜单入口不可写，请改用当前用户的可写入口：" + original);
        }
        boolean createdDirectory = !Files.exists(target.getParent(), LinkOption.NOFOLLOW_LINKS);
        if (Files.isSymbolicLink(target.getParent())) throw new IOException("开始菜单目录不能是符号链接");
        Path prepared = stateDirectory.resolve("prepared.lnk");
        byte[] before = original == null ? null : Files.readAllBytes(original);
        try (var shell = new WindowsShellLink()) {
            if (mode.equals("bound")) {
                Files.write(prepared, before);
                var destination = shell.readDestination(prepared);
                if (isPlayerExecutable(destination, host)) shell.bindExisting(prepared, host);
                else shell.retargetExisting(prepared, host);
            } else shell.write(prepared, host);
            if (!host.appId().equals(shell.readAppId(prepared))) throw new IOException("快捷方式身份绑定校验失败");
            var destination = shell.readDestination(prepared);
            state.setProperty("menu.target", destination.target());
            state.setProperty("menu.arguments", destination.arguments());
        }
        state.setProperty("menu.mode", mode);
        state.setProperty("menu.path", target.toString());
        state.setProperty("menu.directory.created", Boolean.toString(createdDirectory));
        state.setProperty("menu.after", encode(Files.readAllBytes(prepared)));
        if (original != null) {
            state.setProperty("menu.original.path", original.toString());
            state.setProperty("menu.before", encode(before));
        }
        OwnedTemporaryFiles.delete(prepared, stateDirectory);
    }

    void activate(Properties state) throws IOException {
        String mode = state.getProperty("menu.mode");
        Path target = checkedPath(state.getProperty("menu.path"));
        Files.createDirectories(target.getParent());
        if (!mode.equals("created")) {
            Path original = checkedPath(state.getProperty("menu.original.path"));
            if (!matches(original, decode(state, "menu.before"))) throw new IOException("开始菜单入口已改变，未覆盖：" + original);
            if (mode.equals("converted")) {
                Files.move(original, urlBackup, StandardCopyOption.ATOMIC_MOVE);
                changed(original, 4); // SHCNE_DELETE
            }
        }
        writeAtomically(target, decode(state, "menu.after"), mode.equals("bound"));
        changed(target, mode.equals("bound") ? 0x2000 : 2);
        LOG.info("已将媒体会话身份绑定到唯一开始菜单入口：" + target);
    }

    void validateBackup(Properties state) throws IOException {
        String mode = state.getProperty("menu.mode");
        if (mode == null) {
            if (!state.containsKey("menu.path") && "false".equals(state.getProperty("shortcut.created"))) return;
            if (state.containsKey("menu.path") || !state.containsKey("shortcut")) {
                throw new IOException("Missing shortcut recovery data");
            }
            decode(state, "shortcut");
            return;
        }
        Path target = checkedPath(state.getProperty("menu.path"));
        if (decode(state, "menu.after").length == 0) throw new IOException("Empty shortcut image");
        if ("created".equals(mode) && target.equals(fallback)) return;
        if (!"bound".equals(mode) && !"converted".equals(mode)) throw new IOException("Invalid shortcut mode");
        String filename = target.getFileName().toString();
        Path expectedOriginal = "bound".equals(mode) ? target
                : target.resolveSibling(filename.replaceFirst("(?i)[.]lnk$", ".url"));
        if (!filename.toLowerCase(Locale.ROOT).endsWith(".lnk")
                || !expectedOriginal.equals(Path.of(state.getProperty("menu.original.path")))
                || decode(state, "menu.before").length == 0) {
            throw new IOException("Invalid shortcut backup");
        }
    }

    void restore(Properties state) throws IOException {
        if (!state.containsKey("menu.mode")) { restoreLegacy(state); return; }
        String mode = state.getProperty("menu.mode");
        Path target = checkedPath(state.getProperty("menu.path"));
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (!matches(target, decode(state, "menu.after"))) {
                if (mode.equals("bound") && matches(target, decode(state, "menu.before"))) return;
                throw new IOException("保留已修改的开始菜单入口，恢复记录将保留：" + target);
            }
            if (mode.equals("bound")) {
                writeAtomically(target, decode(state, "menu.before"), true);
                changed(target, 0x2000);
            } else {
                OwnedTemporaryFiles.delete(target, target.getParent());
                changed(target, 4);
            }
        }
        if (mode.equals("converted")) {
            Path original = checkedPath(state.getProperty("menu.original.path"));
            if (Files.exists(original, LinkOption.NOFOLLOW_LINKS)) {
                if (!matches(original, decode(state, "menu.before")) && !ExistingStartMenuEntry.isSteamUrlFile(original)) {
                    throw new IOException("保留已有 URL 入口：" + original);
                }
                if (Files.exists(urlBackup)) {
                    if (!matches(urlBackup, decode(state, "menu.before"))) throw new IOException("保留已改变的原入口备份：" + urlBackup);
                    // A valid Steam URL was recreated externally; keep it and retire our obsolete backup.
                    OwnedTemporaryFiles.delete(urlBackup, stateDirectory);
                }
            } else if (Files.exists(urlBackup)) {
                if (!matches(urlBackup, decode(state, "menu.before"))) throw new IOException("原入口备份已改变：" + urlBackup);
                Files.move(urlBackup, original, StandardCopyOption.ATOMIC_MOVE);
                changed(original, 2);
            } else {
                writeAtomically(original, decode(state, "menu.before"), false);
                changed(original, 2);
            }
        }
        if (Boolean.parseBoolean(state.getProperty("menu.directory.created"))) recycleEmpty(target.getParent());
    }

    private void restoreLegacy(Properties state) throws IOException {
        boolean created = Boolean.parseBoolean(state.getProperty("shortcut.created", Boolean.toString(state.containsKey("shortcut"))));
        if (created && Files.exists(fallback, LinkOption.NOFOLLOW_LINKS)) {
            if (!matches(fallback, decode(state, "shortcut"))) throw new IOException("保留已修改的旧版快捷方式：" + fallback);
            OwnedTemporaryFiles.delete(fallback, fallback.getParent());
            changed(fallback, 4);
        }
        if (Boolean.parseBoolean(state.getProperty("directory.created"))) recycleEmpty(fallback.getParent());
    }

    private void recycleEmpty(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        boolean empty;
        try (var files = Files.list(directory)) { empty = files.findAny().isEmpty(); }
        if (empty) OwnedTemporaryFiles.delete(directory, programs);
    }

    private Path checkedPath(String text) throws IOException {
        Path path = Path.of(text).toAbsolutePath().normalize();
        if (roots.stream().noneMatch(root -> path.startsWith(root) && !path.equals(root)) || Files.isSymbolicLink(path)) {
            throw new IOException("恢复路径不在开始菜单范围内：" + path);
        }
        if (Files.exists(path.getParent())) {
            Path actualParent = path.getParent().toRealPath();
            boolean valid = false;
            for (Path root : roots) {
                if (Files.exists(root) && actualParent.startsWith(root.toRealPath())) { valid = true; break; }
            }
            if (!valid) throw new IOException("开始菜单路径指向预期范围之外：" + path);
        }
        return path;
    }

    private static void writeAtomically(Path target, byte[] content, boolean replace) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), ".spw-smtc-", ".tmp");
        try {
            Files.write(temporary, content);
            try (var file = FileChannel.open(temporary, StandardOpenOption.WRITE)) { file.force(true); }
            if (replace) Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            else {
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw new IOException("保留现有文件：" + target);
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            }
        } finally { if (Files.exists(temporary)) OwnedTemporaryFiles.delete(temporary, target.getParent()); }
    }

    boolean isApplied(Properties state, HostApplication host) throws IOException {
        if (!host.appId().equals(state.getProperty("appId")) || !state.containsKey("menu.mode")) return false;
        Path target = checkedPath(state.getProperty("menu.path"));
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) return false;
        if (state.getProperty("menu.mode").equals("converted")) {
            Path original = checkedPath(state.getProperty("menu.original.path"));
            if (Files.exists(original) || !matches(urlBackup, decode(state, "menu.before"))) return false;
        }
        try (var shell = new WindowsShellLink()) {
            var identity = shell.readIdentity(target, host.icon());
            return identity.appId().equals(host.appId()) && identity.iconMatches()
                    && isPlayerExecutable(identity.destination(), host)
                    && (state.containsKey("menu.target") ? sameLauncher(state, identity.destination())
                    : matches(target, decode(state, "menu.after")));
        } catch (RuntimeException error) { return false; }
    }

    boolean repairKnownDamage(Properties state, HostApplication host) throws IOException {
        if (!state.containsKey("menu.mode")) return false;
        String registeredTarget = state.getProperty("menu.target");
        if (registeredTarget != null && !Path.of(registeredTarget).toAbsolutePath().normalize()
                .equals(host.executable().toAbsolutePath().normalize())) return false;
        Path target = checkedPath(state.getProperty("menu.path"));
        if (state.getProperty("menu.mode").equals("converted")
                && Files.exists(checkedPath(state.getProperty("menu.original.path")))) return false;
        if (isApplied(state, host)) return false;
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) || Files.size(target) > 2097152) return false;
            try (var shell = new WindowsShellLink()) {
                var destination = shell.readDestination(target);
                if (!destination.target().isBlank() && !sameLauncher(state, destination)) return false;
            } catch (RuntimeException damaged) { /* An unreadable plugin-managed link can be restored from its saved image. */ }
            Files.write(stateDirectory.resolve("damaged-shortcut.lnk"), Files.readAllBytes(target));
        }
        Files.createDirectories(target.getParent());
        writeAtomically(target, decode(state, "menu.after"), Files.exists(target));
        changed(target, 0x2000);
        return true;
    }

    private static boolean sameLauncher(Properties state, WindowsShellLink.Destination destination) {
        String expected = state.getProperty("menu.target");
        return expected != null && (!destination.target().isBlank()
                && Path.of(expected).toAbsolutePath().normalize().equals(Path.of(destination.target()).toAbsolutePath().normalize())
                && state.getProperty("menu.arguments", "").equals(destination.arguments()));
    }

    private static boolean isPlayerExecutable(WindowsShellLink.Destination destination, HostApplication host) {
        return !destination.target().isBlank() && Path.of(destination.target()).toAbsolutePath().normalize()
                .equals(host.executable().toAbsolutePath().normalize());
    }

    private static boolean matches(Path file, byte[] expected) throws IOException {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Arrays.equals(expected, Files.readAllBytes(file));
    }
    private static String encode(byte[] value) { return Base64.getEncoder().encodeToString(value); }
    private static byte[] decode(Properties state, String key) { return Base64.getDecoder().decode(state.getProperty(key)); }
    private static void changed(Path path, int event) { ShellChanges.INSTANCE.SHChangeNotify(event, 5 | 0x1000, new WString(path.toString()), null); }
    private interface ShellChanges extends StdCallLibrary {
        ShellChanges INSTANCE = Native.load("shell32", ShellChanges.class);
        void SHChangeNotify(int event, int flags, WString path, Pointer other);
    }
}
