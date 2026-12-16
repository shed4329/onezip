package cn.shed4329.onezip;

import org.junit.jupiter.api.Test;
import java.nio.charset.Charset;
import static org.junit.jupiter.api.Assertions.*;

class WindowsCommandLineTest {
    private static final Charset ANSI = Charset.forName("windows-1252");

    @Test void restoresOnlyMatchingNativeArguments() {
        assertArrayEquals(new String[]{"--cli", "中文.txt", "literal?.txt"},
                WindowsCommandLine.reconcile(new String[]{"--cli", "??.txt", "literal?.txt"},
                        new String[]{"--cli", "中文.txt", "literal?.txt"}, ANSI));
    }

    @Test void refusesMismatchedOrExpandedArguments() {
        String[] arguments = {"--cli", "??.txt"};
        assertSame(arguments, WindowsCommandLine.reconcile(arguments,
                new String[]{"--other", "中文.txt"}, ANSI));
        assertSame(arguments, WindowsCommandLine.reconcile(arguments, new String[]{"@args"}, ANSI));
    }

    @Test void restoresSupplementaryCharactersReplacedPerUtf16Unit() {
        assertArrayEquals(new String[]{"中文🚀.txt"},
                WindowsCommandLine.reconcile(new String[]{"????.txt"},
                        new String[]{"中文🚀.txt"}, ANSI));
    }
}
