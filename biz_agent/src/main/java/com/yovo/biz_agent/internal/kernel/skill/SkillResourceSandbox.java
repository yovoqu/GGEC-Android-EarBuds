package com.yovo.biz_agent.internal.kernel.skill;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.skill.SkillErrorCode;
import com.yovo.biz_agent.model.skill.SkillException;
import com.yovo.biz_agent.model.skill.SkillResourcePayload;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;

/**
 * 技能 Level 3 附属资源安全沙箱：
 * <ul>
 *   <li>严格仅放行 {@code references/} 与 {@code assets/} 目录下的相对路径；</li>
 *   <li>彻底拦截 {@code ..}、{@code .}、反斜杠绕过、绝对路径、盘符/URI 协议、控制字符、
 *       URL 单重/双重编码穿越以及 {@code scripts/} 裸读取；</li>
 *   <li>对本地文件系统提供 {@link File#getCanonicalFile()} 符号链接逃逸防线；</li>
 *   <li>提供 UTF-8 字符边界安全截断与 MIME 类型识别。</li>
 * </ul>
 */
public final class SkillResourceSandbox {

    public static final int DEFAULT_MAX_RESOURCE_BYTES = 64 * 1024;
    private static final String DIR_REFERENCES = "references";
    private static final String DIR_ASSETS = "assets";
    private static final String DIR_SCRIPTS = "scripts";

    private SkillResourceSandbox() {
    }

    /**
     * 规范化并校验相对资源路径；任一安全不变式被违反立即抛出 {@link SkillErrorCode#RESOURCE_PATH_DENIED}。
     */
    @NonNull
    public static String normalizeAndValidate(@NonNull String rawRelativePath) {
        if (rawRelativePath == null || rawRelativePath.isBlank()) {
            throw new SkillException(
                    SkillErrorCode.RESOURCE_PATH_DENIED,
                    "Resource relativePath must not be null or blank");
        }

        // 1. 拦截空字节与控制字符
        for (int i = 0; i < rawRelativePath.length(); i++) {
            char c = rawRelativePath.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new SkillException(
                        SkillErrorCode.RESOURCE_PATH_DENIED,
                        "Control characters are forbidden in resource path");
            }
        }

        // 2. 拦截 URL 编码穿越（含 %2e / %2f / %5c / %00 及 %25 双重编码）
        rejectEncodedTraversal(rawRelativePath);

        // 3. 拦截反斜杠绕过（标准路径强制使用 POSIX '/'）
        if (rawRelativePath.indexOf('\\') >= 0) {
            throw new SkillException(
                    SkillErrorCode.RESOURCE_PATH_DENIED,
                    "Backslashes are forbidden in skill resource path: " + rawRelativePath);
        }

        // 4. 拦截绝对路径与盘符/协议前缀
        if (rawRelativePath.startsWith("/")) {
            throw new SkillException(
                    SkillErrorCode.RESOURCE_PATH_DENIED,
                    "Absolute paths are forbidden in skill resource sandbox: " + rawRelativePath);
        }
        if (rawRelativePath.indexOf(':') >= 0) {
            throw new SkillException(
                    SkillErrorCode.RESOURCE_PATH_DENIED,
                    "Drive letters and URI schemes are forbidden in skill resource path: " + rawRelativePath);
        }

