package me.stella.eidos.platform.lifecycle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReloadGuardTest {

    private static final List<String> DEPS = List.of("Alpha", "Beta");

    @ParameterizedTest
    @ValueSource(strings = {
            "/plugman reload Eidos", "plugman reload Eidos", "/PlugMan RELOAD eidos", "/plugman   reload   Eidos  ",
            "/plugmanx:plugman reload Eidos", "/plugmanx reload Eidos", "/plugman reload \"Eidos\"",
            "/plugman unload Eidos", "/plugman disable Eidos", "/plugman reload all", "/plugman reload *",
            "/plugman reload Other Eidos"
    })
    void blocksWhenDependentsExist(String line) {
        ReloadGuard.Verdict v = ReloadGuard.evaluate(line, "Eidos", DEPS);
        assertTrue(v.blocked(), line);
        assertTrue(v.message().contains("Alpha") && v.message().contains("Beta"), v.message());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/plugman reload Eidos", "/plugman unload Eidos", "/plugman disable Eidos", "/plugman reload all",
            "/plugman reload *"
    })
    void allowsWhenNoDependents(String line) {
        assertFalse(ReloadGuard.evaluate(line, "Eidos", List.of()).blocked(), line);
        assertFalse(ReloadGuard.evaluate(line, "Eidos", null).blocked(), line);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/plugman restart Eidos", "plugman restart \"eidos\"", "/plugmanx:plugman restart EIDOS"})
    void restartAlwaysBlocked(String line) {
        for (List<String> deps : List.of(DEPS, List.<String>of())) {
            ReloadGuard.Verdict v = ReloadGuard.evaluate(line, "Eidos", deps);
            assertTrue(v.blocked(), line);
            assertTrue(v.message().contains("reload") && v.message().contains("restart the server"), v.message());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/plugman info Eidos", "/plugman reload EidosAddon", "/plugman restart Other", "/plugman unload Other",
            "/plugman load Eidos", "/plugman enable Eidos", "/plugman reload", "/plugman", "/say reload Eidos",
            "/reload", "/other reload Eidos", "", "/"
    })
    void unrelatedCommandsAllowed(String line) {
        assertFalse(ReloadGuard.evaluate(line, "Eidos", DEPS).blocked(), line);
    }

    @Test
    void nullInputsAllowed() {
        assertFalse(ReloadGuard.evaluate(null, "Eidos", DEPS).blocked());
    }
}
