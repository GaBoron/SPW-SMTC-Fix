package io.github.gaboron.spwsmtcfix;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/** Recognize an existing launcher before binding its identity, without creating a duplicate entry. */
final class ExistingStartMenuEntry {
    private static final Logger LOG = Logger.getLogger("SPW SMTC Fix");
    private static final Pattern STEAM_ARGUMENT = Pattern.compile("(?i)(?:^|\\s)-applaunch\\s+3009140(?:\\s|$)");

    static Optional<Path> find(HostApplication host, List<Path> roots, Path ownedShortcut) throws IOException {
        for (Path root : roots) {
            if (!Files.isDirectory(root)) continue;
            try (var files = Files.walk(root)) {
                var candidates = files.filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                        && !file.toAbsolutePath().normalize().equals(ownedShortcut.toAbsolutePath().normalize()))
                        .iterator();
                while (candidates.hasNext()) {
                    Path candidate = candidates.next();
                    try {
                        if (matches(candidate, host)) return Optional.of(candidate);
                    } catch (IOException | RuntimeException error) {
                        LOG.log(Level.FINE, "无法读取开始菜单入口：" + candidate, error);
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static boolean matches(Path file, HostApplication host) throws IOException {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".url")) return isSteamUrlFile(file);
        if (!name.endsWith(".lnk")) return false;
        try (var link = new WindowsShellLink()) {
            var destination = link.readDestination(file);
            String target = destination.target();
            if (isSteamUrl(target) || isSteamUrl(destination.arguments())) return true;
            if (target.isBlank()) return false;
            Path targetPath = Path.of(target).toAbsolutePath().normalize();
            if (targetPath.equals(host.executable().toAbsolutePath().normalize())
                    && !destination.arguments().contains("--workshop-publisher")) return true;
            return targetPath.getFileName().toString().equalsIgnoreCase("steam.exe")
                    && STEAM_ARGUMENT.matcher(destination.arguments()).find();
        }
    }

    static boolean isSteamUrlFile(Path file) throws IOException {
        if (Files.size(file) > 65536) return false;
        byte[] data = Files.readAllBytes(file);
        var encoding = data.length >= 2 && data[0] == (byte) 0xff && data[1] == (byte) 0xfe
                ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_8;
        return new String(data, encoding).lines().map(String::strip)
                .filter(line -> line.regionMatches(true, 0, "URL=", 0, 4))
                .anyMatch(line -> isSteamUrl(line.substring(4).strip()));
    }

    private static boolean isSteamUrl(String value) {
        return value.equalsIgnoreCase("steam://rungameid/3009140")
                || value.equalsIgnoreCase("steam://run/3009140")
                || value.equalsIgnoreCase("steam://run/3009140/");
    }

    private ExistingStartMenuEntry() {}
}
