package me.stella.eidos.platform.network;

import java.util.List;
import java.util.UUID;

/**
 * Per-op hook that judges an ordered op's packets for one viewer at delivery time.
 * <p>
 * Ops are built in the order they are recorded but delivered in the order frames close, and the two can differ
 * when entities record from several threads. A gate sees what the viewer's client has actually been given so
 * far, which the recording thread cannot know, and can drop or rewrite packets that would otherwise leave the
 * client in a wrong state.
 * <p>
 * Contract:
 * <ul>
 *   <li>{@link #admit} runs on the viewer's serial pipeline thread, once per viewer per op, in delivery order
 *       and strictly before that op's packets are sent. Implementations may keep per-viewer delivered state that
 *       is only touched from that pipeline.</li>
 *   <li>It must not block and must not wait on other pipelines or lanes.</li>
 *   <li>It returns {@code null} when nothing changes. The shared packet instances and the shared coalesced
 *       bundle then stay on the fast path; only a viewer whose op is rewritten gets a private packet list.</li>
 *   <li>The {@code packets} list is a read-only view of the shared recording; never modify it.</li>
 * </ul>
 */
@FunctionalInterface
public interface OrderedGate {

    /**
     * @param viewer  the viewer whose pipeline runs the gate
     * @param packets the op's packets exactly as recorded
     * @return {@code null} to deliver {@code packets} unchanged, an empty list to drop them, or the list to
     *         deliver for this viewer instead
     */
    List<Object> admit(UUID viewer, List<Object> packets);
}
