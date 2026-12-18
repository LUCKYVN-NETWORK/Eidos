package me.stella.eidos.cook.sfx.cli;

import java.nio.file.Path;

/**
 * Mutable summary counters collected while cooking one Minecraft version dictionary.
 */
public final class CookReport {

    public int definedEvents;
    public int eventCount;
    public int leafCount;
    public int waveCount;
    public int skippedEmpty;
    public int skippedZeroWeight;
    public int skippedStream;
    public int skippedMusic;
    public int skippedMissingObject;
    public int skippedTooLong;
    public int skippedUnreachableSeed;
    public int skippedDecodeError;
    public int maxSeedAttempt;
    public long esdxBytes;
    public long eswbBytes;

    /**
     * Prints the concise output line for one cooked dictionary.
     */
    public void printSummary(String ver, Path cookDir, Path esdxOut, boolean bundleAudio) {
        System.out.println("[cook-sfx] " + ver + ": wrote " + cookDir.relativize(esdxOut)
                + " (" + esdxBytes + " bytes, events=" + eventCount
                + ", leaves=" + leafCount + ", waves=" + waveCount
                + (bundleAudio ? ", eswb=" + eswbBytes + " bytes" : "") + ")");
    }

    /**
     * Prints detailed catalog and filter counters when {@code --report} is enabled.
     */
    public void printReport(String ver) {
        System.out.println("[cook-sfx] report (" + ver + "): defined=" + definedEvents
                + ", catalogedEvents=" + eventCount
                + ", leaves=" + leafCount
                + ", waves=" + waveCount
                + ", maxSeedAttempt=" + maxSeedAttempt
                + ", skipped{empty=" + skippedEmpty
                + ", zeroWeight=" + skippedZeroWeight
                + ", stream=" + skippedStream
                + ", music=" + skippedMusic
                + ", missing=" + skippedMissingObject
                + ", tooLong=" + skippedTooLong
                + ", unreachable=" + skippedUnreachableSeed
                + ", decodeError=" + skippedDecodeError + "}"
                + ", esdxBytes=" + esdxBytes
                + ", eswbBytes=" + eswbBytes);
    }
}
