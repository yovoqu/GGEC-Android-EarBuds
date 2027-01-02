package com.ggec.iot.ui.ai.call.subtitle;

import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.common.ToolCardExpandState;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 实时流式字幕 {@link RecyclerView} 适配器（稳定 ID + 增量局部更新）：
 * <ul>
 *   <li>严禁全量重建视图树：通过 {@link DiffUtil} 精准识别流式末行更新与新增回合；</li>
 *   <li>末行流式增量刷新走 Payload 路径，彻底规避 {@code DefaultItemAnimator} 闪烁与重复进场；</li>
 *   <li>支持平滑回收与长对话高帧率滚动。</li>
 * </ul>
 */
public final class AiSubtitleAdapter extends RecyclerView.Adapter<AiSubtitleAdapter.Holder> {

    private static final Object PAYLOAD_CONTENT = new Object();

    private final AiTheme theme;
    @Nullable
    private final Runnable onMediaHeightChanged;
    private final ToolCardExpandState toolExpandState = new ToolCardExpandState();
    private final List<AiSubtitleItem> items = new ArrayList<>();

    public AiSubtitleAdapter(@NonNull AiTheme theme, @Nullable Runnable onMediaHeightChanged) {
        this.theme = theme;
        this.onMediaHeightChanged = onMediaHeightChanged;
        setHasStableIds(true);
    }

    @NonNull
    public ToolCardExpandState toolExpandState() {
        return toolExpandState;
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).id().hashCode() & 0xFFFFFFFFL;
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        AiSubtitleItemView itemView = new AiSubtitleItemView(
                parent.getContext(), theme, onMediaHeightChanged, toolExpandState);
        itemView.setLayoutParams(new RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return new Holder(itemView);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        holder.view.bind(items.get(position), position == items.size() - 1);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position, @NonNull List<Object> payloads) {
        holder.view.bind(items.get(position), position == items.size() - 1);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    /**
     * 提交新一帧字幕快照：高频流式末行更新走 O(1) 快速路径，结构变化走 {@link DiffUtil} 精确派发。
     */
    public void submitItems(@NonNull List<AiSubtitleItem> next) {
        if (next.equals(items)) {
            return;
        }
        int oldSize = items.size();
        int newSize = next.size();

        // 快速路径 1：仅最后一条消息流式追加文本/状态更新（语音通话 95% 以上帧走此路径）
        if (oldSize > 0 && oldSize == newSize && prefixMatches(items, next, oldSize - 1)
                && items.get(oldSize - 1).id().equals(next.get(newSize - 1).id())) {
            items.set(newSize - 1, next.get(newSize - 1));
            notifyItemChanged(newSize - 1, PAYLOAD_CONTENT);
            return;
        }

        // 快速路径 2：末尾追加新回合
        if (oldSize > 0 && newSize > oldSize && prefixMatches(items, next, oldSize)) {
            for (int i = oldSize; i < newSize; i++) {
                items.add(next.get(i));
            }
            // 原末条需要补齐底部间距并从高对比主色平滑切换为历史次色
            notifyItemChanged(oldSize - 1, PAYLOAD_CONTENT);
            notifyItemRangeInserted(oldSize, newSize - oldSize);
            return;
        }

        // 通用路径：DiffUtil 最小变更派发
        List<AiSubtitleItem> oldCopy = new ArrayList<>(items);
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() {
                return oldCopy.size();
            }

            @Override
            public int getNewListSize() {
                return next.size();
            }

            @Override
            public boolean areItemsTheSame(int oldPos, int newPos) {
                return oldCopy.get(oldPos).id().equals(next.get(newPos).id());
            }

            @Override
            public boolean areContentsTheSame(int oldPos, int newPos) {
                boolean oldLast = oldPos == oldCopy.size() - 1;
                boolean newLast = newPos == next.size() - 1;
                return oldLast == newLast
                        && Objects.equals(oldCopy.get(oldPos), next.get(newPos));
            }

            @Nullable
            @Override
            public Object getChangePayload(int oldPos, int newPos) {
                return PAYLOAD_CONTENT;
            }
        }, false);

        items.clear();
        items.addAll(next);
        diff.dispatchUpdatesTo(this);
    }

    public void clear() {
        toolExpandState.clear();
        int oldSize = items.size();
        if (oldSize == 0) {
            return;
        }
        items.clear();
        notifyItemRangeRemoved(0, oldSize);
    }

    private static boolean prefixMatches(
            @NonNull List<AiSubtitleItem> a,
            @NonNull List<AiSubtitleItem> b,
            int count) {
        for (int i = 0; i < count; i++) {
            if (!Objects.equals(a.get(i), b.get(i))) {
                return false;
            }
        }
        return true;
    }

    public static final class Holder extends RecyclerView.ViewHolder {
        final AiSubtitleItemView view;

        Holder(@NonNull AiSubtitleItemView view) {
            super(view);
            this.view = view;
        }
    }
}
