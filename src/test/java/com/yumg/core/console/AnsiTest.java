package com.yumg.core.console;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 颜色开关和样式拼接。
 */
class AnsiTest {

    @AfterEach
    void resetMode() {
        Ansi.setMode(Ansi.Mode.AUTO);
    }

    @Test
    void alwaysWrapsTextWithAllStyleCodes() {
        Ansi.setMode(Ansi.Mode.ALWAYS);

        assertEquals("\u001B[1;36mapp\u001B[0m", Ansi.style("app", Ansi.Style.BOLD, Ansi.Style.CYAN));
    }

    @Test
    void textIsUnchangedWhenDisabledEmptyOrUnstyled() {
        Ansi.setMode(Ansi.Mode.ALWAYS);
        assertEquals("", Ansi.style("", Ansi.Style.RED));
        assertEquals("app", Ansi.style("app"));

        Ansi.setMode(Ansi.Mode.NEVER);
        assertEquals("app", Ansi.style("app", Ansi.Style.RED));
    }

    @Test
    void styleLookupIgnoresCaseAndWhitespace() {
        assertEquals(Ansi.Style.CYAN, Ansi.Style.of(" Cyan "));
        assertNull(Ansi.Style.of("pink"));
    }
}
