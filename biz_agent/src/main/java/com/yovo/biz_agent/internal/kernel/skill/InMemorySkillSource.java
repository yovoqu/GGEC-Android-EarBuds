package com.yovo.biz_agent.internal.kernel.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.skill.SkillSourcePriority;
import com.yovo.biz_agent.spi.SkillSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 纯内存技能源实现（适用于插件内置技能与纯 Java 确定性单元测试）。
 */
public final class InMemorySkillSource implements SkillSource {

    private static final class Entry {
        final String entryId;
        final String rawSkillMarkdown;
        final Map<String, byte[]> resources;
        final long lastModifiedMs;

        Entry(String entryId, String rawSkillMarkdown, Map<String, byte[]> resources, long lastModifiedMs) {
            this.entryId = entryId;
            this.rawSkillMarkdown = rawSkillMarkdown;
            this.resources = resources;
            this.lastModifiedMs = lastModifiedMs;
        }
    }

    private final String sourceId;
    private final SkillSourcePriority priority;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Map<String, String> nameToEntryId = new LinkedHashMap<>();

    public InMemorySkillSource(
            @NonNull String sourceId,
            @NonNull SkillSourcePriority priority) {
        this.sourceId = Objects.requireNonNull(sourceId, "sourceId");
        this.priority = Objects.requireNonNull(priority, "priority");
        if (sourceId.isBlank()) {
            throw new IllegalArgumentException("sourceId must not be blank");
        }
    }

    @NonNull
    public synchronized InMemorySkillSource putSkill(
            @NonNull String entryId,
            @NonNull String rawSkillMarkdown) {
        return putSkill(entryId, rawSkillMarkdown, Map.of(), 0L);
    }

    @NonNull
    public synchronized InMemorySkillSource putTextSkill(
            @NonNull String entryId,
            @NonNull String rawSkillMarkdown,
            @NonNull Map<String, String> textResources) {
        Objects.requireNonNull(textResources, "textResources");
        Map<String, byte[]> binary = new LinkedHashMap<>(textResources.size());
        for (Map.Entry<String, String> e : textResources.entrySet()) {
            binary.put(e.getKey(), e.getValue().getBytes(StandardCharsets.UTF_8));
        }
        return putSkill(entryId, rawSkillMarkdown, binary, 0L);
    }

    @NonNull
    public synchronized InMemorySkillSource putSkill(
            @NonNull String entryId,
            @NonNull String rawSkillMarkdown,
            @NonNull Map<String, byte[]> resources,
            long lastModifiedMs) {
        Objects.requireNonNull(entryId, "entryId");
        Objects.requireNonNull(rawSkillMarkdown, "rawSkillMarkdown");
        Objects.requireNonNull(resources, "resources");

        Map<String, byte[]> copy = new LinkedHashMap<>(resources.size());
        for (Map.Entry<String, byte[]> e : resources.entrySet()) {
            byte[] bytes = Objects.requireNonNull(e.getValue(), "resource bytes");
            copy.put(e.getKey(), Arrays.copyOf(bytes, bytes.length));
        }
        entries.put(entryId, new Entry(entryId, rawSkillMarkdown, copy, lastModifiedMs));
        indexNameMapping(entryId, rawSkillMarkdown);
        return this;
    }

    public synchronized boolean removeSkill(@NonNull String entryId) {
        Objects.requireNonNull(entryId, "entryId");
        Entry removed = entries.remove(entryId);
        if (removed != null) {
            nameToEntryId.values().removeIf(id -> id.equals(entryId));
            return true;
        }
        return false;
    }

    @NonNull
    @Override
    public String sourceId() {
        return sourceId;
    }

    @NonNull
    @Override
    public SkillSourcePriority priority() {
        return priority;
    }

    @NonNull
    @Override
    public synchronized List<SkillEntryHandle> scan() {
        nameToEntryId.clear();
        List<SkillEntryHandle> handles = new ArrayList<>(entries.size());
        for (Entry entry : entries.values()) {
            indexNameMapping(entry.entryId, entry.rawSkillMarkdown);
            List<String> paths = new ArrayList<>(entry.resources.keySet());
            paths.sort(String::compareTo);
            handles.add(new SkillEntryHandle(
                    entry.entryId,
                    entry.rawSkillMarkdown,
                    paths,
                    entry.lastModifiedMs));
        }
        return List.copyOf(handles);
    }

    @Nullable
    @Override
    public synchronized String loadBody(@NonNull String skillName) {
        Objects.requireNonNull(skillName, "skillName");
        Entry entry = findEntry(skillName);
        if (entry == null) {
            return null;
        }
        SkillMarkdownParser.ParseResult parsed = SkillMarkdownParser.parse(entry.rawSkillMarkdown);
        if (!parsed.success() || parsed.document() == null) {
            return null;
        }
        return parsed.document().bodyMarkdown();
    }

    @Nullable
    @Override
    public synchronized byte[] loadResource(@NonNull String skillName, @NonNull String relativePath) {
        Objects.requireNonNull(skillName, "skillName");
        String normalizedPath = SkillResourceSandbox.normalizeAndValidate(relativePath);
        Entry entry = findEntry(skillName);
        if (entry == null) {
            return null;
        }
        byte[] data = entry.resources.get(normalizedPath);
        return data != null ? Arrays.copyOf(data, data.length) : null;
    }

    @Nullable
    private Entry findEntry(@NonNull String skillName) {
        String entryId = nameToEntryId.get(skillName);
        if (entryId != null) {
            Entry byName = entries.get(entryId);
            if (byName != null) {
                return byName;
            }
        }
        return entries.get(skillName);
    }

    private void indexNameMapping(@NonNull String entryId, @NonNull String rawSkillMarkdown) {
        nameToEntryId.put(entryId, entryId);
        SkillMarkdownParser.ParseResult parsed = SkillMarkdownParser.parse(rawSkillMarkdown);
        if (parsed.success() && parsed.document() != null) {
            String declaredName = parsed.document().name();
            if (declaredName != null && !declaredName.isBlank()) {
                nameToEntryId.put(declaredName.trim(), entryId);
            }
        }
    }
}
