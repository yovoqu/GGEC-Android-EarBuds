package com.ggec.iot.ui.device.scan;

import android.view.View;
import android.view.ViewPropertyAnimator;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SimpleItemAnimator;

import java.util.ArrayList;
import java.util.List;

/**
 * 扫描卡片的出现、换位和离开。
 *
 * <p>RSSI 文本变化不走这里：{@link SimpleItemAnimator#setSupportsChangeAnimations(boolean)}
 * 关闭后，DiffUtil 的内容载荷只重绑副标题。时长和曲线全部来自 {@link ScanListMotion}。</p>
 */
public final class ScanCardAnimator extends SimpleItemAnimator {

    private final float appearOffsetPx;
    private final List<RecyclerView.ViewHolder> pendingRemoves = new ArrayList<>();
    private final List<Move> pendingMoves = new ArrayList<>();
    private final List<Add> pendingAdds = new ArrayList<>();
    private final List<RecyclerView.ViewHolder> runningRemoves = new ArrayList<>();
    private final List<RecyclerView.ViewHolder> runningMoves = new ArrayList<>();
    private final List<Add> runningAdds = new ArrayList<>();

    public ScanCardAnimator(float appearOffsetPx) {
        this.appearOffsetPx = appearOffsetPx;
        setSupportsChangeAnimations(false);
        setAddDuration(ScanListMotion.APPEAR_MS);
        setMoveDuration(ScanListMotion.MOVE_MS);
        setRemoveDuration(ScanListMotion.REMOVE_MS);
    }

    @Override
    public boolean animateRemove(@NonNull RecyclerView.ViewHolder holder) {
        cancel(holder.itemView);
        pendingRemoves.add(holder);
        return true;
    }

    @Override
    public boolean animateAdd(@NonNull RecyclerView.ViewHolder holder) {
        cancel(holder.itemView);
        float targetAlpha = holder.itemView.getAlpha();
        holder.itemView.setAlpha(0f);
        holder.itemView.setTranslationY(appearOffsetPx);
        pendingAdds.add(new Add(holder, targetAlpha));
        return true;
    }

    @Override
    public boolean animateMove(@NonNull RecyclerView.ViewHolder holder,
                                int fromX, int fromY, int toX, int toY) {
        View view = holder.itemView;
        int startX = fromX + Math.round(view.getTranslationX());
        int startY = fromY + Math.round(view.getTranslationY());
        cancel(view);
        int deltaX = toX - startX;
        int deltaY = toY - startY;
        if (deltaX == 0 && deltaY == 0) {
            dispatchMoveFinished(holder);
            return false;
        }
        if (deltaX != 0) {
            view.setTranslationX(-deltaX);
        }
        if (deltaY != 0) {
            view.setTranslationY(-deltaY);
        }
        pendingMoves.add(new Move(holder, deltaX, deltaY));
        return true;
    }

    @Override
    public boolean animateChange(@NonNull RecyclerView.ViewHolder oldHolder,
                                  @NonNull RecyclerView.ViewHolder newHolder,
                                  int fromLeft, int fromTop, int toLeft, int toTop) {
        return false;
    }

    @Override
    public void runPendingAnimations() {
        List<RecyclerView.ViewHolder> removes = new ArrayList<>(pendingRemoves);
        List<Move> moves = new ArrayList<>(pendingMoves);
        List<Add> adds = new ArrayList<>(pendingAdds);
        pendingRemoves.clear();
        pendingMoves.clear();
        pendingAdds.clear();
        for (RecyclerView.ViewHolder holder : removes) {
            runRemove(holder);
        }
        for (Move move : moves) {
            runMove(move);
        }
        for (Add add : adds) {
            runAdd(add);
        }
    }

    @Override
    public void endAnimation(@NonNull RecyclerView.ViewHolder holder) {
        cancel(holder.itemView);
        if (pendingRemoves.remove(holder)) {
            reset(holder.itemView);
            dispatchRemoveFinished(holder);
        }
        pendingAdds.removeIf(add -> {
            if (add.holder != holder) {
                return false;
            }
            add.holder.itemView.setAlpha(add.targetAlpha);
            resetTranslation(add.holder.itemView);
            dispatchAddFinished(holder);
            return true;
        });
        pendingMoves.removeIf(move -> {
            if (move.holder != holder) {
                return false;
            }
            resetTranslation(holder.itemView);
            dispatchMoveFinished(holder);
            return true;
        });
        finishRunning(runningRemoves, holder, true);
        finishRunning(runningMoves, holder, false);
        runningAdds.removeIf(add -> {
            if (add.holder != holder) {
                return false;
            }
            add.holder.itemView.setAlpha(add.targetAlpha);
            resetTranslation(add.holder.itemView);
            dispatchAddFinished(holder);
            return true;
        });
        dispatchFinishedWhenDone();
    }

