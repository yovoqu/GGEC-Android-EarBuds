package com.yovo.biz_agent.internal.kernel.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.skill.SkillErrorCode;
import com.yovo.biz_agent.model.skill.SkillException;
import com.yovo.biz_agent.model.skill.SkillSourcePriority;
import com.yovo.biz_agent.spi.SkillSource;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 基于纯 Java 文件系统的多根技能源：
 * <ul>
 *   <li>扫描 {@code <rootDir>/<skill-name>/SKILL.md}；</li>
 *   <li>仅枚举 {@code references/} 与 {@code assets/} 相对路径（绝不暴露 {@code scripts/}）；</li>
 *   <li>全部目录与文件访问均通过 {@link Path#toRealPath(java.nio.file.LinkOption...)} 校验边界，彻底拦截符号链接逃逸。</li>
 * </ul>
 */
public final class LocalDirectorySkillSource implements SkillSource {

    private static final String TAG = "LocalDirSkillSource";
    private static final String SKILL_FILE_NAME = "SKILL.md";

    private final String sourceId;
    private final SkillSourcePriority priority;
    private final File rootDir;
    private final AgentLogger logger;
    private final Map<String, File> skillDirIndex = new HashMap<>();

    public LocalDirectorySkillSource(
            @NonNull String sourceId,
            @NonNull SkillSourcePriority priority,
            @NonNull File rootDir) {
        this(sourceId, priority, rootDir, AgentLogger.SILENT);
    }

    public LocalDirectorySkillSource(
            @NonNull String sourceId,
            @NonNull SkillSourcePriority priority,
            @NonNull File rootDir,
            @NonNull AgentLogger logger) {
        this.sourceId = Objects.requireNonNull(sourceId, "sourceId");
        this.priority = Objects.requireNonNull(priority, "priority");
        this.rootDir = Objects.requireNonNull(rootDir, "rootDir");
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
    public File rootDir() {
        return rootDir;
    }

    @NonNull
    @Override
    public synchronized List<SkillEntryHandle> scan() {
        skillDirIndex.clear();
        if (!rootDir.exists() || !rootDir.isDirectory()) {
            return List.of();
        }
        Path realRootPath;
        try {
            realRootPath = rootDir.toPath().toRealPath();
        } catch (IOException ex) {
            logger.e(TAG, "Failed to resolve canonical rootDir: " + rootDir.getPath(), ex);
            return List.of();
        }
        File canonicalRoot = realRootPath.toFile();

        File[] children = canonicalRoot.listFiles();
        if (children == null || children.length == 0) {
            return List.of();
        }
        Arrays.sort(children, Comparator.comparing(File::getName));

        List<SkillEntryHandle> handles = new ArrayList<>();
        for (File child : children) {
            if (!child.isDirectory()) {
                continue;
            }
            Path realChildPath;
            try {
                realChildPath = child.toPath().toRealPath();
            } catch (IOException ex) {
                logger.w(TAG, "Skipping unreadable skill directory: " + child.getName());
                continue;
            }
            if (!realChildPath.startsWith(realRootPath)) {
                logger.w(TAG, "Blocked symlinked skill directory escaping root: " + child.getName());
                continue;
            }
            File canonicalChild = realChildPath.toFile();

            File skillFile = new File(canonicalChild, SKILL_FILE_NAME);
            if (!skillFile.exists()) {
                continue;
            }
            Path realSkillPath;
            try {
                realSkillPath = skillFile.toPath().toRealPath();
            } catch (IOException ex) {
                logger.w(TAG, "Skipping unreadable SKILL.md in " + child.getName());
                continue;
            }
            File canonicalSkillFile = realSkillPath.toFile();
            if (!realSkillPath.startsWith(realChildPath)
                    || !canonicalSkillFile.isFile()) {
                logger.w(TAG, "Blocked symlinked SKILL.md escaping skill directory: " + child.getName());
                continue;
            }

            String rawMarkdown;
            try {
                rawMarkdown = new String(Files.readAllBytes(canonicalSkillFile.toPath()), StandardCharsets.UTF_8);
            } catch (IOException ex) {
                logger.e(TAG, "Failed to read SKILL.md for " + child.getName(), ex);
                continue;
            }

            List<String> resourcePaths = collectAllowedResources(canonicalChild);
            String entryId = child.getName();
            skillDirIndex.put(entryId, canonicalChild);

            SkillMarkdownParser.ParseResult parsed = SkillMarkdownParser.parse(rawMarkdown);
            if (parsed.success() && parsed.document() != null) {
                String declaredName = parsed.document().name();
                if (declaredName != null && !declaredName.isBlank()) {
                    skillDirIndex.put(declaredName.trim(), canonicalChild);
                }
            }

            handles.add(new SkillEntryHandle(
                    entryId,
                    rawMarkdown,
                    resourcePaths,
                    canonicalSkillFile.lastModified()));
        }
        return List.copyOf(handles);
    }

    @Nullable
    @Override
    public synchronized String loadBody(@NonNull String skillName) {
        Objects.requireNonNull(skillName, "skillName");
        File canonicalSkillDir = resolveSkillDirectory(skillName);
        if (canonicalSkillDir == null) {
            return null;
        }
        try {
            Path realSkillDir = canonicalSkillDir.toPath().toRealPath();
            Path realSkillFile = realSkillDir.resolve(SKILL_FILE_NAME).toRealPath();
            if (!realSkillFile.startsWith(realSkillDir)
                    || !Files.isRegularFile(realSkillFile)) {
                return null;
            }
            String raw = new String(Files.readAllBytes(realSkillFile), StandardCharsets.UTF_8);
            SkillMarkdownParser.ParseResult parsed = SkillMarkdownParser.parse(raw);
            if (!parsed.success() || parsed.document() == null) {
                return null;
            }
            return parsed.document().bodyMarkdown();
        } catch (IOException ex) {
            logger.e(TAG, "Failed to load body for skill '" + skillName + "'", ex);
            return null;
        }
    }

    @Nullable
    @Override
    public synchronized byte[] loadResource(@NonNull String skillName, @NonNull String relativePath) {
        Objects.requireNonNull(skillName, "skillName");
        String normalizedPath = SkillResourceSandbox.normalizeAndValidate(relativePath);
        File canonicalSkillDir = resolveSkillDirectory(skillName);
        if (canonicalSkillDir == null) {
            return null;
        }
        File target;
        try {
            target = SkillResourceSandbox.resolveContainedFile(canonicalSkillDir, normalizedPath);
        } catch (SkillException ex) {
            if (ex.errorCode() == SkillErrorCode.RESOURCE_NOT_FOUND) {
                return null;
            }
            throw ex;
        }
        try {
            return Files.readAllBytes(target.toPath());
        } catch (IOException ex) {
            throw new SkillException(
                    SkillErrorCode.RESOURCE_LOAD_FAILED,
                    "Failed to read resource '" + normalizedPath + "' for skill '" + skillName + "'",
                    ex);
        }
    }

    @Nullable
    private File resolveSkillDirectory(@NonNull String skillName) {
        File indexed = skillDirIndex.get(skillName);
        if (indexed != null && indexed.isDirectory()) {
            return indexed;
        }
        if (!rootDir.exists() || !rootDir.isDirectory()) {
            return null;
        }
        try {
            Path realRoot = rootDir.toPath().toRealPath();
            Path fallback = realRoot.resolve(skillName).toRealPath();
            if (fallback.startsWith(realRoot) && Files.isDirectory(fallback)) {
                return fallback.toFile();
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    @NonNull
    private List<String> collectAllowedResources(@NonNull File canonicalSkillDir) {
        List<String> out = new ArrayList<>();
        collectSubtree(canonicalSkillDir, "references", out);
        collectSubtree(canonicalSkillDir, "assets", out);
        out.sort(String::compareTo);
        return List.copyOf(out);
    }

    private void collectSubtree(
            @NonNull File canonicalSkillDir,
            @NonNull String subDirName,
            @NonNull List<String> out) {
        File subDir = new File(canonicalSkillDir, subDirName);
        if (!subDir.exists() || !subDir.isDirectory()) {
            return;
        }
        Path realSkillPath;
        Path realSubRoot;
        try {
            realSkillPath = canonicalSkillDir.toPath().toRealPath();
            realSubRoot = subDir.toPath().toRealPath();
        } catch (IOException ex) {
            logger.w(TAG, "Skipping unreadable resource directory: " + subDirName);
            return;
        }
        if (!realSubRoot.startsWith(realSkillPath)) {
            logger.w(TAG, "Blocked symlinked resource root escaping skill directory: " + subDirName);
            return;
        }
        walkDirectory(realSubRoot, realSubRoot.toFile(), subDirName, out);
    }

    private void walkDirectory(
            @NonNull Path allowedRootPath,
            @NonNull File currentDir,
            @NonNull String relativePrefix,
            @NonNull List<String> out) {
        File[] children = currentDir.listFiles();
        if (children == null || children.length == 0) {
            return;
        }
        Arrays.sort(children, Comparator.comparing(File::getName));
        for (File child : children) {
            Path realChild;
            try {
                realChild = child.toPath().toRealPath();
            } catch (IOException ex) {
                continue;
            }
            if (!realChild.startsWith(allowedRootPath)) {
                logger.w(TAG, "Blocked symlink escaping resource root during scan: "
                        + relativePrefix + "/" + child.getName());
                continue;
            }
            String relPath = relativePrefix + "/" + child.getName();
            if (Files.isDirectory(realChild)) {
                walkDirectory(allowedRootPath, realChild.toFile(), relPath, out);
            } else if (Files.isRegularFile(realChild)) {
                out.add(relPath);
            }
        }
    }
}
