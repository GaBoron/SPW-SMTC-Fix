package io.github.gaboron.spwsmtcfix;

import com.sun.jna.platform.win32.Advapi32;
import com.sun.jna.platform.win32.Advapi32Util;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.platform.win32.WinReg;
import com.sun.jna.ptr.IntByReference;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

/** Access only the two presentation values of one current-user application identity. */
final class UserIdentityRegistry {
    private final String keyPath;

    UserIdentityRegistry(String appId) {
        keyPath = "Software\\Classes\\AppUserModelId\\" + HostApplication.checkedAppId(appId);
    }

    Value read(String name) {
        var key = new WinReg.HKEYByReference();
        int result = Advapi32.INSTANCE.RegOpenKeyEx(WinReg.HKEY_CURRENT_USER, keyPath, 0, WinNT.KEY_QUERY_VALUE, key);
        if (result == 2) return null;
        check(result);
        try {
            var type = new IntByReference();
            var size = new IntByReference();
            result = Advapi32.INSTANCE.RegQueryValueEx(key.getValue(), name, 0, type, (byte[]) null, size);
            if (result == 2) return null;
            check(result);
            if (size.getValue() < 0 || size.getValue() > 65536) throw new IllegalStateException("注册值过大");
            byte[] data = new byte[size.getValue()];
            check(Advapi32.INSTANCE.RegQueryValueEx(key.getValue(), name, 0, type, data, size));
            return new Value(type.getValue(), Arrays.copyOf(data, size.getValue()));
        } finally { Advapi32.INSTANCE.RegCloseKey(key.getValue()); }
    }

    void write(String name, Value value) {
        if (value != null) Advapi32Util.registryCreateKey(WinReg.HKEY_CURRENT_USER, keyPath);
        var key = new WinReg.HKEYByReference();
        int result = Advapi32.INSTANCE.RegOpenKeyEx(WinReg.HKEY_CURRENT_USER, keyPath, 0, WinNT.KEY_SET_VALUE, key);
        if (result == 2 && value == null) return;
        check(result);
        try {
            result = value == null ? Advapi32.INSTANCE.RegDeleteValue(key.getValue(), name)
                    : Advapi32.INSTANCE.RegSetValueEx(key.getValue(), name, 0, value.type(), value.data(), value.data().length);
            if (!(result == 2 && value == null)) check(result);
        } finally { Advapi32.INSTANCE.RegCloseKey(key.getValue()); }
    }

    static boolean same(Value left, Value right) {
        return left == null ? right == null : right != null && left.type() == right.type() && Arrays.equals(left.data(), right.data());
    }

    record Value(int type, byte[] data) {
        static Value text(String text) { return new Value(1, (text + '\0').getBytes(StandardCharsets.UTF_16LE)); }
        String encode() { return type + ":" + Base64.getEncoder().encodeToString(data); }
        static Value decode(String encoded) {
            if (encoded == null || encoded.equals("absent")) return null;
            int colon = encoded.indexOf(':');
            return new Value(Integer.parseInt(encoded.substring(0, colon)), Base64.getDecoder().decode(encoded.substring(colon + 1)));
        }
    }

    private static void check(int result) {
        if (result != 0) throw new IllegalStateException("Windows 注册表错误 " + result);
    }
}
