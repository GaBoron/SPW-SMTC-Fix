package io.github.gaboron.spwsmtcfix;

import com.sun.jna.platform.win32.Advapi32Util;
import com.sun.jna.platform.win32.WinReg;
import com.xuncorp.spw.workshop.api.Channel;
import com.xuncorp.spw.workshop.api.PluginContext;
import java.awt.Desktop;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.logging.*;

/** Opt-in Windows integration check. Never use the real Programs folder or player identity. */
public final class IdentityChecks {
    private static final Map<String, List<Long>> samples = new LinkedHashMap<>();
    private static final Logger log = Logger.getLogger("SPW SMTC Fix");
    private static String scenario;

    public static void main(String[] args) throws Exception {
        log.setUseParentHandlers(false);
        log.setLevel(Level.FINE);
        log.addHandler(new Handler() {
            public void publish(LogRecord record) {
                if (record.getLevel() != Level.FINE || !record.getMessage().contains(" ns ")) return;
                for (String field : record.getMessage().split(" ns ")[1].split(" ")) {
                    String[] parts = field.split("=");
                    sample(parts[0], Long.parseLong(parts[1]));
                }
            }
            public void flush() {}
            public void close() {}
        });
        for (var channel : Channel.values()) {
            scenario = channel.name();
            var context = new PluginContext("test", "1", ".", "1", channel);
            for (int i = 0; i < 21; i++) {
                long start = System.nanoTime();
                var plugin = new SmtcFixPlugin(context);
                sample("constructor", System.nanoTime() - start);
                if (channel == Channel.MS) plugin.start();
            }
        }
        Path root = Files.createTempDirectory("smtc-check-").toRealPath();
        Path exe = Path.of(System.getProperty("java.home"), "bin", "java.exe");
        var host = new HostApplication(exe, exe, "SMTC.Check." + UUID.randomUUID());
        String key = "Software\\Classes\\AppUserModelId\\" + host.appId();
        var hive = WinReg.HKEY_CURRENT_USER;
        require(!Advapi32Util.registryKeyExists(hive, key));
        try {
            exercise(root, host);
            checkSteamUrl(root, host);
        } finally {
            if (Advapi32Util.registryKeyExists(hive, key)) Advapi32Util.registryDeleteKey(hive, key);
            require(root.equals(root.toRealPath()) && Desktop.getDesktop().moveToTrash(root.toFile()));
        }
        samples.forEach((name, times) -> {
            long first = times.getFirst();
            var sorted = times.stream().skip(1).sorted().toList();
            System.out.printf(Locale.ROOT, "%s first %.3f median %.3f ms (n=%d)%n",
                    name, first / 1e6, sorted.get(sorted.size() / 2) / 1e6, sorted.size());
        });
    }

    private static void exercise(Path root, HostApplication host) throws Exception {
        Path programs = Files.createDirectory(root.resolve("Programs"));
        Path link = programs.resolve("original.lnk");
        try (var shell = new WindowsShellLink()) {
            shell.write(link, new HostApplication(host.executable(), host.icon(), "Original." + host.appId()));
        }
        byte[] original = Files.readAllBytes(link);
        var registry = new UserIdentityRegistry(host.appId());
        var before = UserIdentityRegistry.Value.text("original");
        registry.write("DisplayName", before);
        Path state = root.resolve("state");
        Path journal = state.resolve("identity.properties");
        for (int i = 0; i < 7; i++) {
            var first = install("first", host, state, programs, true);
            try {
                ShellIdentityRegistration.install(host, state, programs);
                throw new AssertionError("lock conflict ignored");
            } catch (OverlappingFileLockException expected) {
                // Same JVM, same file.
            }
            stop(first);
            byte[] applied = Files.readAllBytes(journal);
            for (int j = 0; j < 10; j++) stop(install("resume", host, state, programs, false));
            require(Arrays.equals(applied, Files.readAllBytes(journal)));
            registry.write("DisplayName", before);
            stop(install("repair", host, state, programs, true));
            require(UserIdentityRegistry.same(registry.read("DisplayName"),
                    UserIdentityRegistry.Value.text("Salt Player for Windows")));
            // Simulate exit after publishing the shortcut but before the applied marker.
            var pending = new Properties();
            try (var in = Files.newInputStream(journal)) { pending.load(in); }
            var corrupt = (Properties) pending.clone();
            corrupt.remove("IconUri.before");
            try (var out = Files.newOutputStream(journal)) { corrupt.store(out, null); }
            byte[] damaged = Files.readAllBytes(journal);
            byte[] bound = Files.readAllBytes(link);
            try (var ignored = ShellIdentityRegistration.install(host, state, programs)) {
                throw new AssertionError("incomplete backup accepted");
            } catch (java.io.IOException expected) {
                require(Arrays.equals(damaged, Files.readAllBytes(journal)));
                require(Arrays.equals(bound, Files.readAllBytes(link)));
                require(registry.read("IconUri") != null);
            }
            pending.remove("phase");
            try (var out = Files.newOutputStream(journal)) { pending.store(out, null); }
            var recovered = install("recover", host, state, programs, true);
            long start = System.nanoTime();
            recovered.revoke();
            sample("disable", System.nanoTime() - start);
            require(Arrays.equals(original, Files.readAllBytes(link)));
            require(UserIdentityRegistry.same(registry.read("DisplayName"), before));
            require(registry.read("IconUri") == null);
        }
    }

    private static void checkSteamUrl(Path root, HostApplication host) throws Exception {
        Path programs = Files.createDirectory(root.resolve("Steam"));
        Path state = root.resolve("url-state");
        Path url = programs.resolve("Player.url");
        Path link = programs.resolve("Player.lnk");
        byte[] original = "[InternetShortcut]\r\nURL=steam://run/3009140\r\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(url, original);
        var registry = new UserIdentityRegistry(host.appId());
        var external = UserIdentityRegistry.Value.text("external");
        for (int i = 0; i < 2; i++) {
            var active = install("convert", host, state, programs, true);
            require(Files.notExists(url) && Files.isRegularFile(link));
            registry.write("DisplayName", external);
            active.revoke();
            require(Files.notExists(link) && Arrays.equals(original, Files.readAllBytes(url)));
            require(UserIdentityRegistry.same(external, registry.read("DisplayName")));
        }
    }

    private static RegistrationLifetime install(String name, HostApplication host, Path state,
                                                Path programs, boolean changed) throws Exception {
        scenario = name;
        var timing = new PhaseTiming();
        long start = System.nanoTime();
        var registration = ShellIdentityRegistration.install(host, state, programs, List.of(programs), timing);
        sample("install", System.nanoTime() - start);
        timing.report(name);
        var lifetime = new RegistrationLifetime(registration);
        require(registration.changedThisRun() == changed);
        return lifetime;
    }

    private static void stop(RegistrationLifetime lifetime) throws Exception {
        long start = System.nanoTime();
        lifetime.close();
        sample("stop", System.nanoTime() - start);
    }

    private static void sample(String name, long nanos) {
        samples.computeIfAbsent(scenario + "." + name, ignored -> new ArrayList<>()).add(nanos);
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError(scenario);
    }
}
