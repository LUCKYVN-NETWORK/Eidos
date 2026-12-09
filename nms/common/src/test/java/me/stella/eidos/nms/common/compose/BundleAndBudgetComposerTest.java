package me.stella.eidos.nms.common.compose;

import me.stella.eidos.nms.common.contract.MetaField;
import me.stella.eidos.nms.common.testsupport.RecordingPackets;
import me.stella.eidos.nms.common.testsupport.RecordingPackets.Bundle;
import me.stella.eidos.nms.common.testsupport.RecordingPackets.Pkt;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

class BundleAndBudgetComposerTest {

    private final RecordingPackets packets = new RecordingPackets();
    private final BundleComposer bundles = new BundleComposer(packets);

    @Test
    void chunksIntoBoundedBundlesPreservingOrder() {
        List<Object> in = heads(300);

        List<Object> out = bundles.coalesceBounded(in, 128);

        assertEquals(List.of(128, 128, 44), out.stream().map(b -> ((Bundle) b).packets().size()).toList());
        List<Object> flattened = new ArrayList<>();
        out.forEach(b -> flattened.addAll(((Bundle) b).packets()));
        assertEquals(in, flattened);
    }

    @Test
    void lastSingletonChunkIsSentUnbundled() {
        List<Object> out = bundles.coalesceBounded(heads(129), 128);

        assertEquals(2, out.size());
        assertInstanceOf(Bundle.class, out.get(0));
        assertInstanceOf(Pkt.class, out.get(1));
    }

    @Test
    void flattensNestedBundlesAndSkipsNulls() {
        List<Object> inner = heads(3);
        List<Object> in = new ArrayList<>(Arrays.asList(packets.bundle(new ArrayList<>(inner)), null, head(99)));

        List<Object> out = bundles.coalesceBounded(in, 128);

        assertEquals(1, out.size());
        assertEquals(4, ((Bundle) out.get(0)).packets().size());
        assertEquals(4, bundles.packetCount(in));
    }

    @Test
    void singlePacketListIsReturnedAsIs() {
        List<Object> in = List.of(head(1));

        assertSame(in, bundles.coalesceBounded(in, 128));
    }

    @Test
    void limitBelowOneSendsEveryPacketUnbundled() {
        List<Object> out = bundles.coalesceBounded(heads(3), 0);

        assertEquals(3, out.size());
        assertEquals(0, packets.bundlesBuilt);
    }

    @Test
    void budgetSumsBundleContentsAndScalesMetadataByFieldCount() {
        Object meta = packets.metadata(1, 3)
                .putByte(MetaField.ENTITY_FLAGS, (byte) 0)
                .putBoolean(MetaField.NO_GRAVITY, true)
                .putInt(MetaField.DISPLAY_GLOW_COLOR, 1)
                .build();
        Object add = packets.addEntity(1, java.util.UUID.randomUUID(),
                me.stella.eidos.runtime.entity.VirtualEntityType.ITEM, 0, 0, 0, 0, 0);
        Object bundle = packets.bundle(new ArrayList<>(List.of(add, meta)));

        assertEquals(8 + 56 + (16 + 3 * 14), new PacketBudget(packets).estimateBytes(bundle));
    }

    @Test
    void titleIsTimesSubtitleTitleInOneBundle() {
        HudComposer hud = new HudComposer(packets, bundles);
        Title title = Title.title(Component.text("a"), Component.text("b"),
                Title.Times.times(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofMillis(500)));

        List<Object> out = hud.title(title);

        assertEquals(1, out.size());
        List<Object> inner = ((Bundle) out.get(0)).packets();
        assertEquals(List.of("titleTimes", "subtitle", "title"), inner.stream().map(p -> ((Pkt) p).kind()).toList());
        assertEquals(List.of(20, 40, 10), ((Pkt) inner.get(0)).args());
    }

    @Test
    void screenTintClampsIntensity() {
        HudComposer hud = new HudComposer(packets, bundles);

        assertEquals(20_000_000, ((Pkt) hud.screenTint(0, 0, 15)).args().get(3));
        assertEquals(0, ((Pkt) hud.screenTint(0, 0, -5)).args().get(3));
        assertEquals(10_000_000, ((Pkt) hud.screenTint(0, 0, 5)).args().get(3));
    }

    private Object head(int id) {
        return packets.headRotation(id, 0f);
    }

    private List<Object> heads(int n) {
        List<Object> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(head(i));
        }
        return out;
    }
}
