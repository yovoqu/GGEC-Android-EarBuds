package com.yovo.biz_agent.internal.kernel.perception;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;

import java.util.Map;
import java.util.Objects;

/**
 * Pure Java zero-token change/novelty detector and concurrency throttle for continuous image streams.
 *
 * <p>Prefers edge-computed perceptual pixel metadata ({@link #META_VISUAL_DHASH64},
 * {@link #META_VISUAL_LUMA_MEAN}, {@link #META_VISUAL_LUMA_STD}) for exact 64-bit dHash Hamming delta
 * and occlusion/glare rejection, falling back cleanly to structural byte-block hashing when edge
 * pixel metadata is absent—requiring zero Android Bitmap or platform dependencies.</p>
 */
public final class FrameChangeGate {

    public static final String META_VISUAL_DHASH64 = MediaFrame.META_VISUAL_DHASH64;
    public static final String META_VISUAL_LUMA_MEAN = MediaFrame.META_VISUAL_LUMA_MEAN;
    public static final String META_VISUAL_LUMA_STD = MediaFrame.META_VISUAL_LUMA_STD;

    public static final int DEFAULT_MIN_PAYLOAD_BYTES = 64;
    public static final long DEFAULT_MIN_ANALYSIS_INTERVAL_MS = 1_000L;
    public static final long DEFAULT_HEARTBEAT_INTERVAL_MS = 60_000L;
    private static final int BLOCK_COUNT = 32;
    private static final double MIN_BYTE_VARIANCE = 1.0;
    private static final double OCCLUDED_MAX_LUMA_STD = 4.5;
    private static final double OCCLUDED_MAX_LUMA_MEAN = 14.0;
    private static final double UNIFORM_GLARE_MAX_LUMA_STD = 2.5;

    public enum Reason {
        FIRST_FRAME,
        SCENE_DELTA,
        HEARTBEAT_FALLBACK,
        EMPTY_OR_TOO_SMALL,
        LOW_QUALITY_UNIFORM,
        IN_FLIGHT_THROTTLED,
        MIN_INTERVAL_THROTTLED,
        BELOW_DELTA_THRESHOLD
    }

    public record Decision(
            boolean accepted,
            float deltaScore,
            @NonNull Reason reason) {
        public Decision {
            Objects.requireNonNull(reason, "reason");
            deltaScore = clamp01(deltaScore);
        }
    }

    private record Fingerprint(
            boolean hasDhash64,
            long dhash64,
            int length,
            @NonNull int[] blockHashes,
            @NonNull double[] blockMeans) {
    }

    private final int minPayloadBytes;
    private final long minAnalysisIntervalMs;
    private final long heartbeatIntervalMs;

    @Nullable
    private Fingerprint lastAcceptedFingerprint;
    private long lastAcceptedAtMs = Long.MIN_VALUE;
    private boolean inFlight;

    public FrameChangeGate() {
        this(DEFAULT_MIN_PAYLOAD_BYTES, DEFAULT_MIN_ANALYSIS_INTERVAL_MS, DEFAULT_HEARTBEAT_INTERVAL_MS);
    }

    public FrameChangeGate(
            int minPayloadBytes,
            long minAnalysisIntervalMs,
            long heartbeatIntervalMs) {
        if (minPayloadBytes < 1) {
            throw new IllegalArgumentException("minPayloadBytes must be >= 1");
        }
        if (minAnalysisIntervalMs < 0L) {
            throw new IllegalArgumentException("minAnalysisIntervalMs must be >= 0");
        }
        if (heartbeatIntervalMs < 0L) {
            throw new IllegalArgumentException("heartbeatIntervalMs must be >= 0");
        }
        this.minPayloadBytes = minPayloadBytes;
        this.minAnalysisIntervalMs = minAnalysisIntervalMs;
        this.heartbeatIntervalMs = heartbeatIntervalMs;
    }

    /**
     * Evaluates a raw image payload and atomically acquires the single in-flight slot ({@code maxInFlight = 1})
     * when accepted. Callers MUST invoke {@link #releaseInFlight()} once downstream processing finishes.
     */
    @NonNull
    public synchronized Decision evaluateAndAcquire(
            @Nullable byte[] payload,
            long nowMs,
            float deltaThreshold) {
        return evaluateAndAcquire(
                payload,
                Map.of(),
                nowMs,
                deltaThreshold,
                minAnalysisIntervalMs,
                heartbeatIntervalMs);
    }

