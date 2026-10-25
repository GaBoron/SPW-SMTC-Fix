package io.github.gaboron.spwsmtcfix;

import com.sun.jna.platform.win32.Ole32;
import com.sun.jna.platform.win32.Shell32;
import com.sun.jna.ptr.PointerByReference;
import java.nio.file.Files;
import java.nio.file.Path;

record HostApplication(Path executable, Path icon, String appId) {
    static HostApplication current() {
        Path exe = Path.of(ProcessHandle.current().info().command()
                .orElseThrow(() -> new IllegalStateException("无法取得宿主程序路径"))).toAbsolutePath().normalize();
        if (!exe.getFileName().toString().equalsIgnoreCase("Salt Player for Windows.exe") || !Files.isRegularFile(exe)) {
            throw new IllegalStateException("当前进程不是 Steam 版椒盐：" + exe);
        }
        Path icon = exe.getParent().resolve("app/resources/icon.ico");
        if (!Files.isRegularFile(icon)) throw new IllegalStateException("未找到椒盐原版图标：" + icon);
        var pointer = new PointerByReference();
        int hr = Shell32.INSTANCE.GetCurrentProcessExplicitAppUserModelID(pointer).intValue();
        String id = exe.getFileName().toString();
        if (hr >= 0 && pointer.getValue() != null) {
            try { id = pointer.getValue().getWideString(0); }
            finally { Ole32.INSTANCE.CoTaskMemFree(pointer.getValue()); }
        }
        return new HostApplication(exe, icon, checkedAppId(id));
    }

    static String checkedAppId(String id) {
        if (id == null || id.isBlank() || id.length() > 128 || id.chars().anyMatch(c -> c < 32 || c == '\\' || c == '/')) {
            throw new IllegalArgumentException("无效的应用 ID");
        }
        return id;
    }
}
