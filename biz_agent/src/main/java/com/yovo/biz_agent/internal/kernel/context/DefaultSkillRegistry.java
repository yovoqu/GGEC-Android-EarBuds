package com.yovo.biz_agent.internal.kernel.context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.SkillRegistry;
import com.yovo.biz_agent.model.tool.SkillDescriptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 渐进式披露技能注册中心（Stage 1 仅暴露元数据，按需加载正文）。 */
public final class DefaultSkillRegistry implements SkillRegistry {

    private record Entry(SkillDescriptor descriptor, String instructions) {
    }

    private final Map<String, Entry> skills = new LinkedHashMap<>();

    @NonNull
    @Override
    public synchronized AgentSubscription register(
            @NonNull SkillDescriptor descriptor,
            @NonNull String fullInstructions) {
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(fullInstructions, "fullInstructions");
        skills.put(descriptor.id(), new Entry(descriptor, fullInstructions));
        return () -> {
            synchronized (DefaultSkillRegistry.this) {
                skills.remove(descriptor.id());
            }
        };
    }

    @NonNull
    @Override
    public synchronized List<SkillDescriptor> listDescriptors() {
        List<SkillDescriptor> out = new ArrayList<>(skills.size());
        for (Entry entry : skills.values()) {
            out.add(entry.descriptor());
        }
        return List.copyOf(out);
    }

    @Nullable
    @Override
    public synchronized String resolveInstructions(@NonNull String skillId) {
        Entry entry = skills.get(skillId);
        return entry != null ? entry.instructions() : null;
    }
}
