package me.stella.eidos.api;

import me.stella.eidos.data.contract.ComponentLookup;
import me.stella.eidos.effects.sfx.SfxDispatcher;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The consumer-facing interfaces never expose an untyped owner and hand out no way around scope ownership. */
class ConsumerApiShapeTest {

    private static final List<Class<?>> CONSUMER_TYPES = List.of(
            EidosService.class, EidosScope.class, ScopeEntities.class, ScopeSfx.class,
            SfxDispatcher.class, ComponentLookup.class);

    @Test
    void noPublicMethodTakesOrReturnsAnUntypedObject() {
        List<String> offenders = new ArrayList<>();
        for (Class<?> type : CONSUMER_TYPES) {
            for (Method method : type.getMethods()) {
                if (method.getDeclaringClass() == Object.class || !Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                if (method.getReturnType() == Object.class) {
                    offenders.add(type.getSimpleName() + "." + method.getName() + " returns Object");
                }
                for (Class<?> parameter : method.getParameterTypes()) {
                    if (parameter == Object.class) {
                        offenders.add(type.getSimpleName() + "." + method.getName() + " takes Object");
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(), offenders.toString());
    }

    @Test
    void serviceHasNoEntityManagerAccessorAndNoScopeByName() {
        for (Method method : EidosService.class.getMethods()) {
            assertNotEquals("entities", method.getName(), "entities are created through the plugin's scope");
            if (method.getName().equals("scope")) {
                assertArrayEquals(new Class<?>[]{org.bukkit.plugin.Plugin.class}, method.getParameterTypes(),
                        "scope(Plugin) is the only way to get a scope");
            }
        }
    }

    @Test
    void scopeIdentityIsTypedAndOwnershipIsNotExposedAsAKey() {
        assertEquals(ScopeId.class, assertDoesNotThrow(() -> EidosScope.class.getMethod("id")).getReturnType());
        assertThrows(NoSuchMethodException.class, () -> EidosScope.class.getMethod("track", Object.class));
        assertEquals(ScopeEntities.class,
                assertDoesNotThrow(() -> EidosScope.class.getMethod("entities")).getReturnType());
        assertEquals(ScopeSfx.class,
                assertDoesNotThrow(() -> EidosScope.class.getMethod("sfx")).getReturnType());
        assertEquals(SfxDispatcher.class,
                assertDoesNotThrow(() -> EidosService.class.getMethod("sfx")).getReturnType());
    }

    @Test
    void componentsAreReadOnlyForConsumers() throws Exception {
        assertEquals(ComponentLookup.class, EidosService.class.getMethod("components").getReturnType());
        for (Method method : ComponentLookup.class.getMethods()) {
            assertFalse(method.getName().startsWith("register") || method.getName().startsWith("unregister"),
                    method.getName());
        }
    }
}