    /**
     * Evaluates a {@link PerceivedMediaFrame} using edge perceptual pixel metadata when available,
     * applying caller-supplied cadence overrides derived from user preferences.
     */
    @NonNull
    public synchronized Decision evaluateAndAcquire(
            @NonNull PerceivedMediaFrame frame,
            long nowMs,
            float deltaThreshold,
            long minIntervalOverrideMs,
            long heartbeatOverrideMs) {
        Objects.requireNonNull(frame, "frame");
        return evaluateAndAcquire(
                frame.payload(),
                frame.attributes(),
                nowMs,
                deltaThreshold,
                minIntervalOverrideMs,
                heartbeatOverrideMs);
    }

    /**
     * Evaluates a frame payload plus optional edge pixel metadata ({@code visual.dhash64},
     * {@code visual.luma_mean}, {@code visual.luma_std}) with optional cadence overrides.
     */
    @NonNull
    public synchronized Decision evaluateAndAcquire(
            @Nullable byte[] payload,
            @Nullable Map<String, String> attributes,
            long nowMs,
            float deltaThreshold,
            long minIntervalOverrideMs,
            long heartbeatOverrideMs) {
        if (payload == null || payload.length < minPayloadBytes) {
            return new Decision(false, 0.0f, Reason.EMPTY_OR_TOO_SMALL);
        }
        if (inFlight) {
            return new Decision(false, 0.0f, Reason.IN_FLIGHT_THROTTLED);
        }
        if (isLowQualityFrame(payload, attributes)) {
            return new Decision(false, 0.0f, Reason.LOW_QUALITY_UNIFORM);
        }

        long effectiveMinIntervalMs = minIntervalOverrideMs >= 0L ? minIntervalOverrideMs : minAnalysisIntervalMs;
        long effectiveHeartbeatMs = heartbeatOverrideMs >= 0L ? heartbeatOverrideMs : heartbeatIntervalMs;

        if (lastAcceptedAtMs != Long.MIN_VALUE
                && effectiveMinIntervalMs > 0L
                && (nowMs - lastAcceptedAtMs) < effectiveMinIntervalMs) {
            return new Decision(false, 0.0f, Reason.MIN_INTERVAL_THROTTLED);
        }

        Fingerprint current = fingerprintOf(payload, attributes);
        if (lastAcceptedFingerprint == null) {
            lastAcceptedFingerprint = current;
            lastAcceptedAtMs = nowMs;
            inFlight = true;
            return new Decision(true, 1.0f, Reason.FIRST_FRAME);
        }

        float delta = computeDelta(lastAcceptedFingerprint, current);
        float clampedThreshold = clamp01(deltaThreshold);

        if (delta >= clampedThreshold) {
            lastAcceptedFingerprint = current;
            lastAcceptedAtMs = nowMs;
            inFlight = true;
            return new Decision(true, delta, Reason.SCENE_DELTA);
        }

        if (effectiveHeartbeatMs > 0L && (nowMs - lastAcceptedAtMs) >= effectiveHeartbeatMs) {
            lastAcceptedFingerprint = current;
            lastAcceptedAtMs = nowMs;
            inFlight = true;
            return new Decision(true, delta, Reason.HEARTBEAT_FALLBACK);
        }

        return new Decision(false, delta, Reason.BELOW_DELTA_THRESHOLD);
    }

    public synchronized void releaseInFlight() {
        inFlight = false;
    }

    public synchronized boolean isInFlight() {
        return inFlight;
    }

    public synchronized void reset() {
        lastAcceptedFingerprint = null;
        lastAcceptedAtMs = Long.MIN_VALUE;
        inFlight = false;
    }

    /** Exact normalized Hamming distance between two 64-bit perceptual dHashes, in {@code [0.0, 1.0]}. */
    public static float computeDhashDelta(long prevHash, long currHash) {
        return Long.bitCount(currHash ^ prevHash) / 64.0f;
    }

    /** Pure deterministic delta score computation between two payloads, in {@code [0.0, 1.0]}. */
    public static float computeDelta(@NonNull byte[] previous, @NonNull byte[] current) {
        Objects.requireNonNull(previous, "previous");
        Objects.requireNonNull(current, "current");
        if (previous.length == 0 && current.length == 0) {
            return 0.0f;
        }
        if (previous.length == 0 || current.length == 0) {
            return 1.0f;
        }
        return computeDelta(fingerprintOf(previous, null), fingerprintOf(current, null));
    }

