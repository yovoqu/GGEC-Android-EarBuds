package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;

/**
 * MCP 2025 协议版本协商常量与校验器。
 */
public final class McpProtocolVersion {

    public static final String V_2025_11_25 = "2025-11-25";
    public static final String V_2025_03_26 = "2025-03-26";
    public static final String PREFERRED = V_2025_11_25;

    public static final List<String> SUPPORTED_VERSIONS = List.of(
            V_2025_11_25,
            V_2025_03_26);

    private McpProtocolVersion() {
    }

    public static boolean isSupported(@Nullable String version) {
        return version != null && SUPPORTED_VERSIONS.contains(version);
    }

    public static boolean supportsUrlElicitation(@Nullable String negotiatedVersion) {
        return V_2025_11_25.equals(negotiatedVersion);
    }

    public static boolean supportsSamplingTools(@Nullable String negotiatedVersion) {
        return V_2025_11_25.equals(negotiatedVersion);
    }

    @NonNull
    public static String headerName() {
        return "MCP-Protocol-Version";
    }
}
