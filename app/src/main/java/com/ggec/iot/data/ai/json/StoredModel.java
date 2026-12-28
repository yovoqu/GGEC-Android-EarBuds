package com.ggec.iot.data.ai.json;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.data.store.DocumentFormatException;
import com.ggec.iot.domain.ai.model.AiModel;
import com.ggec.iot.domain.ai.model.AiModelCategory;
import com.ggec.iot.domain.ai.model.AiModelFeature;

import java.util.Set;

/**
 * 持久化里的一个实时模型条目：只保留「重新打开应用还需要知道的东西」。
 *
 * <p>保留模型 id、类别与关键能力标签（视觉/工具/推理/全双工），以便重启后无需重新拉取即可
 * 准确排序与展示模型能力标签。</p>
 *
 * @param id         模型 id
 * @param categoryId 类别 id；未记录时为 {@code null}
 * @param features   已记录的能力集合；旧版本缓存无此字段时为空集合
 */
record StoredModel(@NonNull String id, @Nullable String categoryId, @NonNull Set<AiModelFeature> features) {

    StoredModel(@NonNull String id, @Nullable String categoryId) {
        this(id, categoryId, Set.of());
    }

    StoredModel {
        features = features == null ? Set.of() : Set.copyOf(features);
    }

    @NonNull
    static StoredModel of(@NonNull AiModel model) {
        AiModelCategory category = model.category();
        return new StoredModel(model.id(), category == null ? null : category.id(), model.features());
    }

    /** 还原成领域值。 */
    @NonNull
    AiModel toDomain() {
        if (id.isBlank()) {
            throw new DocumentFormatException("id", "realtime model id is blank");
        }
        if (categoryId == null) {
            return new AiModel(id, id, null, null, features, false, null);
        }
        AiModelCategory category = AiModelCategory.fromId(categoryId);
        if (category == null) {
            throw new DocumentFormatException("category",
                    "unknown realtime model category " + categoryId);
        }
        return new AiModel(id, id, null, null, features, false, category);
    }
}
