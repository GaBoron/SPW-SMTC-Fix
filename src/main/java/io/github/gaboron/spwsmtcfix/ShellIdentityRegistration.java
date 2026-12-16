package io.github.gaboron.spwsmtcfix;

import com.sun.jna.platform.win32.KnownFolders;
import com.sun.jna.platform.win32.Shell32Util;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import java.util.List;
import java.util.logging.Logger;

/** Transactional identity registration; its journal also recovers after an interrupted host process. */
final class ShellIdentityRegistration implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger("SPW SMTC Fix");
    private static final String[] VALUES = {"DisplayName", "IconUri"};
    private final Path stateDirectory;
    private final Path journal;
    private final StartMenuShortcutLease menu;
    private final Path programs;
    private final List<Path> menuRoots;
    private final FileChannel channel;
    private final FileLock lock;
    private boolean closed;
    private boolean changed;

    private ShellIdentityRegistration(Path stateDirectory, Path programs, List<Path> menuRoots) throws IOException {
        this.stateDirectory = stateDirectory.toAbsolutePath().normalize();
        this.programs = programs.toAbsolutePath().normalize();
        this.menuRoots = List.copyOf(menuRoots);
        this.journal = this.stateDirectory.resolve("identity.properties");
        this.menu = new StartMenuShortcutLease(this.stateDirectory, programs.toAbsolutePath().normalize(), menuRoots);
        Files.createDirectories(this.stateDirectory);
        channel = FileChannel.open(this.stateDirectory.resolve("identity.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock acquired;
        try {
            acquired = channel.tryLock();
            if (acquired == null) throw new IOException("另一椒盐进程正在使用此身份修复");
        } catch (IOException | RuntimeException error) { channel.close(); throw error; }
        lock = acquired;
    }

    static ShellIdentityRegistration install(HostApplication host, PhaseTiming timing) throws IOException {
        Path local = Path.of(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_LocalAppData));
        Path programs = Path.of(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Programs));
        Path common = Path.of(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_CommonPrograms));
        timing.mark("folders");
        return install(host, local.resolve("spw-smtc-fix"), programs, List.of(programs, common), timing);
    }

    static void revokePersisted() throws IOException {
        Path local = Path.of(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_LocalAppData)).resolve("spw-smtc-fix");
        if (!Files.exists(local.resolve("identity.properties"))) return;
        Path programs = Path.of(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Programs));
        Path common = Path.of(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_CommonPrograms));
        try (var recovery = new ShellIdentityRegistration(local, programs, List.of(programs, common))) { recovery.restore(); }
    }

    // Explicit paths allow verification outside the user's Start menu.
    static ShellIdentityRegistration install(HostApplication host, Path state, Path programs) throws IOException {
        return install(host, state, programs, List.of(programs), new PhaseTiming());
    }

    static ShellIdentityRegistration install(HostApplication host, Path state, Path programs, List<Path> menuRoots,
                                             PhaseTiming timing) throws IOException {
        var registration = new ShellIdentityRegistration(state, programs, menuRoots);
        try {
            timing.mark("lock");
            var saved = registration.readJournal();
            boolean resume = registration.canResume(host, saved);
            timing.mark("resume");
            if (resume) {
                LOG.info("SMTC 身份修复完整，直接复用现有入口，无需重新创建。");
                return registration;
            }
            boolean repaired = registration.repairApplied(host, saved);
            timing.mark("repair");
            if (repaired) {
                LOG.info("已自动修复受损的 SMTC 身份关联，原入口备份保持不变。");
                return registration;
            }
            if (registration.restore(saved)) LOG.info("已自动恢复上次未完成的 SMTC 修复状态，继续重新绑定应用身份。");
            timing.mark("restore");
            registration.apply(host);
            timing.mark("apply");
            return registration;
        } catch (IOException | RuntimeException | Error error) {
            try { registration.revoke(); } catch (Exception rollback) { error.addSuppressed(rollback); }
            throw error;
        }
    }

    private void apply(HostApplication host) throws IOException {
        var registry = new UserIdentityRegistry(host.appId());
        var state = new Properties();
        state.setProperty("active", "true");
        state.setProperty("appId", host.appId());
        menu.prepare(state, host);
        String[] replacements = {"Salt Player for Windows", host.icon().toString()};
        for (int i = 0; i < VALUES.length; i++) {
            var previous = registry.read(VALUES[i]);
            state.setProperty(VALUES[i] + ".before", previous == null ? "absent" : previous.encode());
            state.setProperty(VALUES[i] + ".after", UserIdentityRegistry.Value.text(replacements[i]).encode());
        }
        save(state); // Journal must reach disk before any externally visible registration changes.
        for (String name : VALUES) registry.write(name, UserIdentityRegistry.Value.decode(state.getProperty(name + ".after")));
        menu.activate(state);
        state.setProperty("phase", "applied");
        save(state);
        changed = true;
    }

    boolean changedThisRun() { return changed; }
    Path stateDirectory() { return stateDirectory; }

    private Properties readJournal() throws IOException {
        if (Files.notExists(journal)) return null;
        var state = new Properties();
        try (var input = Files.newInputStream(journal)) {
            state.load(input);
            if ("false".equals(state.getProperty("active")) && state.size() == 1) return null;
            if (!"true".equals(state.getProperty("active"))
                    || !"applied".equals(state.getProperty("phase", "applied"))) {
                throw new IOException("Invalid recovery state");
            }
            HostApplication.checkedAppId(state.getProperty("appId"));
            // Missing before values must never be interpreted as permission to remove a value.
            for (String name : VALUES) {
                if (!state.containsKey(name + ".before")
                        || UserIdentityRegistry.Value.decode(state.getProperty(name + ".after")) == null) {
                    throw new IOException("Incomplete registry backup: " + name);
                }
                UserIdentityRegistry.Value.decode(state.getProperty(name + ".before"));
            }
            menu.validateBackup(state);
            return state;
        } catch (IllegalArgumentException | IndexOutOfBoundsException | NullPointerException malformed) {
            throw new IOException("Invalid recovery journal", malformed);
        }
    }

    private boolean canResume(HostApplication host, Properties state) throws IOException {
        if (state == null || !"applied".equals(state.getProperty("phase"))) return false;
        var registry = new UserIdentityRegistry(host.appId());
        String[] wanted = {"Salt Player for Windows", host.icon().toString()};
        for (int i = 0; i < VALUES.length; i++) {
            if (!UserIdentityRegistry.same(registry.read(VALUES[i]), UserIdentityRegistry.Value.text(wanted[i]))) return false;
        }
        return menu.isApplied(state, host);
    }

    private boolean repairApplied(HostApplication host, Properties state) throws IOException {
        if (state == null) return false;
        if (!"applied".equals(state.getProperty("phase")) || !host.appId().equals(state.getProperty("appId"))) return false;
        String[] wanted = {"Salt Player for Windows", host.icon().toString()};
        for (int i = 0; i < VALUES.length; i++) {
            if (!UserIdentityRegistry.same(UserIdentityRegistry.Value.decode(state.getProperty(VALUES[i] + ".after")),
                    UserIdentityRegistry.Value.text(wanted[i]))) return false;
        }
        menu.repairKnownDamage(state, host);
        if (!menu.isApplied(state, host)) return false;
        var registry = new UserIdentityRegistry(host.appId());
        for (int i = 0; i < VALUES.length; i++) {
            var value = UserIdentityRegistry.Value.text(wanted[i]);
            if (!UserIdentityRegistry.same(registry.read(VALUES[i]), value)) registry.write(VALUES[i], value);
        }
        changed = true;
        return true;
    }

    private boolean restore() throws IOException {
        return restore(readJournal());
    }

    private boolean restore(Properties state) throws IOException {
        if (state == null) return false;
        var registry = new UserIdentityRegistry(state.getProperty("appId"));
        for (String name : VALUES) {
            var expected = UserIdentityRegistry.Value.decode(state.getProperty(name + ".after"));
            if (UserIdentityRegistry.same(registry.read(name), expected)) {
                registry.write(name, UserIdentityRegistry.Value.decode(state.getProperty(name + ".before")));
            } else {
                LOG.info("保留已由其他程序修改的身份字段：" + name);
            }
        }
        menu.restore(state);
        var inactive = new Properties();
        inactive.setProperty("active", "false");
        save(inactive);
        return true;
    }

    private void save(Properties state) throws IOException {
        // Force the recovery record before making registry or Start menu changes.
        Path next = stateDirectory.resolve("identity.next.properties");
        try (var output = Files.newOutputStream(next)) { state.store(output, "SPW SMTC Fix recovery state"); }
        try (var file = FileChannel.open(next, StandardOpenOption.WRITE)) { file.force(true); }
        Files.move(next, journal, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    synchronized void revoke() throws IOException {
        if (closed) {
            try (var recovery = new ShellIdentityRegistration(stateDirectory, programs, menuRoots)) { recovery.restore(); }
        } else {
            try { restore(); } finally { close(); }
        }
    }

    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        try { lock.release(); }
        finally { channel.close(); }
    }
}
