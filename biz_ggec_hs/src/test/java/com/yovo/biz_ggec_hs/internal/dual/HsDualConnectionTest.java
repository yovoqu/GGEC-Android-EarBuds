package com.yovo.biz_ggec_hs.internal.dual;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_hs.api.HsControl;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class HsDualConnectionTest {

    private static HsControl.Paired paired(String name, String addr, boolean connected, boolean priority) {
        return new HsControl.Paired(name, addr, HsControl.Paired.Kind.PHONE, connected,
                HsControl.Paired.Activity.IDLE, false, priority);
    }

    @Test
    public void storeMergesOutOfOrderPairedListThenPageWithoutDroppingDevices() {
        HsDualConnectionStore store = new HsDualConnectionStore();
        assertEquals(Optional.empty(), store.current());

        // 列表先于页面包到达：不丢弃列表，且推断出优先设备地址。
        HsControl.Dual afterList = store.applyPairedDevices(List.of(
                paired("Phone A", "AA:AA", true, false),
                paired("MacBook", "BB:BB", false, true)));
        assertEquals(2, afterList.devices().size());
        assertEquals("BB:BB", afterList.priorityAddress());

        // 页面包后到达（仅带开关与优先设备，设备列表为空）：保留既有设备列表，补齐开关并归一化优先标记。
        HsControl.Dual afterPage = store.applyPage(new HsControl.Dual(true, "AA:AA", List.of()));
        assertTrue(afterPage.dualEnabled());
        assertEquals("AA:AA", afterPage.priorityAddress());
        assertEquals(2, afterPage.devices().size());
        assertTrue(afterPage.devices().get(0).priority());
        assertFalse(afterPage.devices().get(1).priority());

        // 开关写入成功后即时更新。
        HsControl.Dual afterDisable = store.applyEnabled(false);
        assertFalse(afterDisable.dualEnabled());
        assertEquals(2, afterDisable.devices().size());

        store.clear();
        assertEquals(Optional.empty(), store.current());
    }

    @Test
    public void controllerRefreshesAfterSuccessfulDeviceMutation() {
        HsDualConnectionStore store = new HsDualConnectionStore();
        List<HsControl.Action> actions = new ArrayList<>();
        HsDualConnectionController controller = new HsDualConnectionController(
                store,
                new HsDualConnectionController.Host() {
                    @Override
                    public void writeDualEnabled(boolean enabled, HsControl.Callback callback) {
                        callback.onResult(new HsControl.Outcome.Ok<>(null));
                    }

                    @Override
                    public void performDualAction(HsControl.Action action, HsControl.Callback callback) {
                        actions.add(action);
                        callback.onResult(new HsControl.Outcome.Ok<>(null));
                    }
                });

        List<HsControl.Outcome<Void>> results = new ArrayList<>();
        controller.connectDevice("AA:AA", results::add);

        assertEquals(1, results.size());
        assertTrue(results.get(0) instanceof HsControl.Outcome.Ok<?>);
        assertEquals(2, actions.size());
        assertTrue(actions.get(0) instanceof HsControl.Action.ConnectPairedDevice);
        assertTrue(actions.get(1) instanceof HsControl.Action.ReadPairedDevices);
    }
}
