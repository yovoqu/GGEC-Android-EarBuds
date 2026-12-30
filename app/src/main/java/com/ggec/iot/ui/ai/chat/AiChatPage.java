package com.ggec.iot.ui.ai.chat;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.Observer;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentApprovalDecision;
import com.ggec.iot.domain.ai.agent.AgentPendingApproval;
import com.ggec.iot.ui.ai.AiDialogs;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.call.AiVoiceModelSelectActivity;
import com.ggec.iot.ui.ai.settings.AiSettingsActivity;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.yohu.youi.api.feedback.YoDialog;
import com.yohu.youi.api.feedback.YoToast;

/**
 * AI 标签页：页内标题行、消息列表（或空状态）、底部输入区。
 *
 * <p>这一页不再用 {@code YoPage}：标签栏本身就是窗口级容器，再套一页标题栏是库明确禁止的
 * 窗口壳嵌套，也会让顶部留白和底部避让各补两遍。标题行、顶部留白和底部避让都由这一页自己管
 * （见 {@link AiChatInsets}）。</p>
 *
 * <p>页面不保存对话状态，只把 {@link AiChatViewModel} 的界面状态画出来、把用户操作转交给它。</p>
 */
public final class AiChatPage implements AiMessageActions {

    private final AppCompatActivity activity;
    private final AiChatViewModel viewModel;
    private final AiTheme theme;
    private final YoComponents components = new YoComponents();

    private final LinearLayout root;
    private final AiChatHeaderView header;
    private final AiChatContentView content;
    private final AiComposerView composer;
    private final LinearLayout composerBlock;
    private final AiChatInsets insets;
    private final AiChatMenus menus;
    private final Runnable onHistory;
    private final Observer<AiChatUiState> stateObserver = this::render;
    @Nullable
    private String shownApprovalId;
    @Nullable
    private YoDialog approvalDialog;

