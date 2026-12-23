package com.ggec.iot.ui.ai.call.subtitle;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.voice.AiVoiceSnapshot;

import java.util.ArrayList;
import java.util.List;

/**
 * 领域模型 -> 表现层数据映射器 (Domain to UI Mapper)。
 *
 * <p>纯函数无状态转换，实现领域实体与 UI 模型的强隔离与高内聚，
 * 过滤既无文本也无图片的空回合，支持图片消息透传与角色枚举类型投影。
 */
public final class AiSubtitleMapper {

    private AiSubtitleMapper() {}

    @NonNull
    public static List<AiSubtitleItem> fromDomainTurns(@NonNull List<AiVoiceSnapshot.Turn> domainTurns) {
        if (domainTurns.isEmpty()) {
            return List.of();
        }
        List<AiSubtitleItem> items = new ArrayList<>(domainTurns.size());
        for (AiVoiceSnapshot.Turn turn : domainTurns) {
            String normalized = normalizeText(turn.text(), turn.finalTranscript());
            if (normalized.isEmpty() && !turn.hasImage()) {
                continue;
            }
            items.add(new AiSubtitleItem(
                    turn.id(),
                    turn.user() ? AiSubtitleItem.Speaker.USER : AiSubtitleItem.Speaker.AI,
                    normalized,
                    turn.finalTranscript(),
                    turn.imageBytes(),
                    turn.imageMimeType()
            ));
        }
        return List.copyOf(items);
    }

    @NonNull
    private static String normalizeText(@NonNull String raw, boolean finalized) {
        int start = 0;
        int end = raw.length();
        while (start < end && Character.isWhitespace(raw.charAt(start))) {
            start++;
        }
        if (finalized) {
            while (end > start && Character.isWhitespace(raw.charAt(end - 1))) {
                end--;
            }
        }
        return start == 0 && end == raw.length() ? raw : raw.substring(start, end);
    }
}
