package com.ggec.iot.ui.ai.chat;

import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.ui.ai.AiTheme;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 消息列表。条目靠 id 判断是不是同一条，靠记录的值相等判断画面有没有变，
 * 所以流式输出时只有正在生成的那一条会重新绑定。
 */
final class AiMessageAdapter extends ListAdapter<AiMessageUi, RecyclerView.ViewHolder> {

    private static final int TYPE_USER = 1;
    private static final int TYPE_ASSISTANT = 2;

    private final AiTheme theme;
    private final AiMessageActions actions;
    @Nullable
    private final Runnable onItemHeightChanged;
    private final Map<String, Boolean> toolExpandOverrides = new HashMap<>();
    @Nullable
    private AiProcessDisplayMode lastProcessDisplayMode;

    AiMessageAdapter(
            @NonNull AiTheme theme,
            @NonNull AiMessageActions actions,
            @Nullable Runnable onItemHeightChanged) {
        super(new DiffUtil.ItemCallback<>() {
            @Override
            public boolean areItemsTheSame(@NonNull AiMessageUi oldItem, @NonNull AiMessageUi newItem) {
                return oldItem.id().equals(newItem.id());
            }

            @Override
            public boolean areContentsTheSame(@NonNull AiMessageUi oldItem, @NonNull AiMessageUi newItem) {
                return oldItem.equals(newItem);
            }
        });
        this.theme = theme;
        this.actions = actions;
        this.onItemHeightChanged = onItemHeightChanged;
        setHasStableIds(false);
    }

    @Override
    public int getItemViewType(int position) {
        return getItem(position).fromUser() ? TYPE_USER : TYPE_ASSISTANT;
    }

    @Override
    public void submitList(@Nullable List<AiMessageUi> list, @Nullable Runnable commitCallback) {
        if (list != null && !list.isEmpty()) {
            AiProcessDisplayMode nextMode = list.get(list.size() - 1).processDisplayMode();
            if (lastProcessDisplayMode != null && lastProcessDisplayMode != nextMode) {
                toolExpandOverrides.clear();
            }
            lastProcessDisplayMode = nextMode;
        }
        super.submitList(list, commitCallback);
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (viewType == TYPE_USER) {
            return new UserHolder(new AiUserMessageView(theme, actions, onItemHeightChanged));
        }
        return new AssistantHolder(
                new AiAssistantMessageView(theme, actions, onItemHeightChanged, toolExpandOverrides));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        AiMessageUi message = getItem(position);
        if (holder instanceof UserHolder user) {
            user.view.bind(message);
        } else if (holder instanceof AssistantHolder assistant) {
            assistant.view.bind(message);
        }
    }

    private static final class UserHolder extends RecyclerView.ViewHolder {
        final AiUserMessageView view;

        UserHolder(AiUserMessageView view) {
            super(view);
            this.view = view;
        }
    }

    private static final class AssistantHolder extends RecyclerView.ViewHolder {
        final AiAssistantMessageView view;

        AssistantHolder(AiAssistantMessageView view) {
            super(view);
            this.view = view;
        }
    }
}
