package com.yovo.biz_agent.model.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 技能激活、卸载或沙箱资源读取失败的结构化运行时异常。 */
public final class SkillException extends RuntimeException {

    private final SkillErrorCode errorCode;

    public SkillException(@NonNull SkillErrorCode errorCode, @NonNull String message) {
        this(errorCode, message, null);
    }

    public SkillException(
            @NonNull SkillErrorCode errorCode,
            @NonNull String message,
            @Nullable Throwable cause) {
        super(Objects.requireNonNull(message, "message"), cause);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
    }

    @NonNull
    public SkillErrorCode errorCode() {
        return errorCode;
    }
}
