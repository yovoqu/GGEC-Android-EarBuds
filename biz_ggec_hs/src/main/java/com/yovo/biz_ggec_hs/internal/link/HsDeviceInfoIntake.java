package com.yovo.biz_ggec_hs.internal.link;

import com.yovo.biz_ggec_hs.internal.center.protocol.Command;
import com.yovo.biz_ggec_hs.internal.center.protocol.devicecmd.EarColorCommand;
import com.yovo.biz_ggec_hs.internal.interact.HsCapabilityRouter;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 设备基础信息拉取计划：由上层在连接就绪后通过 {@code fetchDeviceInfo} 显式触发。
 *
 * <p>首页查什么由 {@link HsCapabilityRouter#sessionBootstrapQueries(String)} 决定
 * （HS01 全局状态，HS02 两帧首页，两者都带 LDAC），并附带耳机颜色查询。
 * 连接 READY 本身不再静默自动下发业务查询，只保持被动接收设备主动上报。</p>
 */
public final class HsDeviceInfoIntake implements HsSessionIntake {

    private final HsCapabilityRouter router;

    public HsDeviceInfoIntake(HsCapabilityRouter router) {
        this.router = Objects.requireNonNull(router, "router");
    }

    @Override
    public List<Command> readyQueries(String modelId) {
        List<Command> base = router.sessionBootstrapQueries(modelId);
        if (base.isEmpty()) {
            return List.of();
        }
        List<Command> all = new ArrayList<>(base.size() + 1);
        all.addAll(base);
        all.add(new EarColorCommand(EarColorCommand.QueryOrigin.AUTO));
        return List.copyOf(all);
    }

    @Override
    public boolean acceptDeviceReports() {
        return true;
    }

    @Override
    public boolean probeEarColorOnReady() {
        return false;
    }
}