        // 5. 逐段校验，拒绝空段、'.' 与 '..'
        String[] segments = rawRelativePath.split("/", -1);
        if (segments.length < 2) {
            throw new SkillException(
                    SkillErrorCode.RESOURCE_PATH_DENIED,
                    "Resource path must target a file under 'references/' or 'assets/': " + rawRelativePath);
        }

        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                throw new SkillException(
                        SkillErrorCode.RESOURCE_PATH_DENIED,
                        "Path traversal or empty segment is forbidden: " + rawRelativePath);
            }
        }

        // 6. 顶层白名单：仅放行 references/ 与 assets/，显式拦截 scripts/
        String topDir = segments[0];
        if (DIR_SCRIPTS.equals(topDir)) {
            throw new SkillException(
                    SkillErrorCode.RESOURCE_PATH_DENIED,
                    "Direct access to 'scripts/' is forbidden by sandbox policy: " + rawRelativePath);
        }
        if (!DIR_REFERENCES.equals(topDir) && !DIR_ASSETS.equals(topDir)) {
            throw new SkillException(
                    SkillErrorCode.RESOURCE_PATH_DENIED,
                    "Only 'references/' and 'assets/' relative paths are permitted: " + rawRelativePath);
        }

        return String.join("/", segments);
    }

    /**
     * 在本地技能目录内解析受控资源文件，强制通过 {@code getCanonicalFile()} 拦截符号链接逃逸。
     */
    @NonNull
    public static File resolveContainedFile(@NonNull File skillDir, @NonNull String rawRelativePath) {
        Objects.requireNonNull(skillDir, "skillDir");
        String normalizedRel = normalizeAndValidate(rawRelativePath);
        String topDir = normalizedRel.substring(0, normalizedRel.indexOf('/'));

        try {
            Path realSkillPath = skillDir.toPath().toRealPath();
            Path allowedSubRoot = realSkillPath.resolve(topDir);
            if (!java.nio.file.Files.exists(allowedSubRoot)) {
                throw new SkillException(
                        SkillErrorCode.RESOURCE_NOT_FOUND,
                        "Skill resource root not found: " + topDir);
            }
            Path realAllowedSubRoot = allowedSubRoot.toRealPath();
            if (!realAllowedSubRoot.startsWith(realSkillPath)) {
                throw new SkillException(
                        SkillErrorCode.RESOURCE_PATH_DENIED,
                        "Symlink escape detected on resource root: " + rawRelativePath);
            }

            Path candidatePath = realSkillPath.resolve(normalizedRel);
            if (!java.nio.file.Files.exists(candidatePath)) {
                throw new SkillException(
                        SkillErrorCode.RESOURCE_NOT_FOUND,
                        "Skill resource not found: " + normalizedRel);
            }
            Path realTargetPath = candidatePath.toRealPath();
            if (!realTargetPath.startsWith(realSkillPath)
                    || !realTargetPath.startsWith(realAllowedSubRoot)) {
                throw new SkillException(
                        SkillErrorCode.RESOURCE_PATH_DENIED,
                        "Symlink escape detected outside allowed resource root: " + rawRelativePath);
            }
            File realTarget = realTargetPath.toFile();
            if (!realTarget.isFile()) {
                throw new SkillException(
                        SkillErrorCode.RESOURCE_NOT_FOUND,
                        "Skill resource not found: " + normalizedRel);
            }
            return realTarget;
        } catch (IOException ex) {
            throw new SkillException(
                    SkillErrorCode.RESOURCE_LOAD_FAILED,
                    "Failed to resolve canonical path for resource '" + normalizedRel + "'",
                    ex);
        }
    }

    /**
     * 将资源原始字节包装为 {@link SkillResourcePayload}，超限时在安全 UTF-8 字符边界截断。
     */
    @NonNull
    public static SkillResourcePayload buildResourcePayload(
            @NonNull String skillName,
            @NonNull String normalizedRelativePath,
            @NonNull byte[] rawBytes,
            int maxBytes) {
        Objects.requireNonNull(skillName, "skillName");
        Objects.requireNonNull(normalizedRelativePath, "normalizedRelativePath");
        Objects.requireNonNull(rawBytes, "rawBytes");
        int limit = maxBytes > 0 ? maxBytes : DEFAULT_MAX_RESOURCE_BYTES;
        boolean truncated = rawBytes.length > limit;
        String contentText;
        if (!truncated) {
            contentText = new String(rawBytes, StandardCharsets.UTF_8);
        } else {
            int safeLen = findUtf8SafePrefixLength(rawBytes, limit);
            contentText = new String(rawBytes, 0, safeLen, StandardCharsets.UTF_8);
        }
        return new SkillResourcePayload(
                skillName,
                normalizedRelativePath,
                inferMimeType(normalizedRelativePath),
                contentText,
                rawBytes.length,
                truncated);
    }

    @NonNull
    public static String inferMimeType(@NonNull String relativePath) {
        String lower = relativePath.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) {
            return "text/markdown";
        }
        if (lower.endsWith(".json")) {
            return "application/json";
        }
        if (lower.endsWith(".yaml") || lower.endsWith(".yml")) {
            return "application/yaml";
        }
        if (lower.endsWith(".xml")) {
            return "application/xml";
        }
        if (lower.endsWith(".csv")) {
            return "text/csv";
        }
        if (lower.endsWith(".html") || lower.endsWith(".htm")) {
            return "text/html";
        }
        return "text/plain";
    }

    private static void rejectEncodedTraversal(@NonNull String rawPath) {
        String current = rawPath;
        for (int pass = 0; pass < 3; pass++) {
            int pct = current.indexOf('%');
            if (pct < 0) {
                return;
            }
            StringBuilder decoded = new StringBuilder(current.length());
            boolean changed = false;
            for (int i = 0; i < current.length(); i++) {
                char c = current.charAt(i);
                if (c == '%' && i + 2 < current.length()) {
                    int hi = Character.digit(current.charAt(i + 1), 16);
                    int lo = Character.digit(current.charAt(i + 2), 16);
                    if (hi >= 0 && lo >= 0) {
                        int code = (hi << 4) | lo;
                        if (code < 0x20 || code == 0x7F
                                || code == '.' || code == '/' || code == '\\'
                                || code == ':' || code == '%') {
                            throw new SkillException(
                                    SkillErrorCode.RESOURCE_PATH_DENIED,
                                    "URL-encoded traversal or separator is forbidden: " + rawPath);
                        }
                        decoded.append((char) code);
                        i += 2;
                        changed = true;
                        continue;
                    }
                }
                decoded.append(c);
            }
            if (!changed) {
                return;
            }
            current = decoded.toString();
        }
    }

    /** 确保截断字节偏移不落在 UTF-8 多字节序列中间。 */
    private static int findUtf8SafePrefixLength(@NonNull byte[] bytes, int maxLen) {
        int len = Math.min(bytes.length, maxLen);
        while (len > 0 && (bytes[len] & 0xC0) == 0x80) {
            len--;
        }
        return len;
    }
}