    @Override
    public void endAnimations() {
        for (int index = pendingRemoves.size() - 1; index >= 0; index--) {
            endAnimation(pendingRemoves.get(index));
        }
        for (int index = pendingAdds.size() - 1; index >= 0; index--) {
            endAnimation(pendingAdds.get(index).holder);
        }
        for (int index = pendingMoves.size() - 1; index >= 0; index--) {
            endAnimation(pendingMoves.get(index).holder);
        }
        cancelRunning(runningRemoves);
        cancelRunning(runningMoves);
        for (int index = runningAdds.size() - 1; index >= 0; index--) {
            endAnimation(runningAdds.get(index).holder);
        }
        dispatchFinishedWhenDone();
    }

    @Override
    public boolean isRunning() {
        return !pendingRemoves.isEmpty()
                || !pendingMoves.isEmpty()
                || !pendingAdds.isEmpty()
                || !runningRemoves.isEmpty()
                || !runningMoves.isEmpty()
                || !runningAdds.isEmpty();
    }

    private void runRemove(RecyclerView.ViewHolder holder) {
        runningRemoves.add(holder);
        dispatchRemoveStarting(holder);
        holder.itemView.animate()
                .alpha(0f)
                .setDuration(getRemoveDuration())
                .setInterpolator(ScanListMotion.EXIT)
                .withEndAction(() -> {
                    if (!runningRemoves.remove(holder)) {
                        return;
                    }
                    reset(holder.itemView);
                    dispatchRemoveFinished(holder);
                    dispatchFinishedWhenDone();
                })
                .start();
    }

    private void runAdd(Add add) {
        RecyclerView.ViewHolder holder = add.holder;
        runningAdds.add(add);
        dispatchAddStarting(holder);
        holder.itemView.animate()
                .alpha(add.targetAlpha)
                .translationY(0f)
                .setDuration(getAddDuration())
                .setInterpolator(ScanListMotion.APPEAR)
                .withEndAction(() -> {
                    if (!runningAdds.remove(add)) {
                        return;
                    }
                    holder.itemView.setAlpha(add.targetAlpha);
                    resetTranslation(holder.itemView);
                    dispatchAddFinished(holder);
                    dispatchFinishedWhenDone();
                })
                .start();
    }

    private void runMove(Move move) {
        RecyclerView.ViewHolder holder = move.holder;
        runningMoves.add(holder);
        dispatchMoveStarting(holder);
        holder.itemView.animate()
                .translationX(0f)
                .translationY(0f)
                .setDuration(getMoveDuration())
                .setInterpolator(ScanListMotion.MOVE)
                .withEndAction(() -> {
                    if (!runningMoves.remove(holder)) {
                        return;
                    }
                    resetTranslation(holder.itemView);
                    dispatchMoveFinished(holder);
                    dispatchFinishedWhenDone();
                })
                .start();
    }

    private void finishRunning(List<RecyclerView.ViewHolder> running,
                                RecyclerView.ViewHolder holder,
                                boolean remove) {
        if (!running.remove(holder)) {
            return;
        }
        if (remove) {
            reset(holder.itemView);
            dispatchRemoveFinished(holder);
        } else {
            resetTranslation(holder.itemView);
            dispatchMoveFinished(holder);
        }
    }

    private void cancelRunning(List<RecyclerView.ViewHolder> running) {
        for (int index = running.size() - 1; index >= 0; index--) {
            endAnimation(running.get(index));
        }
    }

    private void dispatchFinishedWhenDone() {
        if (!isRunning()) {
            dispatchAnimationsFinished();
        }
    }

    private static void cancel(View view) {
        ViewPropertyAnimator animator = view.animate();
        animator.cancel();
    }

    private static void resetTranslation(View view) {
        view.setTranslationX(0f);
        view.setTranslationY(0f);
    }

    private static void reset(View view) {
        view.setAlpha(1f);
        view.setTranslationX(0f);
        view.setTranslationY(0f);
    }

    private record Add(RecyclerView.ViewHolder holder, float targetAlpha) {
    }

    private record Move(RecyclerView.ViewHolder holder, int deltaX, int deltaY) {
    }
}
