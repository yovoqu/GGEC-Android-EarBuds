package com.yovo.biz_ggec_cg.api;

/** CG01 BLE audio-stream contract (Opus frames + smart-voice control opcodes). */
public final class CgAudio {

    private CgAudio() {
    }

    /** Opus encoder configuration reported on the audio command channel. */
    public record OpusConfig(int encodedFrameSize, int pcmFrameSize, int frameCountPerXfer) {
    }

    public enum Event {
        START_SMART_VOICE_STREAM,
        STOP_SMART_VOICE_STREAM
    }

    /** Audio stream observer. */
    public interface Listener {
        /** Raw Opus packet (header already stripped). */
        void onOpusPacket(byte[] opus);

        default void onConfig(OpusConfig config) {
        }

        default void onEvent(Event event) {
        }
    }
}