    public AiChatPage(@NonNull AppCompatActivity activity, @NonNull AiChatViewModel viewModel,
                      @NonNull Runnable onBack, @NonNull Runnable onHistory) {
        this.activity = activity;
        this.viewModel = viewModel;
        this.onHistory = onHistory;
        this.theme = AiTheme.of(activity);

        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(theme.base.gradientVertical(theme.aiAmbientTop, theme.page, 0f));

        menus = new AiChatMenus(activity, new AiChatMenus.Listener() {
            @Override
            public void onNewConversation() {
                viewModel.newConversation();
            }

            @Override
            public void onSettings() {
                activity.startActivity(AiSettingsActivity.intent(activity));
            }

            @Override
            public void onCopy(@NonNull String text) {
                AiChatPage.this.onCopy(text);
            }

            @Override
            public void onRegenerate() {
                AiChatPage.this.onRegenerate();
            }

            @Override
            public void onDelete(@NonNull String messageId) {
                AiChatPage.this.onDelete(messageId);
            }
        });
        header = new AiChatHeaderView(activity, theme, new AiChatHeaderView.Listener() {
            @Override
            public void onBack() {
                onBack.run();
            }

            @Override
            public void onHistory() {
                onHistory.run();
            }

            @Override
            public void onCall() {
                openCall();
            }

            @Override
            public void onMore() {
                menus.showPageMenu(header.moreAnchor());
            }
        });
        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        content = new AiChatContentView(activity, theme, components, this,
                new AiChatContentView.Listener() {
                    @Override
                    public void onSuggestion(@NonNull String text) {
                        viewModel.send(text);
                    }

                    @Override
                    public void onScrollEdgeFraction(float fraction) {
                        header.setScrollEdgeFraction(fraction);
                    }

                    @Override
                    public void onOpenSettings() {
                        activity.startActivity(AiSettingsActivity.intent(activity));
                    }
                });
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---- 输入区 ----
        composer = new AiComposerView(theme);
        composerBlock = new LinearLayout(activity);
        composerBlock.setOrientation(LinearLayout.VERTICAL);
        composerBlock.addView(composer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(composerBlock, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        insets = new AiChatInsets(theme, composerBlock);
        insets.install(root);

        wireInput();
        observe();
    }

    /** 交给标签容器放进去的根视图。 */
    @NonNull
    public View view() {
        return root;
    }

    /** 悬浮标签栏占据的底部高度；输入区要让开它，不然会被盖住。 */
    public void setBottomInset(int px) {
        insets.setTabsInset(px);
    }

    public void destroy() {
        viewModel.uiState().removeObserver(stateObserver);
        dismissApprovalDialog();
        components.close();
    }

    // ---- 装配 ----

    private void wireInput() {
        composer.setDraft(viewModel.draft());
        composer.setListener(new AiComposerView.Listener() {
            @Override
            public void onSend(@NonNull String text) {
                content.jumpToEnd();
                viewModel.send(text);
            }

            @Override
            public void onStop() {
                viewModel.stop();
            }

            @Override
            public void onDraftChanged(@NonNull String draft) {
                viewModel.setDraft(draft);
            }
        });
    }

    private void observe() {
        viewModel.uiState().observe(activity, stateObserver);
    }

    // ---- 渲染 ----

    /**
     * 进通话页。入口是常驻的：能不能拨通由通话页自己判定，
     * 没配好语音模型时它会把失败原因和「去设置」摆出来，而不是让用户在对话页找不到入口。
     */
    private void openCall() {
        activity.startActivity(AiVoiceModelSelectActivity.intent(activity));
    }

    private void render(@NonNull AiChatUiState state) {
        boolean setupEmpty = state.welcome() == AiChatUiState.Welcome.NEEDS_PLATFORM
                || state.welcome() == AiChatUiState.Welcome.NEEDS_MODEL;
        header.setModelLabel(state.composer().modelChip());
        header.setCallVisible(!setupEmpty);
        content.render(state);
        HeightRevealAnimator.setExpanded(composerBlock, !setupEmpty,
                root.isAttachedToWindow() && root.isLaidOut());
        if (setupEmpty) {
            composer.hideKeyboard();
        }
        composer.setState(state.composer());
        composer.setDraft(state.draft());
        renderPendingApprovalIfNeeded(state);
    }

    private void renderPendingApprovalIfNeeded(@NonNull AiChatUiState state) {
        if (state.pendingApprovals().isEmpty()) {
            shownApprovalId = null;
            dismissApprovalDialog();
            return;
        }
        AgentPendingApproval approval = state.pendingApprovals().get(0);
        if (approval.approvalId().equals(shownApprovalId)) {
            return;
        }
        dismissApprovalDialog();
        shownApprovalId = approval.approvalId();
        String runId = approval.runId() != null ? approval.runId() : approval.sessionId();
        String detail = activity.getString(
                R.string.ai_approval_detail, approval.toolName(), approval.riskTier());
        approvalDialog = AiDialogs.confirmApproval(
                activity,
                activity.getString(R.string.ai_call_phase_awaiting_approval),
                detail,
                activity.getString(R.string.ai_approval_allow_once),
                activity.getString(R.string.ai_approval_deny),
                () -> {
                    approvalDialog = null;
                    viewModel.resolveApproval(
                            runId, approval.approvalId(), AgentApprovalDecision.ALLOW_ONCE, null, "user_approved");
                },
                () -> {
                    approvalDialog = null;
                    viewModel.resolveApproval(
                            runId, approval.approvalId(), AgentApprovalDecision.DENY_ONCE, null, "user_denied");
                });
    }

    private void dismissApprovalDialog() {
        if (approvalDialog != null) {
            approvalDialog.dismiss();
            approvalDialog = null;
        }
    }

    // ---- 消息操作 ----

    @Override
    public void onCopy(@NonNull String text) {
        copyToClipboard(text);
        YoToast.show(activity, activity.getString(R.string.ai_copied));
    }

    @Override
    public void onCopyCode(@NonNull String code) {
        copyToClipboard(code);
    }

    @Override
    public void onRegenerate() {
        content.jumpToEnd();
        viewModel.regenerate();
    }

    @Override
    public void onContinue() {
        content.jumpToEnd();
        viewModel.continueGeneration();
    }

    /** 删掉一条回复无法找回，旁边的图标又很容易误触，所以先确认。 */
    @Override
    public void onDelete(@NonNull String messageId) {
        AiDialogs.confirm(activity, activity.getString(R.string.ai_message_delete_title),
                activity.getString(R.string.ai_history_delete_message), activity.getString(R.string.ai_delete), true,
                () -> viewModel.deleteMessage(messageId));
    }

    @Override
    public void onToggleReasoning(@NonNull String messageId) {
        viewModel.toggleReasoning(messageId);
    }

    @Override
    public void onLink(@NonNull String url) {
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            activity.startActivity(intent);
        } catch (ActivityNotFoundException ignored) {
            // 没有能打开链接的应用，什么都不做。
        }
    }

    @Override
    public void onLongPress(@NonNull View anchor, @NonNull AiMessageUi message) {
        menus.showMessageMenu(anchor, message);
    }

    private void copyToClipboard(String text) {
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.ai_assistant_name), text));
        }
    }
}
