package com.yovo.biz_agent.model.model;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * Pure-Java declarative protocol profile for an active realtime voice/multimodal channel.
 *
 * <p>Decouples `:biz_agent` kernel state machines from vendor/dialect branching by expressing
 * wire-level semantics as orthogonal policies projected once at the `:lib_ai` gateway boundary.</p>
 */
public record RealtimeProtocolProfile(
        @NonNull VadAutoResponsePolicy vadAutoResponsePolicy,
        @NonNull ToolImageDeliveryPolicy toolImageDeliveryPolicy,
        @NonNull ContextInjectionPolicy contextInjectionPolicy,
        boolean manualTurnControl,
        boolean dynamicSessionUpdate,
        boolean clientDelegation,
        boolean requiresAudioPrimerBeforeImage) {

    /** How server-side VAD behaves after committing an input audio turn. */
    public enum VadAutoResponsePolicy {
        /** Server VAD can suppress automatic responses (e.g., {@code create_response=false}). */
        SUPPRESSIBLE,
        /** Server VAD always auto-creates a response on commit without a wire suppression toggle. */
        ALWAYS_AUTO,
        /** Model natively manages a continuous full-duplex stream without discrete VAD turns. */
        NATIVE_FULL_DUPLEX
    }

    /** How tool-returned images are delivered to the active realtime model during a turn. */
    public enum ToolImageDeliveryPolicy {
        /** Wire protocol binds mid-turn images directly alongside {@code function_call_output}. */
        INLINE_ATTACH,
        /** Wire protocol cannot bind mid-turn images; kernel grounds exact bytes into structured text. */
        GROUNDED_TEXT_FALLBACK,
        /** Tools and multimodal inspection run via asynchronous backend client delegation. */
        BACKEND_DELEGATION
    }

    /** How per-turn instructions or live context updates are injected into the realtime session. */
    public enum ContextInjectionPolicy {
        /** Supports per-turn instruction override on {@code response.create}. */
        PER_TURN_OVERRIDE,
        /** Supports incremental live appends ({@code thinking/commentary/instructions.append}). */
        LIVE_APPEND,
        /** Requires injecting a system text item before calling {@code response.create(null)}. */
        SYSTEM_ITEM_THEN_CREATE
    }

    public static final RealtimeProtocolProfile DEFAULT = new RealtimeProtocolProfile(
            VadAutoResponsePolicy.SUPPRESSIBLE,
            ToolImageDeliveryPolicy.INLINE_ATTACH,
            ContextInjectionPolicy.PER_TURN_OVERRIDE,
            true,
            true,
            false,
            false);

    public RealtimeProtocolProfile {
        Objects.requireNonNull(vadAutoResponsePolicy, "vadAutoResponsePolicy");
        Objects.requireNonNull(toolImageDeliveryPolicy, "toolImageDeliveryPolicy");
        Objects.requireNonNull(contextInjectionPolicy, "contextInjectionPolicy");
    }

    public boolean nativeFullDuplex() {
        return vadAutoResponsePolicy == VadAutoResponsePolicy.NATIVE_FULL_DUPLEX;
    }

    public boolean supportsLiveContextInjection() {
        return contextInjectionPolicy == ContextInjectionPolicy.LIVE_APPEND;
    }

    public boolean supportsInlineToolImageDelivery() {
        return toolImageDeliveryPolicy == ToolImageDeliveryPolicy.INLINE_ATTACH;
    }

    public boolean serverVadAlwaysAutoCreatesResponse() {
        return vadAutoResponsePolicy == VadAutoResponsePolicy.ALWAYS_AUTO;
    }
}
