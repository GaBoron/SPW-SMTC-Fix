package io.github.gaboron.spwsmtcfix;

import com.sun.jna.platform.win32.Advapi32Util;
import com.sun.jna.platform.win32.WinReg;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

final class SteamLauncher {
    static Path executable() throws IOException {
        String key = "Software\\Valve\\Steam";
        if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, key, "SteamExe")) {
            Path steam = Path.of(Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, key, "SteamExe"));
            if (Files.isRegularFile(steam)) return steam;
        }
        if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, key, "SteamPath")) {
            Path steam = Path.of(Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, key, "SteamPath")).resolve("steam.exe");
            if (Files.isRegularFile(steam)) return steam;
        }
        throw new IOException("无法找到 Steam.exe，保留当前椒盐进程");
    }
    private SteamLauncher() {}
}
