package com.yovo.biz_agent.internal.android.skill;

import android.content.res.AssetManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.skill.SkillMarkdownParser;
import com.yovo.biz_agent.internal.kernel.skill.SkillResourceSandbox;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.skill.SkillSourcePriority;
import com.yovo.biz_agent.spi.SkillSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Android {@link AssetManager} 内置技能源：
 * <ul>
 *   <li>默认扫描 {@code assets/skills/<name>/SKILL.md}；</li>
 *   <li>按需枚举 {@code references/} 与 {@code assets/} 子目录（绝不暴露 {@code scripts/}）；</li>
 *   <li>所有 Level 3 资源读取均经过 {@link SkillResourceSandbox#normalizeAndValidate(String)} 防穿越校验。</li>
 * </ul>
 */
public final class AndroidAssetSkillSource implements SkillSource {

    public static final String DEFAULT_SOURCE_ID = "builtin:android-assets";
    public static final String DEFAULT_ASSET_ROOT = "skills";

    private static final String TAG = "AndroidAssetSkillSource";
    private static final String SKILL_FILE_NAME = "SKILL.md";

    private final String sourceId;
    private final SkillSourcePriority priority;
    private final AssetManager assetManager;
    private final String assetRoot;
    private final AgentLogger logger;
    private final Map<String, String> skillAssetPrefixIndex = new HashMap<>();

    public AndroidAssetSkillSource(@NonNull AssetManager assetManager) {
        this(DEFAULT_SOURCE_ID, SkillSourcePriority.BUILTIN_ASSETS, assetManager, DEFAULT_ASSET_ROOT, AgentLogger.SILENT);
    }

    public AndroidAssetSkillSource(
            @NonNull AssetManager assetManager,
            @NonNull AgentLogger logger) {
        this(DEFAULT_SOURCE_ID, SkillSourcePriority.BUILTIN_ASSETS, assetManager, DEFAULT_ASSET_ROOT, logger);
    }

    public AndroidAssetSkillSource(
            @NonNull String sourceId,
            @NonNull SkillSourcePriority priority,
            @NonNull AssetManager assetManager,
            @NonNull String assetRoot,
            @NonNull AgentLogger logger) {
        this.sourceId = Objects.requireNonNull(sourceId, "sourceId");
        this.priority = Objects.requireNonNull(priority, "priority");
        this.assetManager = Objects.requireNonNull(assetManager, "assetManager");
        this.assetRoot = normalizeRoot(Objects.requireNonNull(assetRoot, "assetRoot"));
        this.logger = Objects.requireNonNull(logger, "logger");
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
    public synchronized List<SkillEntryHandle> scan() {
        skillAssetPrefixIndex.clear();
        String[] skillDirs;
        try {
            skillDirs = assetManager.list(assetRoot);
        } catch (IOException ex) {
            logger.e(TAG, "Failed to list Android assets under '" + assetRoot + "'", ex);
            return List.of();
        }
        if (skillDirs == null || skillDirs.length == 0) {
            return List.of();
        }
        Arrays.sort(skillDirs);

        List<SkillEntryHandle> handles = new ArrayList<>();
        for (String dirName : skillDirs) {
            if (dirName == null || dirName.isBlank()) {
                continue;
            }
            String skillPrefix = assetRoot.isEmpty() ? dirName : assetRoot + "/" + dirName;
            String skillMdPath = skillPrefix + "/" + SKILL_FILE_NAME;
            byte[] rawBytes = readAssetBytesQuietly(skillMdPath);
            if (rawBytes == null) {
                continue;
            }
            String rawMarkdown = new String(rawBytes, StandardCharsets.UTF_8);
            List<String> resourcePaths = new ArrayList<>();
            collectAssetsSubtree(skillPrefix, "references", resourcePaths);
            collectAssetsSubtree(skillPrefix, "assets", resourcePaths);
            resourcePaths.sort(String::compareTo);

            skillAssetPrefixIndex.put(dirName, skillPrefix);
            SkillMarkdownParser.ParseResult parsed = SkillMarkdownParser.parse(rawMarkdown);
            if (parsed.success() && parsed.document() != null) {
                String declaredName = parsed.document().name();
                if (declaredName != null && !declaredName.isBlank()) {
                    skillAssetPrefixIndex.put(declaredName.trim(), skillPrefix);
                }
            }
            handles.add(new SkillEntryHandle(dirName, rawMarkdown, resourcePaths));
        }
        return List.copyOf(handles);
    }

    @Nullable
    @Override
    public synchronized String loadBody(@NonNull String skillName) {
        Objects.requireNonNull(skillName, "skillName");
        String prefix = resolveAssetPrefix(skillName);
        byte[] rawBytes = readAssetBytesQuietly(prefix + "/" + SKILL_FILE_NAME);
        if (rawBytes == null) {
            return null;
        }
        String raw = new String(rawBytes, StandardCharsets.UTF_8);
        SkillMarkdownParser.ParseResult parsed = SkillMarkdownParser.parse(raw);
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
        String prefix = resolveAssetPrefix(skillName);
        return readAssetBytesQuietly(prefix + "/" + normalizedPath);
    }

    @NonNull
    private String resolveAssetPrefix(@NonNull String skillName) {
        String indexed = skillAssetPrefixIndex.get(skillName);
        if (indexed != null) {
            return indexed;
        }
        return assetRoot.isEmpty() ? skillName : assetRoot + "/" + skillName;
    }

    private void collectAssetsSubtree(
            @NonNull String skillPrefix,
            @NonNull String subDir,
            @NonNull List<String> out) {
        walkAssetDirectory(skillPrefix + "/" + subDir, subDir, out);
    }

    private void walkAssetDirectory(
            @NonNull String fullAssetPath,
            @NonNull String relativePrefix,
            @NonNull List<String> out) {
        String[] children;
        try {
            children = assetManager.list(fullAssetPath);
        } catch (IOException ex) {
            return;
        }
        if (children == null || children.length == 0) {
            return;
        }
        Arrays.sort(children);
        for (String child : children) {
            if (child == null || child.isBlank()) {
                continue;
            }
            String childFullPath = fullAssetPath + "/" + child;
            String childRelPath = relativePrefix + "/" + child;
            String[] grandChildren;
            try {
                grandChildren = assetManager.list(childFullPath);
            } catch (IOException ex) {
                grandChildren = null;
            }
            if (grandChildren != null && grandChildren.length > 0) {
                walkAssetDirectory(childFullPath, childRelPath, out);
            } else if (isReadableAssetFile(childFullPath)) {
                out.add(childRelPath);
            }
        }
    }

    private boolean isReadableAssetFile(@NonNull String assetPath) {
        try (InputStream ignored = assetManager.open(assetPath)) {
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    @Nullable
    private byte[] readAssetBytesQuietly(@NonNull String assetPath) {
        try (InputStream in = assetManager.open(assetPath);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int read;
            while ((read = in.read(buf)) != -1) {
                baos.write(buf, 0, read);
            }
            return baos.toByteArray();
        } catch (IOException ex) {
            return null;
        }
    }

    @NonNull
    private static String normalizeRoot(@NonNull String raw) {
        String trimmed = raw.trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
