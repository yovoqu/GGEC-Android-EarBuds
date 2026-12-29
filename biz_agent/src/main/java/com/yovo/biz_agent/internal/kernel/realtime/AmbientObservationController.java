package com.yovo.biz_agent.internal.kernel.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 静默陪伴观察与语义仲裁控制器（高内聚单职责协作者）：
 * <ul>
 *   <li>独占管理环境暂存转写缓冲、按 {@code itemId} 并发在途仲裁任务、待清理远端条目与有界 LRU 本地抑制集（封顶 256，消除长会话内存泄漏）；</li>
 *   <li>显式追踪 {@link AmbientPhase}（{@code OBSERVING / ARBITRATING / PROMOTED}）与单次主动发言配额扣减标记，彻底消灭散落的布尔重置点。</li>
 * </ul>
 */
final class AmbientObservationController {

    private static final int MAX_SUPPRESSED_ITEM_IDS = 256;

    enum AmbientPhase {
        OBSERVING,
        ARBITRATING,
        PROMOTED
    }

    private final StringBuilder stagingBuffer = new StringBuilder();
    private final Map<String, AgentSubscription> activeArbitrations = new LinkedHashMap<>();
    private final Set<String> pendingServerItemIds = new LinkedHashSet<>();
    private final LinkedHashMap<String, Boolean> suppressedItemIds = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > MAX_SUPPRESSED_ITEM_IDS;
        }
    };

    private boolean promotedForTurn;
    private boolean proactiveBudgetDebitedForTurn;

    @NonNull
    AmbientPhase phase() {
        if (promotedForTurn) {
            return AmbientPhase.PROMOTED;
        }
        return activeArbitrations.isEmpty() ? AmbientPhase.OBSERVING : AmbientPhase.ARBITRATING;
    }

    boolean isPromotedForTurn() {
        return promotedForTurn;
    }

    boolean hasActiveArbitrations() {
        return !activeArbitrations.isEmpty();
    }

    @NonNull
    StringBuilder stagingBuffer() {
        return stagingBuffer;
    }

    void trackPendingServerItem(@Nullable String itemId) {
        if (itemId != null && !itemId.isBlank()) {
            pendingServerItemIds.add(itemId);
        }
    }

    void removePendingServerItem(@Nullable String itemId) {
        if (itemId != null && !itemId.isBlank()) {
            pendingServerItemIds.remove(itemId);
        }
    }

    void markSuppressedLocally(@NonNull String itemId) {
        if (!itemId.isBlank()) {
            suppressedItemIds.put(itemId, Boolean.TRUE);
        }
    }

    boolean isSuppressedLocally(@Nullable String itemId) {
        return itemId != null && suppressedItemIds.containsKey(itemId);
    }

    @NonNull
    List<String> drainPendingItemsExcept(@Nullable String keepItemId) {
        if (pendingServerItemIds.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String id : pendingServerItemIds) {
            if (keepItemId == null || !keepItemId.equals(id)) {
                out.add(id);
            }
        }
        for (String id : out) {
            pendingServerItemIds.remove(id);
        }
        return out;
    }

    void registerArbitration(@NonNull String key, @NonNull AgentSubscription subscription) {
        cancelArbitration(key);
        activeArbitrations.put(key, subscription);
    }

    void removeArbitration(@NonNull String key) {
        activeArbitrations.remove(key);
    }

    void cancelArbitration(@NonNull String key) {
        AgentSubscription sub = activeArbitrations.remove(key);
        if (sub != null) {
            sub.cancel();
        }
    }

    void cancelAllArbitrations() {
        if (activeArbitrations.isEmpty()) {
            return;
        }
        List<AgentSubscription> subs = new ArrayList<>(activeArbitrations.values());
        activeArbitrations.clear();
        for (AgentSubscription sub : subs) {
            sub.cancel();
        }
    }

    void markPromoted(boolean debitProactiveBudget) {
        this.promotedForTurn = true;
        if (debitProactiveBudget) {
            this.proactiveBudgetDebitedForTurn = true;
        }
    }

    /** 同一回合内至多扣减一次主动发言配额。 */
    boolean tryDebitProactiveBudgetForTurn() {
        if (proactiveBudgetDebitedForTurn) {
            return false;
        }
        proactiveBudgetDebitedForTurn = true;
        return true;
    }

    void settleTurn() {
        this.promotedForTurn = false;
        this.proactiveBudgetDebitedForTurn = false;
    }

    void resetForNewTurn() {
        cancelAllArbitrations();
        this.promotedForTurn = false;
        this.proactiveBudgetDebitedForTurn = false;
        stagingBuffer.setLength(0);
        pendingServerItemIds.clear();
    }

    void resetAll() {
        resetForNewTurn();
        suppressedItemIds.clear();
    }
}
