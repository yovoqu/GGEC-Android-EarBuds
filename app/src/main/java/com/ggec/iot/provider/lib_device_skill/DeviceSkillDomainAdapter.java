package com.ggec.iot.provider.lib_device_skill;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiToolResult;
import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.device.skill.DomainDeviceSkill;
import com.yovo.lib_device_skill.DeviceSkill;
import com.yovo.lib_device_skill.DeviceSkillDescriptor;
import com.yovo.lib_device_skill.DeviceSkillKind;
import com.yovo.lib_device_skill.DeviceSkillOperation;
import com.yovo.lib_device_skill.DeviceSkillResult;
import com.yovo.lib_device_skill.DeviceSkillRisk;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * `:lib_device_skill` 到 `:app` 领域层 {@link DomainDeviceSkill} 的唯一统一适配点。
 * <p>各硬件 {@code provider/biz_ggec_*} 适配器只需将对应 Biz SDK 返回的 {@code deviceSkill()}
 * 委托本类转换即可，零跨模块 import 泄漏，100% 满足 {@code checkAppDependencyBoundary}。</p>
 */
public final class DeviceSkillDomainAdapter {

    private DeviceSkillDomainAdapter() {
    }

    @NonNull
    public static DomainDeviceSkill adapt(@NonNull DeviceSkill rawSkill) {
        Objects.requireNonNull(rawSkill, "rawSkill");
        return new DomainDeviceSkill() {
            @NonNull
            @Override
            public Snapshot describe() {
                DeviceSkillDescriptor d = rawSkill.describe();
                List<AiToolSpec> ops = new ArrayList<>(d.operations().size());
                for (DeviceSkillOperation op : d.operations()) {
                    ops.add(toAiToolSpec(op));
                }
                return new Snapshot(
                        d.skillId(),
                        d.deviceCategory(),
                        d.displayName(),
                        d.modelId(),
                        d.summary(),
                        d.toSkillMarkdown(),
                        d.toCompactPromptSummary(),
                        d.contentHash(),
                        ops);
            }

            @Override
            public boolean isAvailable() {
                return rawSkill.isAvailable();
            }

            @Override
            public void execute(
                    @NonNull String operationName,
                    @NonNull String argumentsJson,
                    @NonNull Consumer<AiToolResult> callback) {
                rawSkill.execute(operationName, argumentsJson, result ->
                        callback.accept(toAiToolResult(result)));
            }
        };
    }

    @NonNull
    private static AiToolSpec toAiToolSpec(@NonNull DeviceSkillOperation op) {
        return new AiToolSpec(
                op.name(),
                op.description(),
                op.inputSchemaJson(),
                mapCategory(op.kind()),
                AiToolSpec.ExecutionClass.INTERACTIVE_TURN,
                mapRiskTier(op.risk()),
                op.idempotent(),
                op.risk() == DeviceSkillRisk.HIGH_RISK,
                false,
                op.timeoutMs(),
                op.requiresVision());
    }

    @NonNull
    private static AiToolResult toAiToolResult(@NonNull DeviceSkillResult result) {
        if (!result.ok()) {
            return AiToolResult.error(
                    result.errorCode() != null ? result.errorCode() : "DEVICE_SKILL_ERROR",
                    result.errorMessage() != null ? result.errorMessage() : "Device skill execution failed");
        }
        if (result.hasMedia()) {
            // mediaBytes() 每次调用都会返回防御性拷贝，仅读取一次消除冗余内存分配。
            byte[] media = result.mediaBytes();
            if (media != null && media.length > 0) {
                return AiToolResult.okWithImage(
                        result.outputJson(),
                        media,
                        result.mediaMimeType() != null ? result.mediaMimeType() : "image/jpeg");
            }
        }
        return AiToolResult.ok(result.outputJson());
    }

    @NonNull
    private static AiToolSpec.Category mapCategory(@NonNull DeviceSkillKind kind) {
        return switch (kind) {
            case MEDIA_CAPTURE -> AiToolSpec.Category.MEDIA_PERCEPTION;
            case GET -> AiToolSpec.Category.ENDPOINT_TELEMETRY;
            case SET, ACTION -> AiToolSpec.Category.ENDPOINT_CONTROL;
        };
    }

    @NonNull
    private static AiToolSpec.RiskTier mapRiskTier(@NonNull DeviceSkillRisk risk) {
        return switch (risk) {
            case READ_ONLY -> AiToolSpec.RiskTier.READ_ONLY;
            case STATE_MUTATING -> AiToolSpec.RiskTier.STATE_MUTATING;
            case HIGH_RISK -> AiToolSpec.RiskTier.HIGH_RISK;
        };
    }
}
