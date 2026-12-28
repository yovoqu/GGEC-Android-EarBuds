package com.yovo.biz_agent.internal.kernel.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.skill.SkillException;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code SKILL.md} Schema 严格校验器（对齐 agentskills.io 规范）：
 * <ul>
 *   <li>{@code name}：必填，kebab-case 正则 {@code ^[a-z0-9]+(?:-[a-z0-9]+)*$}，长度 1..64；</li>
 *   <li>{@code description}：必填，非空且长度 <= 1024 字符；</li>
 *   <li>{@code allowed_modalities}：若声明则必须全部为合法 {@link Modality}；</li>
 *   <li>正文行数超过 500 行时记录性能告警（不阻断索引）；</li>
 *   <li>附属资源路径逐一经过 {@link SkillResourceSandbox} 过滤校验，屏蔽非法或 {@code scripts/} 条目。</li>
 * </ul>
 */
public final class SkillSchemaValidator {

    public static final int MAX_NAME_LENGTH = 64;
    public static final int MAX_DESCRIPTION_LENGTH = 1024;
    public static final int RECOMMENDED_MAX_BODY_LINES = 500;

    private static final Pattern KEBAB_CASE_NAME = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");

    public record ValidationResult(
            boolean valid,
            @Nullable String errorMessage,
            @NonNull List<String> warnings,
            @NonNull String normalizedVersion,
            @NonNull Set<String> requiredTools,
            @NonNull Set<Modality> allowedModalities,
            @NonNull Set<String> tags,
            @NonNull List<String> sanitizedResourcePaths) {

        public ValidationResult {
            warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings"));
            Objects.requireNonNull(normalizedVersion, "normalizedVersion");
            requiredTools = Set.copyOf(Objects.requireNonNull(requiredTools, "requiredTools"));
            allowedModalities = Set.copyOf(Objects.requireNonNull(allowedModalities, "allowedModalities"));
            tags = Set.copyOf(Objects.requireNonNull(tags, "tags"));
            sanitizedResourcePaths = List.copyOf(Objects.requireNonNull(sanitizedResourcePaths, "sanitizedResourcePaths"));
        }

        @NonNull
        public static ValidationResult invalid(@NonNull String errorMessage) {
            return new ValidationResult(
                    false,
                    Objects.requireNonNull(errorMessage, "errorMessage"),
                    List.of(),
                    "1.0.0",
                    Set.of(),
                    Set.of(),
                    Set.of(),
                    List.of());
        }
    }

    private SkillSchemaValidator() {
    }

    @NonNull
    public static ValidationResult validate(
            @NonNull SkillMarkdownParser.ParsedSkillDocument doc,
            @Nullable String entryId,
            @NonNull List<String> rawResourcePaths) {
        Objects.requireNonNull(doc, "doc");
        Objects.requireNonNull(rawResourcePaths, "rawResourcePaths");

        String name = doc.name();
        if (name == null || name.isBlank()) {
            return ValidationResult.invalid("Missing required frontmatter field 'name'");
        }
        if (name.length() > MAX_NAME_LENGTH) {
            return ValidationResult.invalid(
                    "Skill name '" + name + "' exceeds maximum length of " + MAX_NAME_LENGTH + " characters");
        }
        if (!KEBAB_CASE_NAME.matcher(name).matches()) {
            return ValidationResult.invalid(
                    "Skill name '" + name + "' must match kebab-case pattern ^[a-z0-9]+(?:-[a-z0-9]+)*$");
        }

        String description = doc.description();
        if (description == null || description.isBlank()) {
            return ValidationResult.invalid("Missing required frontmatter field 'description'");
        }
        if (description.length() > MAX_DESCRIPTION_LENGTH) {
            return ValidationResult.invalid(
                    "Skill description length (" + description.length()
                            + ") exceeds maximum of " + MAX_DESCRIPTION_LENGTH + " characters");
        }

        Set<String> requiredTools = new LinkedHashSet<>();
        for (String tool : doc.requiredTools()) {
            String trimmed = tool == null ? "" : tool.trim();
            if (trimmed.isEmpty()) {
                return ValidationResult.invalid("Field 'required_tools' contains blank tool name");
            }
            requiredTools.add(trimmed);
        }

        Set<Modality> allowedModalities = new LinkedHashSet<>();
        for (String mod : doc.allowedModalities()) {
            String trimmed = mod == null ? "" : mod.trim().toUpperCase(Locale.ROOT);
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                allowedModalities.add(Modality.valueOf(trimmed));
            } catch (IllegalArgumentException ex) {
                return ValidationResult.invalid(
                        "Unsupported modality '" + mod + "' in 'allowed_modalities'");
            }
        }

        Set<String> tags = new LinkedHashSet<>();
        for (String tag : doc.tags()) {
            String trimmed = tag == null ? "" : tag.trim();
            if (!trimmed.isEmpty()) {
                tags.add(trimmed);
            }
        }

        List<String> warnings = new ArrayList<>();
        if (doc.bodyLineCount() > RECOMMENDED_MAX_BODY_LINES) {
            warnings.add("Skill '" + name + "' body has " + doc.bodyLineCount()
                    + " lines (recommended <= " + RECOMMENDED_MAX_BODY_LINES + " lines)");
        }
        if (entryId != null && !entryId.isBlank() && !entryId.equals(name)) {
            warnings.add("Skill directory/entry '" + entryId
                    + "' does not match frontmatter name '" + name + "'");
        }

        List<String> sanitizedResources = new ArrayList<>();
        Set<String> dedupResources = new LinkedHashSet<>();
        for (String rawPath : rawResourcePaths) {
            try {
                String clean = SkillResourceSandbox.normalizeAndValidate(rawPath);
                if (dedupResources.add(clean)) {
                    sanitizedResources.add(clean);
                }
            } catch (SkillException ex) {
                warnings.add("Ignored disallowed resource path '" + rawPath + "': " + ex.getMessage());
            }
        }

        String normalizedVersion = (doc.version() == null || doc.version().isBlank())
                ? "1.0.0"
                : doc.version().trim();

        return new ValidationResult(
                true,
                null,
                warnings,
                normalizedVersion,
                requiredTools,
                allowedModalities,
                tags,
                sanitizedResources);
    }
}
