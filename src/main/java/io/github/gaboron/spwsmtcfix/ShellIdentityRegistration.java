package io.github.gaboron.spwsmtcfix;

import com.sun.jna.platform.win32.KnownFolders;
import com.sun.jna.platform.win32.Shell32Util;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Base64;
import java.util.Properties;
import java.util.List;
import java.util.logging.Logger;

/** Transactional identity registration; its journal also recovers after an interrupted host process. */
final class ShellIdentityRegistration implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger("SPW SMTC Fix");
    private static final String[] VALUES = {"DisplayName", "IconUri"};
    private final Path stateDirectory;
    private final Path journal;
    private final Path programs;
    private final Path shortcut;
    private final FileChannel channel;
    private final FileLock lock;
    private boolean closed;

    private ShellIdentityRegistration(Path stateDirectory, Path programs) throws IOException {
        this.stateDirectory = stateDirectory.toAbsolutePath().normalize();
        this.programs = programs.toAbsolutePath().normalize();
        this.journal = this.stateDirectory.resolve("identity.properties");
        this.shortcut = this.programs.resolve("SPW SMTC Fix/Salt Player for Windows.lnk");
        Files.createDirectories(this.stateDirectory);
        channel = FileChannel.open(this.stateDirectory.resolve("identity.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock acquired;
        try {
            acquired = channel.tryLock();
            if (acquired == null) throw new IOException("另一椒盐进程正在使用此身份修复");
        } catch (IOException | RuntimeException error) { channel.close(); throw error; }
        lock = acquired;
    }

    static ShellIdentityRegistration install(HostApplication host) throws IOException {
        Path local = Path.of(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_LocalAppData));
        Path programs = Path.of(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Programs));
        Path common = Path.of(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_CommonPrograms));
        return install(host, local.resolve("spw-smtc-fix"), programs, List.of(programs, common));
    }

    // Explicit paths allow verification outside the user's Start menu.
    static ShellIdentityRegistration install(HostApplication host, Path state, Path programs) throws IOException {
        return install(host, state, programs, List.of(programs));
    }

    static ShellIdentityRegistration install(HostApplication host, Path state, Path programs, List<Path> menuRoots) throws IOException {
        var registration = new ShellIdentityRegistration(state, programs);
        try {
            registration.restore();
            registration.apply(host, menuRoots);
            return registration;
        } catch (IOException | RuntimeException | Error error) {
            try { registration.close(); } catch (Exception rollback) { error.addSuppressed(rollback); }
            throw error;
        }
    }

    private void apply(HostApplication host, List<Path> menuRoots) throws IOException {
        var existing = ExistingStartMenuEntry.find(host, menuRoots, shortcut);
        boolean createShortcut = existing.isEmpty();
        if (createShortcut && Files.exists(shortcut, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("保留已存在的快捷方式，未覆盖：" + shortcut);
        }
        boolean directoryCreated = createShortcut && !Files.exists(shortcut.getParent(), LinkOption.NOFOLLOW_LINKS);
        if (createShortcut && Files.isSymbolicLink(shortcut.getParent())) throw new IOException("快捷方式目录不能是符号链接");
        Path pending = stateDirectory.resolve("identity.lnk");
        byte[] linkBytes = null;
        if (createShortcut) {
            try (var shell = new WindowsShellLink()) {
                shell.write(pending, host);
                if (!host.appId().equals(shell.readAppId(pending))) throw new IOException("快捷方式应用 ID 校验失败");
            }
            linkBytes = Files.readAllBytes(pending);
        }
        var registry = new UserIdentityRegistry(host.appId());
        var state = new Properties();
        state.setProperty("active", "true");
        state.setProperty("appId", host.appId());
        state.setProperty("shortcut.created", Boolean.toString(createShortcut));
        state.setProperty("directory.created", Boolean.toString(directoryCreated));
        if (createShortcut) state.setProperty("shortcut", Base64.getEncoder().encodeToString(linkBytes));
        String[] replacements = {"Salt Player for Windows", host.icon().toString()};
        for (int i = 0; i < VALUES.length; i++) {
            var previous = registry.read(VALUES[i]);
            state.setProperty(VALUES[i] + ".before", previous == null ? "absent" : previous.encode());
            state.setProperty(VALUES[i] + ".after", UserIdentityRegistry.Value.text(replacements[i]).encode());
        }
        save(state); // Journal must reach disk before any externally visible registration changes.
        for (String name : VALUES) registry.write(name, UserIdentityRegistry.Value.decode(state.getProperty(name + ".after")));
        if (createShortcut) {
            Files.createDirectories(shortcut.getParent());
            Files.copy(pending, shortcut); // Deliberately no REPLACE_EXISTING.
            RecycledFiles.move(pending, stateDirectory);
        } else {
            LOG.info("使用已有开始菜单入口，不创建额外图标：" + existing.orElseThrow());
        }
    }

    private void restore() throws IOException {
        if (!Files.exists(journal)) return;
        var state = new Properties();
        try (var input = Files.newInputStream(journal)) { state.load(input); }
        if (!Boolean.parseBoolean(state.getProperty("active"))) return;
        var registry = new UserIdentityRegistry(state.getProperty("appId"));
        for (String name : VALUES) {
            var expected = UserIdentityRegistry.Value.decode(state.getProperty(name + ".after"));
            if (UserIdentityRegistry.same(registry.read(name), expected)) {
                registry.write(name, UserIdentityRegistry.Value.decode(state.getProperty(name + ".before")));
            } else {
                LOG.info("保留已由其他程序修改的身份字段：" + name);
            }
        }
        // Older journals contain shortcut bytes but no explicit ownership flag.
        boolean createdShortcut = Boolean.parseBoolean(state.getProperty("shortcut.created",
                Boolean.toString(state.containsKey("shortcut"))));
        if (createdShortcut && Files.isRegularFile(shortcut, LinkOption.NOFOLLOW_LINKS)) {
            byte[] expected = Base64.getDecoder().decode(state.getProperty("shortcut"));
            if (Arrays.equals(expected, Files.readAllBytes(shortcut))) {
                RecycledFiles.move(shortcut, shortcut.getParent());
            } else LOG.info("保留已修改的快捷方式：" + shortcut);
        }
        if (Boolean.parseBoolean(state.getProperty("directory.created"))
                && Files.isDirectory(shortcut.getParent(), LinkOption.NOFOLLOW_LINKS)) {
            boolean empty;
            try (var children = Files.list(shortcut.getParent())) {
                empty = children.findAny().isEmpty();
            }
            if (empty) RecycledFiles.move(shortcut.getParent(), programs);
        }
        var inactive = new Properties();
        inactive.setProperty("active", "false");
        save(inactive);
    }

    private void save(Properties state) throws IOException {
        // Force the recovery record before making registry or Start menu changes.
        Path next = stateDirectory.resolve("identity.next.properties");
        try (var output = Files.newOutputStream(next)) { state.store(output, "SPW SMTC Fix recovery state"); }
        try (var file = FileChannel.open(next, StandardOpenOption.WRITE)) { file.force(true); }
        Files.move(next, journal, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        try { restore(); }
        finally {
            try { lock.release(); }
            finally { channel.close(); }
        }
    }
}
