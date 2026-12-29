package com.yovo.biz_agent.internal.kernel.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.skill.SkillManifest;
import com.yovo.biz_agent.model.skill.SkillSourcePriority;
import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.spi.SkillSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 动态节点编程式技能源（默认优先级 {@link SkillSourcePriority#HOST_DYNAMIC_NODE}）：
 * <ul>
 *   <li>支持运行期编程式增删改清（{@code putSkill} / {@code removeSkill} / {@code clear}）；</li>
 *   <li>支持从 {@link SkillDescriptor}、{@link SkillManifest} 或原始 {@code SKILL.md} 注册；</li>
 *   <li>基于 {@code contentHash} 精确去重并在实际变更时通知订阅者（由 {@link SkillEngineImpl} 自动热重载）；</li>
 *   <li>统一收编设备节点与动态扩展技能，替代独立内存技能注册表。</li>
 * </ul>
 */
public final class DynamicSkillSource implements SkillSource {

    public static final String DEFAULT_SOURCE_ID = "host:dynamic-node";

    private record Entry(
            @NonNull String name,
            @NonNull String rawSkillMarkdown,
            @NonNull String contentHash,
            @NonNull Map<String, byte[]> resources,
            long lastModifiedMs) {
    }

    private final String sourceId;
    private final SkillSourcePriority priority;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();

    public DynamicSkillSource() {
        this(DEFAULT_SOURCE_ID, SkillSourcePriority.HOST_DYNAMIC_NODE);
    }

    public DynamicSkillSource(@NonNull String sourceId) {
        this(sourceId, SkillSourcePriority.HOST_DYNAMIC_NODE);
    }

    public DynamicSkillSource(
            @NonNull String sourceId,
            @NonNull SkillSourcePriority priority) {
        this.sourceId = Objects.requireNonNull(sourceId, "sourceId");
        this.priority = Objects.requireNonNull(priority, "priority");
        if (sourceId.isBlank()) {
            throw new IllegalArgumentException("sourceId must not be blank");
        }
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
    public AgentSubscription onChanged(@NonNull Runnable listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.addIfAbsent(listener);
        return () -> listeners.remove(listener);
    }

    /**
     * 通过 {@link SkillDescriptor} 与正文 Markdown 注册或更新技能；若 {@code contentHash} 发生变化则触发变更通知。
     */
    @NonNull
    public String putSkill(
            @NonNull SkillDescriptor descriptor,
            @NonNull String bodyMarkdown) {
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(bodyMarkdown, "bodyMarkdown");
        String normalizedName = toKebabCase(descriptor.name().isBlank() ? descriptor.id() : descriptor.name());
        String markdown = buildSkillMarkdown(
                normalizedName,
                descriptor.triggerDescription(),
                "1.0.0",
                null,
                List.of(),
                List.of(),
                new ArrayList<>(descriptor.toolTags()),
                bodyMarkdown);
        return putSkill(normalizedName, markdown, Map.of());
    }

    /**
     * 通过 {@link SkillManifest} 与正文 Markdown 注册或更新技能；若 {@code contentHash} 发生变化则触发变更通知。
     */
    @NonNull
    public String putSkill(
            @NonNull SkillManifest manifest,
            @NonNull String bodyMarkdown) {
        return putSkill(manifest, bodyMarkdown, Map.of());
    }

    /**
     * 通过 {@link SkillManifest}、正文 Markdown 与附属资源字节注册或更新技能。
     */
    @NonNull
    public String putSkill(
            @NonNull SkillManifest manifest,
            @NonNull String bodyMarkdown,
            @NonNull Map<String, byte[]> resources) {
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(bodyMarkdown, "bodyMarkdown");
        Objects.requireNonNull(resources, "resources");
        List<String> modNames = new ArrayList<>(manifest.allowedModalities().size());
        for (Modality mod : manifest.allowedModalities()) {
            modNames.add(mod.name());
        }
        String markdown = buildSkillMarkdown(
                manifest.name(),
                manifest.description(),
                manifest.version(),
                manifest.license(),
                new ArrayList<>(manifest.requiredTools()),
                modNames,
                new ArrayList<>(manifest.tags()),
                bodyMarkdown);
        return putSkill(manifest.name(), markdown, resources);
    }

    /**
     * 通过原始 {@code SKILL.md} 字符串注册或更新技能。
     */
    @NonNull
    public String putSkill(
            @NonNull String name,
            @NonNull String rawSkillMarkdown) {
        return putSkill(name, rawSkillMarkdown, Map.of());
    }

    /**
     * 通过原始 {@code SKILL.md} 与可选附属资源注册或更新技能；返回新内容的 SHA-256 {@code contentHash}。
     */
    @NonNull
    public String putSkill(
            @NonNull String name,
            @NonNull String rawSkillMarkdown,
            @NonNull Map<String, byte[]> resources) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(rawSkillMarkdown, "rawSkillMarkdown");
        Objects.requireNonNull(resources, "resources");
        if (name.isBlank()) {
            throw new IllegalArgumentException("Skill name must not be blank");
        }

        String contentHash = SkillMarkdownParser.computeContentHash(rawSkillMarkdown);
        Map<String, byte[]> copy = new LinkedHashMap<>(resources.size());
        for (Map.Entry<String, byte[]> pair : resources.entrySet()) {
            String key = Objects.requireNonNull(pair.getKey(), "resource path");
            byte[] val = Objects.requireNonNull(pair.getValue(), "resource bytes");
            copy.put(key, Arrays.copyOf(val, val.length));
        }

        boolean changed;
        synchronized (this) {
            Entry previous = entries.get(name);
            changed = previous == null
                    || !previous.contentHash().equals(contentHash)
                    || !resourcesEqual(previous.resources(), copy);
            entries.put(name, new Entry(name, rawSkillMarkdown, contentHash, copy, System.currentTimeMillis()));
        }
        if (changed) {
            notifyListeners();
        }
        return contentHash;
    }

    /**
     * 移除指定名称的动态技能；若实际发生移除则触发变更通知。
     */
    public boolean removeSkill(@NonNull String name) {
        Objects.requireNonNull(name, "name");
        Entry removed;
        synchronized (this) {
            removed = entries.remove(name);
        }
        if (removed != null) {
            notifyListeners();
            return true;
        }
        return false;
    }

    /**
     * 清空全部动态技能；若此前非空则触发变更通知。
     */
    public void clear() {
        boolean hadEntries;
        synchronized (this) {
            hadEntries = !entries.isEmpty();
            entries.clear();
        }
        if (hadEntries) {
            notifyListeners();
        }
    }

    public synchronized int size() {
        return entries.size();
    }

    @NonNull
    @Override
    public synchronized List<SkillEntryHandle> scan() {
        List<SkillEntryHandle> handles = new ArrayList<>(entries.size());
        for (Entry entry : entries.values()) {
            List<String> paths = new ArrayList<>(entry.resources().keySet());
            paths.sort(String::compareTo);
            handles.add(new SkillEntryHandle(
                    entry.name(),
                    entry.rawSkillMarkdown(),
                    paths,
                    entry.lastModifiedMs()));
        }
        return List.copyOf(handles);
    }

    @Nullable
    @Override
    public synchronized String loadBody(@NonNull String skillName) {
        Objects.requireNonNull(skillName, "skillName");
        Entry entry = entries.get(skillName);
        if (entry == null) {
            return null;
        }
        SkillMarkdownParser.ParseResult parsed = SkillMarkdownParser.parse(entry.rawSkillMarkdown());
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
        Entry entry = entries.get(skillName);
        if (entry == null) {
            return null;
        }
        byte[] data = entry.resources().get(normalizedPath);
        return data != null ? Arrays.copyOf(data, data.length) : null;
    }

    private void notifyListeners() {
        for (Runnable listener : listeners) {
            listener.run();
        }
    }

    private static boolean resourcesEqual(
            @NonNull Map<String, byte[]> a,
            @NonNull Map<String, byte[]> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (Map.Entry<String, byte[]> pair : a.entrySet()) {
            byte[] other = b.get(pair.getKey());
            if (other == null || !Arrays.equals(pair.getValue(), other)) {
                return false;
            }
        }
        return true;
    }

    @NonNull
    private static String buildSkillMarkdown(
            @NonNull String name,
            @NonNull String description,
            @NonNull String version,
            @Nullable String license,
            @NonNull List<String> requiredTools,
            @NonNull List<String> allowedModalities,
            @NonNull List<String> tags,
            @NonNull String bodyMarkdown) {
        StringBuilder sb = new StringBuilder(256 + bodyMarkdown.length());
        sb.append("---\n");
        sb.append("name: ").append(name).append('\n');
        sb.append("description: \"").append(escapeYamlDoubleQuoted(description)).append("\"\n");
        sb.append("version: \"").append(escapeYamlDoubleQuoted(version)).append("\"\n");
        if (license != null && !license.isBlank()) {
            sb.append("license: \"").append(escapeYamlDoubleQuoted(license)).append("\"\n");
        }
        if (!requiredTools.isEmpty()) {
            requiredTools.sort(String::compareTo);
            sb.append("required_tools:\n");
            for (String tool : requiredTools) {
                sb.append("  - ").append(tool).append('\n');
            }
        }
        if (!allowedModalities.isEmpty()) {
            allowedModalities.sort(String::compareTo);
            sb.append("allowed_modalities:\n");
            for (String mod : allowedModalities) {
                sb.append("  - ").append(mod).append('\n');
            }
        }
        if (!tags.isEmpty()) {
            tags.sort(String::compareTo);
            sb.append("tags:\n");
            for (String tag : tags) {
                sb.append("  - ").append(tag).append('\n');
            }
        }
        sb.append("---\n");
        sb.append(bodyMarkdown);
        if (!bodyMarkdown.endsWith("\n")) {
            sb.append('\n');
        }
        return new String(sb.toString().getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }

    @NonNull
    private static String escapeYamlDoubleQuoted(@NonNull String raw) {
        return raw.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\r", " ")
                .replace("\n", " ");
    }

    @NonNull
    private static String toKebabCase(@NonNull String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        boolean prevDash = true;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            boolean alnum = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
            if (alnum) {
                sb.append(c);
                prevDash = false;
            } else if (!prevDash) {
                sb.append('-');
                prevDash = true;
            }
        }
        String result = sb.toString();
        while (result.endsWith("-")) {
            result = result.substring(0, result.length() - 1);
        }
        return result.isEmpty() ? "dynamic-skill" : result;
    }
}
