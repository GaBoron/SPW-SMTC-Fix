package io.github.gaboron.spwsmtcfix;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.WString;
import com.sun.jna.platform.win32.COM.Unknown;
import com.sun.jna.platform.win32.Guid;
import com.sun.jna.platform.win32.Ole32;
import com.sun.jna.platform.win32.WinDef.DWORD;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.ptr.IntByReference;
import java.nio.file.Path;

/** Small, Unicode-only bindings to the documented ShellLink/PropertyStore COM interfaces. */
final class WindowsShellLink implements AutoCloseable {
    private static final Guid.GUID CLSID = new Guid.GUID("{00021401-0000-0000-C000-000000000046}");
    private static final Guid.GUID IID_LINK = new Guid.GUID("{000214F9-0000-0000-C000-000000000046}");
    private static final String IID_PROPERTIES = "{886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99}";
    private static final String IID_PERSIST = "{0000010B-0000-0000-C000-000000000046}";
    private final ComPointer link;
    private final boolean uninitialize;

    WindowsShellLink() {
        int hr = Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_APARTMENTTHREADED).intValue();
        // An existing MTA also supports in-process ShellLink. Do not uninitialize its apartment.
        if (hr < 0 && hr != 0x80010106) check(hr);
        uninitialize = hr >= 0;
        var result = new PointerByReference();
        try {
            check(Ole32.INSTANCE.CoCreateInstance(CLSID, null, 1, IID_LINK, result).intValue());
            link = new ComPointer(result.getValue());
        } catch (RuntimeException | Error error) {
            if (uninitialize) Ole32.INSTANCE.CoUninitialize();
            throw error;
        }
    }

    void write(Path destination, HostApplication host) {
        writeLauncher(destination, host, host.executable(), "");
    }

    private void writeLauncher(Path destination, HostApplication host, Path executable, String arguments) {
        link.call(20, new WString(executable.toString())); // IShellLinkW.SetPath
        link.call(9, new WString(executable.getParent().toString()));
        link.call(11, new WString(arguments));
        link.call(7, new WString("SPW SMTC Fix: Steam media application identity"));
        bindAndSave(destination, host);
    }

    void bindExisting(Path source, HostApplication host) {
        try (var persist = link.query(IID_PERSIST)) { persist.call(5, new WString(source.toString()), 2); } // STGM_READWRITE
        bindAndSave(source, host);
    }

    void retargetExisting(Path source, HostApplication host) {
        try (var persist = link.query(IID_PERSIST)) { persist.call(5, new WString(source.toString()), 2); }
        writeLauncher(source, host, host.executable(), "");
    }

    private void bindAndSave(Path destination, HostApplication host) {
        link.call(17, new WString(host.icon().toString()), 0);
        try (var properties = link.query(IID_PROPERTIES)) {
            // VT_LPWSTR PROPVARIANT: union at byte 8; 24 bytes on x64, 16 on x86.
            try (var variant = new Memory(Native.POINTER_SIZE == 8 ? 24 : 16);
                 var text = new Memory((host.appId().length() + 1L) * Native.WCHAR_SIZE)) {
                variant.clear();
                text.setWideString(0, host.appId());
                variant.setShort(0, (short) 31);
                variant.setPointer(8, text);
                properties.call(6, new AppIdProperty(), variant);
                properties.call(7);
            }
        }
        try (var persist = link.query(IID_PERSIST)) {
            persist.call(6, new WString(destination.toString()), 1);
        }
    }

    /** Read back the persisted property before publishing the shortcut to the Start menu. */
    private void load(Path source) {
        try (var persist = link.query(IID_PERSIST)) { persist.call(5, new WString(source.toString()), 0); }
    }

    record Identity(String appId, boolean iconMatches, Destination destination) {}

    Identity readIdentity(Path source, Path icon) {
        load(source);
        return new Identity(readAppId(), hasIcon(icon), readDestination());
    }

    String readAppId(Path source) {
        load(source);
        return readAppId();
    }

    private String readAppId() {
        try (var properties = link.query(IID_PROPERTIES);
             var variant = new Memory(Native.POINTER_SIZE == 8 ? 24 : 16)) {
            variant.clear();
            properties.call(5, new AppIdProperty(), variant);
            try {
                if (variant.getShort(0) != 31) throw new IllegalStateException("快捷方式未保存字符串应用 ID");
                return variant.getPointer(8).getWideString(0);
            } finally {
                // GetValue allocates this LPWSTR with CoTaskMemAlloc; the variant holds no other objects.
                if (variant.getShort(0) == 31) Ole32.INSTANCE.CoTaskMemFree(variant.getPointer(8));
            }
        }
    }

    Destination readDestination(Path source) {
        load(source);
        return readDestination();
    }

    private Destination readDestination() {
        char[] target = new char[32768];
        char[] arguments = new char[32768];
        link.call(3, target, target.length, Pointer.NULL, 0); // IShellLinkW.GetPath
        link.call(10, arguments, arguments.length);
        return new Destination(Native.toString(target), Native.toString(arguments));
    }

    record Destination(String target, String arguments) {}

    private boolean hasIcon(Path icon) {
        char[] path = new char[32768];
        var index = new IntByReference();
        link.call(16, path, path.length, index);
        String value = Native.toString(path);
        return !value.isBlank() && index.getValue() == 0 && Path.of(value).toAbsolutePath().normalize().equals(icon.toAbsolutePath().normalize());
    }

    @Override public void close() {
        try { link.close(); }
        finally { if (uninitialize) Ole32.INSTANCE.CoUninitialize(); }
    }

    private static void check(int hr) {
        if (hr < 0) throw new IllegalStateException("Windows Shell HRESULT 0x" + Integer.toHexString(hr));
    }

    @Structure.FieldOrder({"fmtid", "pid"})
    public static final class AppIdProperty extends Structure {
        public Guid.GUID fmtid = new Guid.GUID("{9F4C2855-9F79-4B39-A8D0-E1D42DE1D5F3}");
        public DWORD pid = new DWORD(5);
    }

    private static final class ComPointer extends Unknown implements AutoCloseable {
        ComPointer(Pointer pointer) { super(pointer); }
        void call(int slot, Object... arguments) {
            var all = new Object[arguments.length + 1];
            all[0] = getPointer();
            System.arraycopy(arguments, 0, all, 1, arguments.length);
            check(_invokeNativeInt(slot, all));
        }
        ComPointer query(String iid) {
            var result = new PointerByReference();
            check(QueryInterface(new Guid.REFIID(new Guid.IID(iid)), result).intValue());
            return new ComPointer(result.getValue());
        }
        @Override public void close() { Release(); }
    }
}
