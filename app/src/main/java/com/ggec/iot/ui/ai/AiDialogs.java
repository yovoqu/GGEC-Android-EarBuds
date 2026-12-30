package com.ggec.iot.ui.ai;

import android.content.Context;

import androidx.annotation.NonNull;

import com.ggec.iot.R;
import com.yohu.youi.api.feedback.YoDialog;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AI 页面用到的确认对话框。
 */
public final class AiDialogs {

    private AiDialogs() {
    }

    public static void confirm(@NonNull Context context, @NonNull CharSequence title, @NonNull CharSequence message,
                               @NonNull CharSequence positive, boolean destructive, @NonNull Runnable onConfirm) {
        YoDialog.Action ok = YoDialog.Action.positive(positive, onConfirm);
        YoDialog.create(context)
                .setTitle(title)
                .setMessage(message)
                .setActions(
                        YoDialog.Action.negative(context.getString(R.string.ai_cancel), null),
                        destructive ? ok.alert() : ok)
                .show();
    }

    /**
     * HITL 人工审批对话框：确保确认、拒绝、返回键或意外关闭都确定性裁决一次，绝不悬空挂起 Run。
     */
    @NonNull
    public static YoDialog confirmApproval(
            @NonNull Context context,
            @NonNull CharSequence title,
            @NonNull CharSequence message,
            @NonNull CharSequence positive,
            @NonNull CharSequence negative,
            @NonNull Runnable onConfirm,
            @NonNull Runnable onDeny) {
        AtomicBoolean resolved = new AtomicBoolean(false);
        Runnable approveOnce = () -> {
            if (resolved.compareAndSet(false, true)) {
                onConfirm.run();
            }
        };
        Runnable denyOnce = () -> {
            if (resolved.compareAndSet(false, true)) {
                onDeny.run();
            }
        };
        YoDialog dialog = YoDialog.create(context)
                .setTitle(title)
                .setMessage(message)
                .setCancelableOnTouchOutside(false)
                .setActions(
                        YoDialog.Action.negative(negative, denyOnce),
                        YoDialog.Action.positive(positive, approveOnce))
                .setOnDismissListener(denyOnce::run)
                .build();
        dialog.show();
        return dialog;
    }
}