    private static float computeDelta(@NonNull Fingerprint prev, @NonNull Fingerprint curr) {
        if (prev.hasDhash64() && curr.hasDhash64()) {
            return clamp01(computeDhashDelta(prev.dhash64(), curr.dhash64()));
        }
        int changedBlocks = 0;
        double meanDiffSum = 0.0;
        for (int i = 0; i < BLOCK_COUNT; i++) {
            if (prev.blockHashes[i] != curr.blockHashes[i]) {
                changedBlocks++;
            }
            meanDiffSum += Math.abs(prev.blockMeans[i] - curr.blockMeans[i]);
        }
        if (changedBlocks == 0 && prev.length == curr.length) {
            return 0.0f;
        }
        double blockRatio = changedBlocks / (double) BLOCK_COUNT;
        double meanL1 = meanDiffSum / (BLOCK_COUNT * 255.0);
        int maxLen = Math.max(prev.length, curr.length);
        double sizeRatio = maxLen > 0 ? Math.abs(prev.length - curr.length) / (double) maxLen : 0.0;

        double score = 0.65 * blockRatio
                + 0.25 * Math.min(1.0, meanL1 * 2.0)
                + 0.10 * sizeRatio;
        return clamp01((float) score);
    }

    @NonNull
    private static Fingerprint fingerprintOf(
            @NonNull byte[] payload,
            @Nullable Map<String, String> attributes) {
        Long parsedHash = parseDhash64(attributes);
        int len = payload.length;
        int[] hashes = new int[BLOCK_COUNT];
        double[] means = new double[BLOCK_COUNT];
        for (int b = 0; b < BLOCK_COUNT; b++) {
            int start = (int) (((long) b * len) / BLOCK_COUNT);
            int end = (int) (((long) (b + 1) * len) / BLOCK_COUNT);
            if (end <= start) {
                end = Math.min(len, start + 1);
            }
            int count = end - start;
            int step = Math.max(1, count / 64);
            int hash = 0x811c9dc5;
            long sum = 0L;
            int samples = 0;
            for (int i = start; i < end; i += step) {
                int v = payload[i] & 0xFF;
                hash ^= v;
                hash *= 0x01000193;
                sum += v;
                samples++;
            }
            // Include the final byte of the block to catch trailing changes
            int lastByte = payload[end - 1] & 0xFF;
            hash ^= lastByte;
            hash *= 0x01000193;
            hashes[b] = hash;
            means[b] = samples > 0 ? (sum / (double) samples) : 0.0;
        }
        return new Fingerprint(parsedHash != null, parsedHash != null ? parsedHash : 0L, len, hashes, means);
    }

    private static boolean isLowQualityFrame(
            @NonNull byte[] payload,
            @Nullable Map<String, String> attributes) {
        Double lumaMean = parseDoubleAttr(attributes, META_VISUAL_LUMA_MEAN);
        Double lumaStd = parseDoubleAttr(attributes, META_VISUAL_LUMA_STD);
        if (lumaStd != null) {
            if (lumaStd < UNIFORM_GLARE_MAX_LUMA_STD) {
                return true;
            }
            if (lumaMean != null && lumaStd < OCCLUDED_MAX_LUMA_STD && lumaMean < OCCLUDED_MAX_LUMA_MEAN) {
                return true;
            }
            return false;
        }
        return isUniformLowQuality(payload);
    }

    @Nullable
    private static Long parseDhash64(@Nullable Map<String, String> attributes) {
        if (attributes == null || attributes.isEmpty()) {
            return null;
        }
        String raw = attributes.get(META_VISUAL_DHASH64);
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("0x") || trimmed.startsWith("0X")) {
            trimmed = trimmed.substring(2);
        }
        if (trimmed.isEmpty() || trimmed.length() > 16) {
            return null;
        }
        try {
            return Long.parseUnsignedLong(trimmed, 16);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    @Nullable
    private static Double parseDoubleAttr(@Nullable Map<String, String> attributes, @NonNull String key) {
        if (attributes == null || attributes.isEmpty()) {
            return null;
        }
        String raw = attributes.get(key);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            double val = Double.parseDouble(raw.trim());
            return Double.isFinite(val) ? val : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static boolean isUniformLowQuality(@NonNull byte[] payload) {
        int len = payload.length;
        int step = Math.max(1, len / 128);
        double sum = 0.0;
        double sumSq = 0.0;
        int n = 0;
        for (int i = 0; i < len; i += step) {
            int v = payload[i] & 0xFF;
            sum += v;
            sumSq += (double) v * v;
            n++;
        }
        if (n <= 1) {
            return true;
        }
        double mean = sum / n;
        double variance = (sumSq / n) - (mean * mean);
        return variance < MIN_BYTE_VARIANCE;
    }

    private static float clamp01(float value) {
        if (Float.isNaN(value) || value <= 0.0f) {
            return 0.0f;
        }
        return Math.min(1.0f, value);
    }
}
