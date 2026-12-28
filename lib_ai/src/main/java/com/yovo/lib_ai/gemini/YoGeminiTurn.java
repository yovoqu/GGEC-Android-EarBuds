package com.yovo.lib_ai.gemini;

import androidx.annotation.NonNull;

import java.util.List;
import java.util.Objects;

/**
 * Gemini {@code contents[]} 中的一轮对话消息（{@code user} / {@code model}）。
 */
public final class YoGeminiTurn {

    public static final String ROLE_USER = "user";
    public static final String ROLE_MODEL = "model";

    private final String role;
    private final List<YoGeminiPart> parts;

    private YoGeminiTurn(String role, List<YoGeminiPart> parts) {
        this.role = role;
        this.parts = parts;
    }

    @NonNull
    public static YoGeminiTurn user(@NonNull String text) {
        return of(ROLE_USER, List.of(YoGeminiPart.text(text)));
    }

    @NonNull
    public static YoGeminiTurn user(@NonNull List<YoGeminiPart> parts) {
        return of(ROLE_USER, parts);
    }

    @NonNull
    public static YoGeminiTurn model(@NonNull String text) {
        return of(ROLE_MODEL, List.of(YoGeminiPart.text(text)));
    }

    @NonNull
    public static YoGeminiTurn model(@NonNull List<YoGeminiPart> parts) {
        return of(ROLE_MODEL, parts);
    }

    @NonNull
    public static YoGeminiTurn of(@NonNull String role, @NonNull List<YoGeminiPart> parts) {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(parts, "parts");
        if (role.isBlank()) {
            throw new IllegalArgumentException("role is required");
        }
        if (parts.isEmpty()) {
            throw new IllegalArgumentException("parts must not be empty");
        }
        return new YoGeminiTurn(role.trim(), List.copyOf(parts));
    }

    @NonNull
    public String role() {
        return role;
    }

    @NonNull
    public List<YoGeminiPart> parts() {
        return parts;
    }

    @NonNull
    public String text() {
        StringBuilder out = new StringBuilder();
        for (YoGeminiPart part : parts) {
            if (part.type() == YoGeminiPart.Type.TEXT && part.text() != null) {
                out.append(part.text());
            }
        }
        return out.toString();
    }
}
