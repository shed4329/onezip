package cn.shed4329.onezip;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.nio.charset.Charset;
import java.util.Locale;

/** Recovers Windows Unicode arguments lost by the JDK 21 native launcher. */
final class WindowsCommandLine {
    private WindowsCommandLine() {}

    interface Kernel extends StdCallLibrary {
        Pointer GetCommandLineW();
        Pointer LocalFree(Pointer memory);
    }

    interface Shell extends StdCallLibrary {
        Pointer CommandLineToArgvW(Pointer commandLine, IntByReference count);
    }

    static String[] recover(String[] args) {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")
                || java.util.Arrays.stream(args).noneMatch(arg -> arg.indexOf('?') >= 0)) return args;
        try {
            Kernel kernel = Native.load("kernel32", Kernel.class);
            Shell shell = Native.load("shell32", Shell.class);
            IntByReference count = new IntByReference();
            Pointer argv = shell.CommandLineToArgvW(kernel.GetCommandLineW(), count);
            if (argv == null) return args;
            try {
                int start = count.getValue() - args.length;
                if (start < 1) return args;
                String[] nativeArgs = new String[args.length];
                for (int i = 0; i < args.length; i++)
                    nativeArgs[i] = argv.getPointer((long) (start + i) * Native.POINTER_SIZE).getWideString(0);
                return reconcile(args, nativeArgs, Charset.forName(System.getProperty("native.encoding")));
            } finally {
                kernel.LocalFree(argv);
            }
        } catch (LinkageError | RuntimeException e) {
            return args;
        }
    }

    static String[] reconcile(String[] args, String[] nativeArgs, Charset nativeCharset) {
        if (args.length != nativeArgs.length) return args;
        for (int i = 0; i < args.length; i++) {
            String lossy = new String(nativeArgs[i].getBytes(nativeCharset), nativeCharset);
            StringBuilder utf16Lossy = new StringBuilder();
            for (int j = 0; j < nativeArgs[i].length(); j++) {
                String unit = nativeArgs[i].substring(j, j + 1);
                utf16Lossy.append(new String(unit.getBytes(nativeCharset), nativeCharset));
            }
            if (!args[i].equals(nativeArgs[i]) && !args[i].equals(lossy)
                    && !args[i].contentEquals(utf16Lossy)) return args;
        }
        return nativeArgs;
    }
}
