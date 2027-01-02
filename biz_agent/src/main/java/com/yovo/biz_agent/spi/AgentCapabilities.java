package com.yovo.biz_agent.spi;

/**
 * Shared canonical capability tags declared by {@link AgentPlugin} descriptors and queried via
 * {@link com.yovo.biz_agent.api.AgentCatalogApi} so hosts and runtime kernels resolve agents
 * by capability rather than hardcoding concrete plugin classes or IDs.
 */
public final class AgentCapabilities {

    public static final String PERSONAL_AGENT = "personal_agent";
    public static final String TEXT_CHAT = "text_chat";
    public static final String AMBIENT_COMPANION = "ambient_companion";
    public static final String VOICE_DIALOG = "voice_dialog";
    public static final String BACKGROUND_PROACTIVE = "background_proactive";
    public static final String DEEP_REASONING = "deep_reasoning";
    public static final String MEMORY_CONSOLIDATION = "memory_consolidation";

    private AgentCapabilities() {
    }
}
