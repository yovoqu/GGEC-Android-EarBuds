package com.bes.lame;

/**
 * LAME 3.100 MP3 encoder wrapper (vendored, JNI binding package must stay {@code com.bes.lame}).
 *
 * <p>Streaming PCM -> MP3 for 16 kHz / 16-bit / mono. The native side keeps one
 * {@code lame_t} per handle; a handle is not safe to share across threads, so the
 * public methods synchronize on this instance.</p>
 *
 * <p>Native signatures live in {@code src/main/cpp/com_bes_lame_Mp3Encoder.c} and are all
 * static JNI entry points bound to this class name.</p>
 */
public class Mp3Encoder {

    static {
        System.loadLibrary("besMp3");
    }

    /** Native encoder handle; {@code 0} means released or never created. */
    private long handle;

    /**
     * Creates and initializes a LAME encoder.
     *
     * @param sampleRate   input/output sample rate in Hz (e.g. 16000)
     * @param channels     1 = mono, 2 = joint stereo
     * @param bitRateKbps  target bitrate in kbps (e.g. 64)
     * @param quality      LAME quality 0..9 (lower = better/slower)
     * @throws IllegalStateException when native init fails
     */
    public Mp3Encoder(int sampleRate, int channels, int bitRateKbps, int quality) {
        this.handle = nativeInit(sampleRate, channels, bitRateKbps, quality);
        if (this.handle == 0L) {
            throw new IllegalStateException("MP3 encoder init failed: native handle is 0");
        }
    }

    private static native long nativeInit(int sampleRate, int channels, int bitRateKbps, int quality);

    private static native int nativeEncodeMono(long handle, short[] pcm, int offset, int samples,
                                               byte[] mp3, int mp3Capacity);

    private static native int nativeFlush(long handle, byte[] mp3, int mp3Capacity);

    private static native void nativeClose(long handle);

    /**
     * Encodes {@code samples} PCM samples starting at {@code offset}.
     *
     * @return bytes written into {@code mp3}; negative on failure
     */
    public synchronized int encodeMono(short[] pcm, int offset, int samples, byte[] mp3, int mp3Capacity) {
        if (handle == 0L) {
            return -1;
        }
        return nativeEncodeMono(handle, pcm, offset, samples, mp3, mp3Capacity);
    }

    /** Flushes LAME's internal buffer into {@code mp3}; negative on failure. */
    public synchronized int flush(byte[] mp3, int mp3Capacity) {
        if (handle == 0L) {
            return -1;
        }
        return nativeFlush(handle, mp3, mp3Capacity);
    }

    /** Releases the native encoder. Idempotent. */
    public synchronized void close() {
        long current = handle;
        if (current == 0L) {
            return;
        }
        handle = 0L;
        nativeClose(current);
    }
}
