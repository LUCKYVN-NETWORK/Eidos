package me.stella.eidos.nms.v1_21_11.ordering;

import me.stella.eidos.platform.network.PacketFrame;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.model.ArmorStandState;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Deterministic interleavings of two frames on two threads. A "held" frame records its op immediately and stays
 * open until released, so the order in which frames CLOSE (which reserves the viewer's pipeline slot) can be set
 * independently of the order in which their packets were BUILT (under the entity's flush lock).
 * <p>
 * Every scenario logs the packets the viewer's client received, in delivery order, and reports whether the
 * intended inversion of delivery versus build order really happened.
 */
final class OrderingScenarios {

    static final double TOLERANCE = 2.0e-4;
    static final int MOVE_CAP = 220;

    /**
     * @param inverted whether the intended delivery inversion was observed in the delivery log (null: the scenario
     *                 has no inversion to observe)
     * @param healMs   milliseconds from the release of the last held frame until the last packet reached the client,
     *                 when the client ended correct; -1 when it ended wrong
     * @param moves    follow-up single-thread moves after which the position matched again (0: already matched,
     *                 -1: never within the cap, -2: not applicable)
     */
    record Outcome(String scenario, double positionError, int metaMismatch, long ignored, long packets, long sends,
                   long healMs, int moves, Boolean inverted, String note, List<String> delivery) {

        String line(String mode) {
            return String.format("SIM mode=%s scenario=%s posErr=%.4f metaDiff=%d packets=%d sends=%d ignored=%d "
                            + "healMs=%d movesToHeal=%d inverted=%s %s",
                    mode, scenario, positionError, metaMismatch, packets, sends, ignored, healMs, moves, inverted, note);
        }

        String deliveryLine(String mode) {
            return "LOG mode=" + mode + " scenario=" + scenario + " " + delivery;
        }
    }

    static final ArmorStandState S1 = ArmorStandState.builder().small(true).headPose(10f, 20f, 30f).build();
    static final ArmorStandState S2 = ArmorStandState.builder().arms(true).headPose(40f, 50f, 60f).build();

    private OrderingScenarios() {
    }

    static final class Held {
        final CountDownLatch recorded = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final Thread thread;
        volatile Throwable failure;

        Held(SimWorld w, Runnable record) {
            thread = new Thread(() -> {
                try (PacketFrame frame = w.frames.openFrame()) {
                    record.run();
                    recorded.countDown();
                    release.await();
                } catch (Throwable t) {
                    failure = t;
                    recorded.countDown();
                }
            }, "held-frame");
            thread.setDaemon(true);
            thread.start();
        }

        Held awaitRecorded() throws InterruptedException {
            recorded.await(5, TimeUnit.SECONDS);
            return this;
        }

        void close() throws InterruptedException {
            release.countDown();
            thread.join(10_000);
        }
    }

    /** Delivery bookkeeping of one scenario: where in the client's log and counters the scenario starts. */
    static final class Probe {
        final RealClient client;
        final int logStart;
        final long packets0;
        final long sends0;
        final long ignored0;
        long releasedAt = System.nanoTime();

        Probe(RealClient client) {
            this.client = client;
            this.logStart = client.deliveryLog().size();
            this.packets0 = client.packets();
            this.sends0 = client.sends();
            this.ignored0 = client.ignored();
        }

        List<String> log() {
            List<String> all = client.deliveryLog();
            return all.subList(Math.min(logStart, all.size()), all.size());
        }

        private List<String> releasedLog = List.of();

        /** Called right before the held frame closes: remembers what the client had received until then. */
        void released() {
            releasedAt = System.nanoTime();
            releasedLog = List.copyOf(log());
        }

        /**
         * Whether a packet matching {@code regex} reached the client while the held frame was still open, i.e.
         * the later-built frame was delivered first.
         */
        boolean deliveredBeforeRelease(String regex) {
            return indexOf(releasedLog, regex) >= 0;
        }

        /** Set when the second frame's packets did not reach the client while the first frame was still held open. */
        boolean heldBack;

        /** Waits up to 400 ms for {@code condition}; a miss means this viewer's traffic is queued behind a held frame. */
        void soft(java.util.function.BooleanSupplier condition) throws InterruptedException {
            long deadline = System.nanoTime() + 400_000_000L;
            while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }
            if (!condition.getAsBoolean()) {
                heldBack = true;
            }
        }

        long awaitDeliveredAfter(long packetsBefore) throws InterruptedException {
            long deadline = System.nanoTime() + 400_000_000L;
            while (client.packets() <= packetsBefore && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }
            heldBack = client.packets() <= packetsBefore;
            return client.packets();
        }
    }

    private static int indexOf(List<String> log, String regex) {
        Pattern p = Pattern.compile(regex);
        for (int i = 0; i < log.size(); i++) {
            if (p.matcher(log.get(i)).find()) {
                return i;
            }
        }
        return -1;
    }

    /** Moves the entity inside a frame and waits until the viewer's client shows it there. */
    static void settle(SimWorld w, UUID v, VirtualArmorStandEntity e, double x) {
        framed(w, () -> e.setPositionFast(w.at(x, 64, 0)));
        SimWorld.awaitTrue("settle", () -> Math.abs(w.clients.get(v).position(e.entityId()).x - x) < 1.0e-3);
    }

    /** Frame closed on the calling thread, then returns. */
    static void framed(SimWorld w, Runnable record) {
        try (PacketFrame frame = w.frames.openFrame()) {
            record.run();
        }
    }

    private static Outcome outcome(SimWorld w, String name, UUID v, VirtualArmorStandEntity e, Probe probe,
                                   Boolean inverted, String note) throws Exception {
        double err = w.positionError(v, e);
        int meta = w.metaMismatch(v, e);
        RealClient c = probe.client;
        long healMs = -1;
        if (err < TOLERANCE && meta == 0) {
            healMs = Math.max(0L, (c.lastReceiveNanos() - probe.releasedAt) / 1_000_000L);
        }
        List<String> log = probe.log();
        long packets = c.packets() - probe.packets0;
        long sends = c.sends() - probe.sends0;
        long ignored = c.ignored() - probe.ignored0;
        int moves = Double.isNaN(err) ? -2 : (err < TOLERANCE ? 0 : movesToHeal(w, v, e));
        return new Outcome(name, err, meta, ignored, packets, sends, healMs, moves, inverted,
                (probe.heldBack ? "f2HeldBehindF1 " : "") + note, log);
    }

    /** Two deltas: moves commute, so either close order leaves the client in place. F1 is +1.0, F2 is +1.5. */
    static Outcome deltaThenDelta() throws Exception {
        try (SimWorld w = new SimWorld()) {
            UUID v = w.viewer();
            VirtualArmorStandEntity e = w.entity(3, 64, 0, ArmorStandState.DEFAULT, v);
            settle(w, v, e, 3.2);
            w.quiesce(60);
            Probe p = new Probe(w.clients.get(v));
            Held f1 = new Held(w, () -> e.setPositionFast(w.at(4.2, 64, 0))).awaitRecorded();
            Held f2 = new Held(w, () -> e.setPositionFast(w.at(5.7, 64, 0))).awaitRecorded();
            long n = p.packets0;
            f2.close();
            p.awaitDeliveredAfter(n);
            p.released();
            f1.close();
            w.quiesce();
            boolean inverted = p.deliveredBeforeRelease("DELTA#\\d+\\(6144\\)|SYNC#\\d+@5\\.7");
            return outcome(w, "1-delta-delta", v, e, p, inverted, "");
        }
    }

    /** A jump over 8 blocks is an absolute sync; the next small move is a delta from it. F2 (delta) closes first. */
    static Outcome syncThenDelta() throws Exception {
        try (SimWorld w = new SimWorld()) {
            UUID v = w.viewer();
            VirtualArmorStandEntity e = w.entity(3, 64, 0, ArmorStandState.DEFAULT, v);
            settle(w, v, e, 3.2);
            w.quiesce(60);
            Probe p = new Probe(w.clients.get(v));
            Held f1 = new Held(w, () -> e.setPositionFast(w.at(20.0, 64, 0))).awaitRecorded();
            Held f2 = new Held(w, () -> e.setPositionFast(w.at(21.0, 64, 0))).awaitRecorded();
            long n = p.packets0;
            f2.close();
            p.awaitDeliveredAfter(n);
            p.released();
            f1.close();
            w.quiesce();
            boolean inverted = p.deliveredBeforeRelease("DELTA#\\d+\\(4096\\)|SYNC#\\d+@21\\.0");
            return outcome(w, "2a-sync-then-delta", v, e, p, inverted, "");
        }
    }

    /** A delta followed by a jump over 8 blocks (absolute sync). F2 (sync) closes first. */
    static Outcome deltaThenSync() throws Exception {
        try (SimWorld w = new SimWorld()) {
            UUID v = w.viewer();
            VirtualArmorStandEntity e = w.entity(3, 64, 0, ArmorStandState.DEFAULT, v);
            settle(w, v, e, 3.2);
            w.quiesce(60);
            Probe p = new Probe(w.clients.get(v));
            Held f1 = new Held(w, () -> e.setPositionFast(w.at(5.2, 64, 0))).awaitRecorded();
            Held f2 = new Held(w, () -> e.setPositionFast(w.at(25.2, 64, 0))).awaitRecorded();
            long n = p.packets0;
            f2.close();
            p.awaitDeliveredAfter(n);
            p.released();
            f1.close();
            w.quiesce();
            boolean inverted = p.deliveredBeforeRelease("SYNC#\\d+@25\\.2");
            return outcome(w, "2b-delta-then-sync", v, e, p, inverted, "");
        }
    }

    /** Two metadata updates recorded S1 then S2; S2 delivered first, so the client keeps S1. */
    static Outcome metadataInversion() throws Exception {
        try (SimWorld w = new SimWorld()) {
            UUID v = w.viewer();
            VirtualArmorStandEntity e = w.entity(3, 64, 0, ArmorStandState.DEFAULT, v);
            Probe p = new Probe(w.clients.get(v));
            Held f1 = new Held(w, () -> e.setState(S1)).awaitRecorded();
            Held f2 = new Held(w, () -> e.setState(S2)).awaitRecorded();
            long n = p.packets0;
            f2.close();
            p.awaitDeliveredAfter(n);
            p.released();
            f1.close();
            w.quiesce();
            boolean inverted = p.deliveredBeforeRelease("META.*40\\.0,50\\.0,60\\.0");
            return outcome(w, "3-metadata-inversion", v, e, p, inverted, "");
        }
    }

    /**
     * A spawn recorded in one frame and a move recorded in another. Case I: the move frame closes while the spawn
     * is still only recorded (the spawn is built at assembly, so the move skips the not yet rendered viewer).
     * Case II: the move is recorded after the spawn was built.
     */
    static Outcome spawnVersusMove() throws Exception {
        try (SimWorld w = new SimWorld()) {
            UUID v1 = w.viewer();
            UUID v2 = w.viewer();
            VirtualArmorStandEntity e = w.entity(3, 64, 0, ArmorStandState.DEFAULT, v1);
            e.setViewerBlacklisted(v2, true);
            e.addViewer(v2);
            w.quiesce(100);
            Probe p = new Probe(w.clients.get(v2));
            // Case I
            Held spawn = new Held(w, () -> e.spawnFor(v2)).awaitRecorded();
            Held move = new Held(w, () -> e.setPositionFast(w.at(4.5, 64, 0))).awaitRecorded();
            move.close();
            w.quiesce(60);
            p.released();
            spawn.close();
            SimWorld.awaitTrue("spawned I", () -> w.clients.get(v2).has(e.entityId()));
            w.quiesce();
            double errI = w.positionError(v2, e);
            // Case II: the move frame is opened before the spawn, records after the spawn was built.
            framed(w, () -> e.despawnFor(v2));
            SimWorld.awaitTrue("despawned", () -> !w.clients.get(v2).has(e.entityId()));
            CountDownLatch go = new CountDownLatch(1);
            Held after = new Held(w, () -> {
                try {
                    go.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                // Within RERANK_DISTANCE of the last-ranked spot: a re-rank would remove the blacklisted viewer.
                e.setPositionFast(w.at(3.5, 64, 0));
            });
            framed(w, () -> e.spawnFor(v2));
            SimWorld.awaitTrue("respawned", () -> w.clients.get(v2).has(e.entityId()));
            go.countDown();
            after.awaitRecorded();
            p.released();
            after.close();
            w.quiesce();
            double errII = w.positionError(v2, e);
            Outcome o = outcome(w, "4a-spawn-vs-move", v2, e, p, null, "errCaseI=" + errI + " errCaseII=" + errII);
            return o;
        }
    }

    /** A delta recorded before a despawn and respawn but delivered after the respawn. */
    static Outcome respawnThenStaleDelta() throws Exception {
        try (SimWorld w = new SimWorld()) {
            UUID v = w.viewer();
            VirtualArmorStandEntity e = w.entity(3, 64, 0, ArmorStandState.DEFAULT, v);
            settle(w, v, e, 3.2);
            w.quiesce(60);
            Probe p = new Probe(w.clients.get(v));
            // Under RERANK_DISTANCE: a re-rank racing the despawn would want the viewer again and keep the entity.
            Held stale = new Held(w, () -> e.setPositionFast(w.at(4.2, 64, 0))).awaitRecorded();
            framed(w, () -> e.despawnFor(v));
            p.soft(() -> !w.clients.get(v).has(e.entityId()));
            framed(w, () -> e.spawnFor(v));
            p.soft(() -> w.clients.get(v).has(e.entityId()));
            w.quiesce(60);
            p.released();
            stale.close();
            w.quiesce();
            boolean inverted = p.deliveredBeforeRelease("ADD#");
            return outcome(w, "4b-respawn-then-stale-delta", v, e, p, inverted, "");
        }
    }

    /** A metadata update recorded before a despawn and respawn but delivered after the respawn carried newer state. */
    static Outcome respawnThenStaleMetadata() throws Exception {
        try (SimWorld w = new SimWorld()) {
            UUID v = w.viewer();
            VirtualArmorStandEntity e = w.entity(3, 64, 0, ArmorStandState.DEFAULT, v);
            Probe p = new Probe(w.clients.get(v));
            Held stale = new Held(w, () -> e.setState(S1)).awaitRecorded();
            framed(w, () -> e.despawnFor(v));
            p.soft(() -> !w.clients.get(v).has(e.entityId()));
            e.setState(S2);
            framed(w, () -> e.spawnFor(v));
            p.soft(() -> w.clients.get(v).has(e.entityId()));
            w.quiesce(60);
            p.released();
            stale.close();
            w.quiesce();
            boolean inverted = p.deliveredBeforeRelease("ADD#");
            return outcome(w, "4c-respawn-then-stale-metadata", v, e, p, inverted, "");
        }
    }

    /** A stale delta delivered after a remove, without a respawn: the client has no such entity and ignores it. */
    static Outcome removeThenStaleDelta() throws Exception {
        try (SimWorld w = new SimWorld()) {
            UUID v = w.viewer();
            VirtualArmorStandEntity e = w.entity(3, 64, 0, ArmorStandState.DEFAULT, v);
            settle(w, v, e, 3.2);
            w.quiesce(60);
            Probe p = new Probe(w.clients.get(v));
            // Under RERANK_DISTANCE: a re-rank racing the despawn would want the viewer again and keep the entity.
            Held stale = new Held(w, () -> e.setPositionFast(w.at(4.2, 64, 0))).awaitRecorded();
            framed(w, () -> e.despawnFor(v));
            p.soft(() -> !w.clients.get(v).has(e.entityId()));
            w.quiesce(60);
            p.released();
            stale.close();
            w.quiesce();
            boolean ghost = w.clients.get(v).has(e.entityId());
            boolean inverted = p.deliveredBeforeRelease("REMOVE");
            List<String> log = p.log();
            RealClient c = p.client;
            return new Outcome("5-remove-then-stale-delta", ghost ? 999 : 0, 0, c.ignored() - p.ignored0,
                    c.packets() - p.packets0, c.sends() - p.sends0, ghost ? -1 : 0, -2, inverted,
                    "ghost=" + ghost + " serverRendered=" + e.isRenderedFor(v), log);
        }
    }

    /**
     * After the inversion has left the client wrong, counts the follow-up single-thread moves needed before the
     * client position matches the server again (capped at {@link #MOVE_CAP}; -1 when it never matched).
     */
    static int movesToHeal(SimWorld w, UUID v, VirtualArmorStandEntity e) throws Exception {
        RealClient c = w.clients.get(v);
        double x = e.position().x();
        for (int i = 1; i <= MOVE_CAP; i++) {
            long before = c.sends();
            double nx = x + 0.01 * i;
            framed(w, () -> e.setPositionFast(w.at(nx, 64, 0)));
            long deadline = System.nanoTime() + 100_000_000L;
            while (c.sends() == before && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            if (w.positionError(v, e) < TOLERANCE) {
                return i;
            }
        }
        return -1;
    }
}
