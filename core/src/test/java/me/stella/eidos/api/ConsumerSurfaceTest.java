package me.stella.eidos.api;

import me.stella.eidos.effects.sfx.SfxDispatcher;
import me.stella.eidos.execution.contract.EidosExecutor;
import me.stella.eidos.execution.contract.EngineExecutor;
import me.stella.eidos.execution.engine.ResilientExecutionEngine;
import me.stella.eidos.execution.engine.ScopedExecutor;
import me.stella.eidos.platform.spatial.PlayerLocator;
import me.stella.eidos.platform.spatial.PlayerSpatialIndex;
import me.stella.eidos.testsupport.FakeSyncDispatcher;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The types plugins receive must not expose engine lifecycle or engine-only members. */
class ConsumerSurfaceTest {

    private static Set<String> names(Class<?> type) {
        return java.util.Arrays.stream(type.getMethods()).map(Method::getName).collect(Collectors.toSet());
    }

    @Test
    void consumerExecutorHasNoEngineLifecycle() {
        Set<String> names = names(EidosExecutor.class);
        for (String engineOnly : new String[]{"close", "markShuttingDown", "isClosed", "reportUnhandled",
                "tryExecute", "transition"}) {
            assertFalse(names.contains(engineOnly), engineOnly + " must not be on EidosExecutor");
        }
        assertFalse(AutoCloseable.class.isAssignableFrom(EidosExecutor.class));
        try (FakeSyncDispatcher sync = new FakeSyncDispatcher();
             ResilientExecutionEngine engine = new ResilientExecutionEngine(Logger.getLogger("ConsumerSurfaceTest"), sync, 2)) {
            EidosExecutor scoped = new ScopedExecutor(engine, "TestPlugin");
            assertFalse(scoped instanceof EngineExecutor, "scoped executor must not expose EngineExecutor");
            assertFalse(scoped instanceof AutoCloseable, "scoped executor must not be AutoCloseable");
        }
    }

    @Test
    void engineExecutorCarriesTheLifecycle() {
        assertTrue(EidosExecutor.class.isAssignableFrom(EngineExecutor.class));
        Set<String> names = names(EngineExecutor.class);
        for (String member : new String[]{"close", "markShuttingDown", "isClosed", "reportUnhandled", "tryExecute"}) {
            assertTrue(names.contains(member), member);
        }
    }

    @Test
    void serviceHasNoEngineHandlesOrAliases() {
        Set<String> names = names(EidosService.class);
        for (String removed : new String[]{"executor", "spatialIndex", "hudBridge", "worldBridge", "itemNbtBridge"}) {
            assertFalse(names.contains(removed), removed + " must not be on EidosService");
        }
        assertEquals(PlayerLocator.class, methodReturn(EidosService.class, "players"));
    }

    @Test
    void playerLocatorOnlyHasQueries() {
        assertEquals(Set.of("point", "size", "nearby"), names(PlayerLocator.class));
        assertTrue(PlayerLocator.class.isAssignableFrom(PlayerSpatialIndex.class));
    }

    @Test
    void sfxConsumerSurfacesHideEngineLifecycle() {
        assertEquals(SfxDispatcher.class, methodReturn(EidosService.class, "sfx"));
        assertEquals(ScopeSfx.class, methodReturn(EidosScope.class, "sfx"));
        Set<String> sfxNames = names(SfxDispatcher.class);
        Set<String> scopeSfxNames = names(ScopeSfx.class);
        for (String internal : new String[]{"tickNow", "shutdown", "cancelOwnedBy", "forgetPlayer",
                "activePlaybacks", "dispatchedFrames", "dispatchedPackets", "droppedPlaybacks",
                "compiledCache", "dictionary"}) {
            assertFalse(sfxNames.contains(internal), internal + " must not be on SfxDispatcher");
            assertFalse(scopeSfxNames.contains(internal), internal + " must not be on ScopeSfx");
        }
    }

    @Test
    void sfxPublicSurfaceIsMarkedExperimental() throws Exception {
        java.nio.file.Path root = java.nio.file.Path.of("src/main/java");
        if (!java.nio.file.Files.isDirectory(root)) {
            root = java.nio.file.Path.of("core/src/main/java");
        }
        // @ApiStatus.Experimental has CLASS retention, so verify directly against source files.
        String[] paths = {
                "me/stella/eidos/effects/sfx/package-info.java",
                "me/stella/eidos/effects/sfx/SfxDispatcher.java",
                "me/stella/eidos/api/ScopeSfx.java",
                "me/stella/eidos/effects/sfx/SfxId.java",
                "me/stella/eidos/effects/sfx/SfxInfo.java",
                "me/stella/eidos/effects/sfx/SfxLoadReport.java",
                "me/stella/eidos/effects/sfx/SfxRequest.java",
                "me/stella/eidos/effects/sfx/SfxConfig.java"
        };
        for (String rel : paths) {
            String src = java.nio.file.Files.readString(root.resolve(rel));
            assertTrue(src.contains("@ApiStatus.Experimental"), rel + " must be marked @ApiStatus.Experimental");
        }
    }

    private static Class<?> methodReturn(Class<?> type, String name) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name)) {
                return method.getReturnType();
            }
        }
        throw new AssertionError("no method " + name);
    }
}
