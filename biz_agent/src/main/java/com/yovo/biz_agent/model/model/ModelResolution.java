package com.yovo.biz_agent.model.model;


import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;
import java.util.Set;

/** ModelRouter 四级解析结果。 */
public sealed interface ModelResolution {

    record Resolved(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ResolutionSource source) implements ModelResolution {
        public Resolved {
            Objects.requireNonNull(endpoint, "endpoint");
            Objects.requireNonNull(source, "source");
        }
    }

    record NotConfigured(@Nullable ModelRef suggestedRef, @NonNull String reason) implements ModelResolution {
        public NotConfigured {
            Objects.requireNonNull(reason, "reason");
        }
    }

    record MissingCapability(
            @NonNull Set<ModelCapability> missing,
            @NonNull String reason) implements ModelResolution {
        public MissingCapability {
            missing = Set.copyOf(Objects.requireNonNull(missing, "missing"));
            Objects.requireNonNull(reason, "reason");
        }
    }

    enum ResolutionSource {
        L1_INVOCATION_OVERRIDE,
        L2_PER_AGENT_BINDING,
        L3_GLOBAL_DEFAULT,
        L4_AUTO_CAPABILITY_FALLBACK
    }
}
