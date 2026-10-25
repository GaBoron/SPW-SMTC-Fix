package io.github.gaboron.spwsmtcfix;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Resolve plugin-local dependencies before PF4J closes their source archive. */
final class CleanupClassPreloader {
    private static final Logger LOG = Logger.getLogger("SPW SMTC Fix");

    static boolean prepare(ClassLoader loader) {
        try (var stream = loader.getResourceAsStream("unload-cleanup-classes.txt")) {
            if (stream == null) throw new IOException("卸载清理依赖索引缺失");
            try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String name;
                int loaded = 0;
                while ((name = reader.readLine()) != null) {
                    if (name.isBlank()) continue;
                    if (!name.startsWith("io.github.gaboron.spwsmtcfix.")) throw new IOException("无效的卸载依赖索引");
                    Class.forName(name, true, loader);
                    loaded++;
                }
                if (loaded == 0) throw new IOException("卸载清理依赖索引为空");
            }
            return true;
        } catch (Exception | LinkageError error) {
            LOG.log(Level.WARNING, "无法准备安全卸载依赖，本次不启用身份修复。", error);
            return false;
        }
    }

    private CleanupClassPreloader() {}
}
