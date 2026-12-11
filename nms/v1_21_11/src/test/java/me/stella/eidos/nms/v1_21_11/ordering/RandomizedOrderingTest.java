package me.stella.eidos.nms.v1_21_11.ordering;

import me.stella.eidos.api.ScopeId;
import me.stella.eidos.runtime.entity.VirtualArmorStandEntity;
import me.stella.eidos.runtime.model.ArmorStandState;
import me.stella.eidos.runtime.model.EntityPosition;

import me.stella.eidos.nms.v1_21_11.testsupport.ServerLibs;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Several plugin-frame threads and one unframed (drain) thread drive 200 seeded entity scripts over 4 viewers;
 * after the traffic quiesces every (entity, viewer) pair is compared against the server state.
 */
class RandomizedOrderingTest {

    static final int SEEDS = 200;
    static final int VIEWERS = 4;
    static final int PLUGIN_THREADS = 3;
    static final int ROUNDS = 1500;
    static final int TRIALS = 3;

    /** Holder so the states are built only once the server libraries are known to be present. */
    private static final class States {
        static final ArmorStandState[] ALL = {
                ArmorStandState.DEFAULT,
                ArmorStandState.builder().small(true).headPose(10f, 20f, 30f).build(),
                ArmorStandState.builder().arms(true).headPose(40f, 50f, 60f).build(),
                ArmorStandState.builder().small(true).arms(true).headPose(70f, 80f, 90f).build(),
                ArmorStandState.builder().headPose(100f, 110f, 120f).build()
        };
    }

    record Result(int pairs, int positionDiverged, int metaDiverged, int presenceDiverged, int divergentPairs) {
        Result plus(Result o) {
            return new Result(pairs + o.pairs, positionDiverged + o.positionDiverged, metaDiverged + o.metaDiverged,
                    presenceDiverged + o.presenceDiverged, divergentPairs + o.divergentPairs);
        }
    }

    static Result trial(int trial) throws Exception {
        try (SimWorld w = new SimWorld()) {
            UUID[] viewers = new UUID[VIEWERS];
            for (int i = 0; i < VIEWERS; i++) {
                viewers[i] = w.viewer();
            }
            List<VirtualArmorStandEntity> entities = new ArrayList<>();
            for (int s = 0; s < SEEDS; s++) {
                VirtualArmorStandEntity e = w.manager.createArmorStand(ScopeId.RUNTIME, w.at(s % 20, 64, s / 20), ArmorStandState.DEFAULT);
                for (UUID v : viewers) {
                    e.addViewer(v);
                }
                entities.add(e);
            }
            for (VirtualArmorStandEntity e : entities) {
                for (UUID v : viewers) {
                    SimWorld.awaitTrue("render", () -> e.isRenderedFor(v) && w.clients.get(v).has(e.entityId()));
                }
            }
            w.quiesce();
            CountDownLatch start = new CountDownLatch(1);
            List<Thread> threads = new ArrayList<>();
            for (int t = 0; t <= PLUGIN_THREADS; t++) {
                final int thread = t;
                final boolean framed = t < PLUGIN_THREADS;
                Thread th = new Thread(() -> {
                    Random r = new Random(7_919L * (trial + 1) + 104_729L * thread);
                    try {
                        start.await();
                        for (int round = 0; round < ROUNDS; round++) {
                            if (framed) {
                                try (var frame = w.frames.openFrame()) {
                                    int k = 1 + r.nextInt(3);
                                    for (int j = 0; j < k; j++) {
                                        op(w, r, entities.get(hot(r)), viewers);
                                        if (r.nextInt(4) == 0) {
                                            LockSupport.parkNanos(r.nextInt(400_000));
                                        }
                                    }
                                }
                            } else {
                                op(w, r, entities.get(hot(r)), viewers);
                                if (r.nextInt(3) == 0) {
                                    LockSupport.parkNanos(r.nextInt(200_000));
                                }
                            }
                        }
                    } catch (Throwable failure) {
                        failure.printStackTrace();
                    }
                }, "rand-" + t);
                th.setDaemon(true);
                threads.add(th);
                th.start();
            }
            start.countDown();
            for (Thread th : threads) {
                th.join(60_000);
            }
            w.quiesce();
            for (VirtualArmorStandEntity e : entities) {
                for (UUID v : viewers) {
                    if (!e.isRenderedFor(v)) {
                        OrderingScenarios.framed(w, () -> e.spawnFor(v));
                    }
                }
            }
            w.quiesce();
            int pairs = 0;
            int pos = 0;
            int meta = 0;
            int presence = 0;
            int divergent = 0;
            for (VirtualArmorStandEntity e : entities) {
                for (UUID v : viewers) {
                    pairs++;
                    boolean has = w.clients.get(v).has(e.entityId());
                    boolean bad = false;
                    if (has != e.isRenderedFor(v)) {
                        presence++;
                        bad = true;
                    } else if (has) {
                        if (w.positionError(v, e) > OrderingScenarios.TOLERANCE) {
                            pos++;
                            bad = true;
                        }
                        if (w.metaMismatch(v, e) > 0) {
                            meta++;
                            bad = true;
                        }
                    }
                    if (bad) {
                        divergent++;
                    }
                }
            }
            return new Result(pairs, pos, meta, presence, divergent);
        }
    }

    /** 70% of the traffic goes to the first 20 entities so that frames contend on the same entity. */
    private static int hot(Random r) {
        return r.nextInt(10) < 7 ? r.nextInt(20) : r.nextInt(SEEDS);
    }

    private static void op(SimWorld w, Random r, VirtualArmorStandEntity e, UUID[] viewers) {
        int kind = r.nextInt(12);
        EntityPosition p = e.position();
        if (kind <= 5) {
            e.setPositionFast(w.at(p.x() + (r.nextDouble() - 0.5), 64, p.z() + (r.nextDouble() - 0.5)));
        } else if (kind == 6) {
            e.setPositionFast(w.at(p.x() + 9 + r.nextInt(20), 64, p.z()));
        } else if (kind <= 9) {
            e.setState(States.ALL[r.nextInt(States.ALL.length)]);
        } else if (kind == 10) {
            e.despawnFor(viewers[r.nextInt(viewers.length)]);
        } else {
            e.spawnFor(viewers[r.nextInt(viewers.length)]);
        }
    }

    @BeforeAll
    static void requireServerLibraries() {
        ServerLibs.assumeAvailable();
    }

    @Test
    void noViewerEndsDivergentFromTheServer() throws Exception {
        Result total = new Result(0, 0, 0, 0, 0);
        long t0 = System.nanoTime();
        for (int trial = 0; trial < TRIALS; trial++) {
            total = total.plus(trial(trial));
        }
        String line = String.format("RANDOM mode=REPLAY trials=%d seeds=%d viewers=%d pairs=%d divergentPairs=%d "
                        + "position=%d metadata=%d presence=%d millis=%d", TRIALS, SEEDS, VIEWERS, total.pairs,
                total.divergentPairs, total.positionDiverged, total.metaDiverged, total.presenceDiverged,
                (System.nanoTime() - t0) / 1_000_000L);
        OrderingReproductionTest.record("ordering-random.txt", List.of(line));
        assertEquals(0, total.divergentPairs, line);
    }
}
