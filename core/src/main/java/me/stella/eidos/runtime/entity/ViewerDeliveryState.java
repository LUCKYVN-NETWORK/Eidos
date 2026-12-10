package me.stella.eidos.runtime.entity;

/**
 * What one entity knows about the order its updates reach one viewer, kept per (entity, viewer).
 * <p>
 * Updates are built and stamped in one order and delivered in the order their frames close, which can differ
 * when several threads record. The record side counts what was built; the delivered side counts what the
 * viewer's pipeline has actually sent, and {@link #admit} compares the two.
 * <ul>
 *   <li>{@code generation} is bumped by every spawn built for the viewer and is never reset while the entity
 *       lives, so an update stamped before a respawn is recognisable as stale after it.</li>
 *   <li>{@code moveSeq} and {@code metaSeq} number the move and metadata updates of the current generation.</li>
 * </ul>
 * Record-side fields are guarded by the entity's flush lock. Delivered-side fields are written only on the
 * viewer's serial pipeline and are volatile so a recording thread can read them.
 */
final class ViewerDeliveryState {

    /** The move is older than one already delivered: drop it. */
    static final int DROP_MOVE = 1;
    /** The metadata is older than metadata already delivered (or from before a respawn): drop it and resend. */
    static final int DROP_METADATA = 2;
    /** A move whose predecessor was not delivered: send an absolute position to its target instead. */
    static final int SYNC_MOVE = 4;
    /** The update belongs to an incarnation the viewer has since been respawned past: drop everything. */
    static final int STALE_GENERATION = 8;

    private long generation;
    private long moveSeq;
    private long metaSeq;

    private volatile long deliveredGeneration;
    private volatile long deliveredMove;
    private volatile long deliveredMeta;

    /** Starts a new incarnation for a spawn being built; returns its generation. */
    long beginIncarnation() {
        moveSeq = 0L;
        metaSeq = 0L;
        return ++generation;
    }

    long generation() {
        return generation;
    }

    long nextMoveSeq() {
        return ++moveSeq;
    }

    long nextMetaSeq() {
        return ++metaSeq;
    }

    /** The viewer's pipeline is about to send the spawn of incarnation {@code gen}. */
    void spawnDelivered(long gen) {
        if (gen <= 0L || gen <= deliveredGeneration) {
            return;
        }
        deliveredGeneration = gen;
        deliveredMove = 0L;
        deliveredMeta = 0L;
    }

    /**
     * Judges one update on the viewer's pipeline and records it as delivered unless it is dropped.
     *
     * @param moveRelative whether the stamped move is a delta rather than an absolute position
     * @return a combination of the {@code DROP_}, {@code SYNC_MOVE} and {@code STALE_GENERATION} flags, or
     *         {@code 0} when the update goes out as recorded
     */
    int admit(long gen, long move, long meta, boolean moveRelative) {
        long current = deliveredGeneration;
        if (gen < current) {
            return STALE_GENERATION | DROP_MOVE | DROP_METADATA;
        }
        if (gen > current) {
            return 0; // its spawn has not been delivered yet; nothing to compare with
        }
        int verdict = 0;
        if (move > 0L) {
            if (move <= deliveredMove) {
                verdict |= DROP_MOVE;
            } else {
                if (moveRelative && move > deliveredMove + 1L) {
                    verdict |= SYNC_MOVE;
                }
                deliveredMove = move;
            }
        }
        if (meta > 0L) {
            if (meta <= deliveredMeta) {
                verdict |= DROP_METADATA;
            } else {
                deliveredMeta = meta;
            }
        }
        return verdict;
    }
}
