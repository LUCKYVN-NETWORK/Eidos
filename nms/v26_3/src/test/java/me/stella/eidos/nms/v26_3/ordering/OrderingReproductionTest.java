package me.stella.eidos.nms.v26_3.ordering;

import me.stella.eidos.nms.v26_3.testsupport.ServerLibs;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Replays each frame ordering scenario with real 26.3 packets and the real frame/entity code. Every scenario
 * closes its frames in the opposite order of the one they were built in, asserts from the delivery log that the
 * inversion really happened, and requires the client to end exactly at the server's position and metadata.
 * One line per scenario, followed by the packets the client received in delivery order, goes to
 * {@code ordering-results.txt} under the build directory ({@code eidos.build.dir}, default {@code target}).
 */
class OrderingReproductionTest {

    @BeforeAll
    static void requireServerLibraries() {
        ServerLibs.assumeAvailable();
    }

    static synchronized void record(String file, List<String> lines) throws Exception {
        Path path = Path.of(System.getProperty("eidos.build.dir", "target"), file);
        Files.createDirectories(path.getParent());
        Files.write(path, lines, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        lines.forEach(System.out::println);
    }

    private static void check(OrderingScenarios.Outcome o) throws Exception {
        record("ordering-results.txt", List.of(o.line("REPLAY"), o.deliveryLine("REPLAY")));
        if (o.inverted() != null) {
            assertTrue(o.inverted(), "the scenario did not invert delivery: " + o.deliveryLine("REPLAY"));
        }
        assertTrue(o.positionError() < OrderingScenarios.TOLERANCE,
                "client position diverged: " + o.line("REPLAY") + " " + o.delivery());
        assertEquals(0, o.metaMismatch(), "client metadata diverged: " + o.line("REPLAY") + " " + o.delivery());
    }

    @Test
    void deltaThenDelta() throws Exception {
        check(OrderingScenarios.deltaThenDelta());
    }

    @Test
    void syncThenDelta() throws Exception {
        check(OrderingScenarios.syncThenDelta());
    }

    @Test
    void deltaThenSync() throws Exception {
        check(OrderingScenarios.deltaThenSync());
    }

    @Test
    void metadataInversion() throws Exception {
        check(OrderingScenarios.metadataInversion());
    }

    @Test
    void spawnVersusMove() throws Exception {
        check(OrderingScenarios.spawnVersusMove());
    }

    @Test
    void respawnThenStaleDelta() throws Exception {
        check(OrderingScenarios.respawnThenStaleDelta());
    }

    @Test
    void respawnThenStaleMetadata() throws Exception {
        check(OrderingScenarios.respawnThenStaleMetadata());
    }

    @Test
    void removeThenStaleDelta() throws Exception {
        check(OrderingScenarios.removeThenStaleDelta());
    }
}
