package io.github.gaboron.spwsmtcfix;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Start a hidden successor helper and exit only after it confirms that relaunch is ready. */
final class SteamApplicationRestart {
    private final Path directory;
    private final Path executable;

    SteamApplicationRestart(Path directory, Path executable) { this.directory = directory; this.executable = executable; }

    void restart(BooleanSupplier active) throws Exception {
        if (!active.getAsBoolean()) return;
        Path steam = SteamLauncher.executable();
        Path script = directory.resolve("restart-helper.ps1");
        byte[] body;
        try (var input = getClass().getResourceAsStream("/restart-spw.ps1")) {
            if (input == null) throw new IOException("重启组件缺失");
            body = input.readAllBytes();
        }
        if (!Files.exists(script) || !Arrays.equals(body, Files.readAllBytes(script))) Files.write(script, body);
        String token = UUID.randomUUID().toString();
        Path ready = directory.resolve("restart-ready-" + token + ".tmp");
        var current = ProcessHandle.current();
        long started = current.info().startInstant().orElseThrow().toEpochMilli();
        Process helper = new ProcessBuilder(command(script, ready, token, current.pid(), started, executable, steam))
                .redirectErrorStream(true).redirectOutput(directory.resolve("restart-helper.log").toFile()).start();
        boolean handedOff = false;
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline && helper.isAlive() && active.getAsBoolean()) {
                if (Files.exists(ready) && Files.readString(ready, StandardCharsets.UTF_8).equals(token)) {
                    OwnedTemporaryFiles.delete(ready, directory);
                    if (!active.getAsBoolean()) return;
                    handedOff = true;
                    System.exit(0);
                    return;
                }
                Thread.sleep(50);
            }
            if (active.getAsBoolean()) throw new IOException("重启助手未就绪，已保留当前椒盐进程");
        } finally {
            if (!handedOff && helper.isAlive()) helper.destroyForcibly();
            if (Files.exists(ready)) OwnedTemporaryFiles.delete(ready, directory);
        }
    }

    static List<String> command(Path script, Path ready, String token, long pid, long started, Path host, Path steam) {
        Path powershell = Path.of(System.getenv("SystemRoot"), "System32/WindowsPowerShell/v1.0/powershell.exe");
        return List.of(powershell.toString(), "-NoLogo", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                "-File", script.toString(), "-HostProcessId", Long.toString(pid), "-HostStartMillis", Long.toString(started),
                "-HostExecutable", host.toString(), "-SteamExecutable", steam.toString(), "-ReadyFile", ready.toString(), "-ReadyToken", token);
    }
}
