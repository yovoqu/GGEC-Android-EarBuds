package com.yovo.biz_ggec_hs.internal.dual;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_hs.api.HsControl;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 双连接领域状态唯一内存真源（线程安全）。
 *
 * <p>协议层的双连接开关、优先设备与已配对设备列表可能来自多条不同指令（如
 * {@code GetDualConnectionPage} 与 {@code GetPairedDevices}）或设备主动上报，
 * 且到达顺序不保证固定。本类负责增量合并所有子事实，对外始终输出完整、不可变的
 * {@link HsControl.Dual} 快照，杜绝上层做事件竞态拼装。</p>
 */
public final class HsDualConnectionStore {

    private boolean hasData;
    private boolean dualEnabled;
    private String priorityAddress = "";
    private List<HsControl.Paired> devices = List.of();

    @NonNull
    public synchronized Optional<HsControl.Dual> current() {
        if (!hasData) {
            return Optional.empty();
        }
        return Optional.of(snapshotLocked());
    }

    /** 合并完整双连接页回报（包含开关、优先设备地址，以及可能附带的设备列表）。 */
    @NonNull
    public synchronized HsControl.Dual applyPage(@NonNull HsControl.Dual page) {
        Objects.requireNonNull(page, "page");
        hasData = true;
        dualEnabled = page.dualEnabled();
        String reportedPriority = page.priorityAddress() == null ? "" : page.priorityAddress();
        if (!reportedPriority.isEmpty() || priorityAddress.isEmpty()) {
            priorityAddress = reportedPriority;
        }
        List<HsControl.Paired> incoming = page.devices();
        if (incoming != null && (!incoming.isEmpty() || devices.isEmpty())) {
            devices = normalizePriorityFlags(incoming, priorityAddress);
            if (priorityAddress.isEmpty()) {
                priorityAddress = inferPriorityAddress(devices);
            }
        } else if (!devices.isEmpty()) {
            devices = normalizePriorityFlags(devices, priorityAddress);
        }
        return snapshotLocked();
    }

    /** 合并已配对设备列表回报；无论页面包是否已到达，均保留完整列表而不丢弃。 */
    @NonNull
    public synchronized HsControl.Dual applyPairedDevices(@NonNull List<HsControl.Paired> incoming) {
        Objects.requireNonNull(incoming, "incoming");
        hasData = true;
        String inferredPriority = inferPriorityAddress(incoming);
        if (!inferredPriority.isEmpty()) {
            priorityAddress = inferredPriority;
        }
        devices = normalizePriorityFlags(incoming, priorityAddress);
        return snapshotLocked();
    }

    /** 记录双连接开关写入成功后的最新开关值。 */
    @NonNull
    public synchronized HsControl.Dual applyEnabled(boolean enabled) {
        hasData = true;
        dualEnabled = enabled;
        return snapshotLocked();
    }

    /** 断连或切换目标设备时清空会话内状态。 */
    public synchronized void clear() {
        hasData = false;
        dualEnabled = false;
        priorityAddress = "";
        devices = List.of();
    }

    @NonNull
    private HsControl.Dual snapshotLocked() {
        return new HsControl.Dual(dualEnabled, priorityAddress, devices);
    }

    @NonNull
    private static String inferPriorityAddress(@NonNull List<HsControl.Paired> list) {
        for (HsControl.Paired paired : list) {
            if (paired.priority() && paired.address() != null && !paired.address().isEmpty()) {
                return paired.address();
            }
        }
        return "";
    }

    @NonNull
    private static List<HsControl.Paired> normalizePriorityFlags(
            @NonNull List<HsControl.Paired> list,
            @Nullable String priorityAddr) {
        if (list.isEmpty()) {
            return List.of();
        }
        if (priorityAddr == null || priorityAddr.isEmpty()) {
            return List.copyOf(list);
        }
        List<HsControl.Paired> normalized = new ArrayList<>(list.size());
        for (HsControl.Paired item : list) {
            boolean isPriority = priorityAddr.equalsIgnoreCase(item.address());
            if (item.priority() == isPriority) {
                normalized.add(item);
            } else {
                normalized.add(new HsControl.Paired(
                        item.name(), item.address(), item.type(),
                        item.connected(), item.business(), item.currentDevice(), isPriority));
            }
        }
        return List.copyOf(normalized);
    }
}
