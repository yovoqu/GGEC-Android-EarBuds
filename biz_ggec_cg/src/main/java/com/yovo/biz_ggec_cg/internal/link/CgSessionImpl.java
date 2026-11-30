package com.yovo.biz_ggec_cg.internal.link;

import com.yovo.biz_ggec_cg.api.CgAudio;
import com.yovo.biz_ggec_cg.api.CgControl;
import com.yovo.biz_ggec_cg.api.CgControl.CommandCallback;
import com.yovo.biz_ggec_cg.api.CgControl.ResultCode;
import com.yovo.biz_ggec_cg.api.CgDevice;
import com.yovo.biz_ggec_cg.api.CgDevice.Capability;
import com.yovo.biz_ggec_cg.internal.center.catalog.CgCatalogImpl;
import com.yovo.biz_ggec_cg.internal.center.catalog.CgSnapshotAssembler;
import com.yovo.biz_ggec_cg.internal.center.command.CgCommand;
import com.yovo.biz_ggec_cg.internal.center.command.CgCommandQueue;
import com.yovo.biz_ggec_cg.internal.center.interact.CgCapabilityMap;
import com.yovo.biz_ggec_cg.internal.center.port.CgClassicRadio;
import com.yovo.biz_ggec_cg.internal.center.port.CgCommandLink;
import com.yovo.biz_ggec_cg.internal.center.port.CgScheduler;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfBigDataAssembler;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfCodec;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfDecoded;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfFrame;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfStreamReassembler;
import com.yovo.biz_ggec_cg.internal.center.protocol.CgCommandTable;
import com.yovo.biz_ggec_cg.internal.center.protocol.audio.CgAudioParser;
import com.yovo.biz_ggec_cg.internal.center.protocol.basecmd.BaseCommandCodec;
import com.yovo.biz_ggec_cg.internal.center.protocol.basecmd.BaseCommandParser;
import com.yovo.biz_ggec_cg.internal.center.protocol.devcmd.DevCommandParser;
import com.yovo.biz_ggec_cg.internal.center.protocol.model.CgDevModels;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * CG01 session: owns the link, the command queue, inbound reassembly and the snapshot assembler.
 * Orchestrates connect -> ready -> version/baseline read, and capability read/write for the DEV group.
 */
public final class CgSessionImpl implements CgCommandLink.Listener {

    private final CgCommandLink link;
    private final CgClassicRadio classic;
    private final CgCatalogImpl catalog;
    private final CgCommandQueue queue;
    private final BfStreamReassembler reassembler = new BfStreamReassembler();
    private final BfBigDataAssembler bigData = new BfBigDataAssembler();
    private final CgSnapshotAssembler assembler = new CgSnapshotAssembler();
    private final List<CgControl.Listener> listeners = new CopyOnWriteArrayList<>();
    private final List<CgAudio.Listener> audioListeners = new CopyOnWriteArrayList<>();
    private final String modelId;

    private int bigBiz = -1;
    private int bigCmd = -1;

    public CgSessionImpl(CgCommandLink link, CgScheduler scheduler, CgClassicRadio classic,
                         CgCatalogImpl catalog, String modelId) {
        this.link = link;
        this.classic = classic;
        this.catalog = catalog;
        this.modelId = modelId;
        this.queue = new CgCommandQueue(data -> this.link.write(data), scheduler);
        this.link.setListener(this);
    }

    public void connect(String bleAddress, String classicAddress) {
        resetSessionBuffers();
        assembler.reset();
        assembler.connection(CgControl.State.CONNECTING);
        notifyState();
        if (classicAddress != null && !classicAddress.isEmpty()) {
            classic.open(classicAddress);
        }
        link.open(bleAddress);
    }

    public void disconnect() {
        queue.setReady(false);
        link.close();
        classic.close();
        resetSessionBuffers();
        assembler.reset();
        notifyState();
    }

    public void close() {
        queue.release();
        link.close();
        classic.close();
        resetSessionBuffers();
    }

    public boolean isReady() {
        return queue.isReady();
    }

    public String modelId() {
        return modelId;
    }

    public CgDevice.Snapshot snapshot() {
        return assembler.snapshot();
    }

    public void observe(CgControl.Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeObserver(CgControl.Listener listener) {
        listeners.remove(listener);
    }

    public void observeAudio(CgAudio.Listener listener) {
        if (listener != null && !audioListeners.contains(listener)) {
            audioListeners.add(listener);
        }
    }

    public void removeAudio(CgAudio.Listener listener) {
        audioListeners.remove(listener);
    }

    public void read(Capability capability, CommandCallback callback) {
        BfFrame frame = CgCapabilityMap.readFrame(capability);
        if (frame == null) {
            callback.onCompleted(ResultCode.UNSUPPORTED, null, "unsupported");
            return;
        }
        enqueue(frame, CgCapabilityMap.DEFAULT_TIMEOUT_MS, callback);
    }

    public void write(Capability capability, CgControl.Value value, CommandCallback callback) {
        BfFrame frame = CgCapabilityMap.writeFrame(capability, value);
        if (frame == null) {
            callback.onCompleted(ResultCode.UNSUPPORTED, null, "unsupported");
            return;
        }
        enqueue(frame, CgCapabilityMap.writeTimeout(capability), (code, data, message) -> {
            if (code == ResultCode.SUCCESS && value != null) {
                assembler.applyWrite(capability, value);
                notifySnapshot();
            }
            callback.onCompleted(code, null, message);
        });
    }

    private void enqueue(BfFrame frame, long timeoutMs, CommandCallback callback) {
        queue.enqueue(new CgCommand(frame, callback).timeoutMs(timeoutMs));
    }

    // ---- CgCommandLink.Listener ----

    @Override
    public void onReady(boolean ready) {
        queue.setReady(ready);
        if (ready) {
            assembler.connection(CgControl.State.READY);
            notifyState();
            readBaseline();
        } else {
            resetSessionBuffers();
            assembler.reset();
            notifyState();
        }
    }

    @Override
    public void onInbound(byte[] value) {
        if (bigData.isActive()) {
            byte[] full = bigData.feed(value);
            if (full != null) {
                int biz = bigBiz;
                int cmd = bigCmd;
                bigBiz = -1;
                bigCmd = -1;
                Object parsed = deliver(biz, cmd, full);
                queue.onInbound(CgCommandTable.bizCmd(biz, cmd), parsed);
            }
            return;
        }
        for (byte[] frame : reassembler.feed(value)) {
            route(BfCodec.decode(frame));
        }
    }

    @Override
    public void onLinkError(String message) {
        queue.setReady(false);
        resetSessionBuffers();
        assembler.connection(CgControl.State.FAILED);
        notifyState();
    }

    @Override
    public void onAudioStream(byte[] value) {
        byte[] opus = CgAudioParser.parseStream(value);
        if (opus != null) {
            for (CgAudio.Listener listener : audioListeners) {
                listener.onOpusPacket(opus);
            }
        }
    }

    @Override
    public void onAudioCmd(byte[] value) {
        Object parsed = CgAudioParser.parseCmd(value);
        if (parsed instanceof CgAudio.OpusConfig config) {
            for (CgAudio.Listener listener : audioListeners) {
                listener.onConfig(config);
            }
        } else if (parsed instanceof CgAudio.Event event) {
            for (CgAudio.Listener listener : audioListeners) {
                listener.onEvent(event);
            }
        }
    }

    private void route(BfDecoded decoded) {
        if (!decoded.headOk || !decoded.csOk) {
            return;
        }
        if (decoded.bigDataHeader) {
            bigBiz = decoded.biz();
            bigCmd = decoded.cmd();
            bigData.prepare(decoded.segSize, decoded.totalSize);
            return;
        }
        if (decoded.nck) {
            queue.onNck(decoded.bizCmd, decoded.errorCode);
            return;
        }
        Object parsed = deliver(decoded.biz(), decoded.cmd(), decoded.data);
        queue.onInbound(decoded.bizCmd, parsed);
    }

    private Object deliver(int biz, int cmd, byte[] data) {
        Object parsed = parse(biz, cmd, data);
        if (applyToAssembler(biz, cmd, parsed)) {
            notifySnapshot();
        }
        return parsed;
    }

    private Object parse(int biz, int cmd, byte[] data) {
        if (biz == CgCommandTable.Biz.BASE.index) {
            return BaseCommandParser.parse(cmd, data);
        }
        if (biz == CgCommandTable.Biz.DEV.index) {
            return DevCommandParser.parse(cmd, data);
        }
        return null;
    }

    private boolean applyToAssembler(int biz, int cmd, Object parsed) {
        if (biz != CgCommandTable.Biz.DEV.index) {
            return false;
        }
        if (parsed instanceof CgDevModels.Info info) {
            assembler.applyInfo(info);
            return true;
        }
        if (parsed instanceof CgDevModels.Battery battery) {
            assembler.applyBattery(battery.level());
            return true;
        }
        if (parsed instanceof CgDevModels.Charger charger) {
            assembler.applyCharger(charger.state());
            return true;
        }
        if (parsed instanceof CgDevModels.IntValue) {
            assembler.applyDevRead(cmd, parsed);
            return true;
        }
        return false;
    }

    private void readBaseline() {
        enqueue(BaseCommandCodec.version(), CgCapabilityMap.DEFAULT_TIMEOUT_MS, noop());
        read(Capability.DEVICE_INFO, noop());
        read(Capability.BATTERY, noop());
        read(Capability.CHARGER, noop());
    }

    private void resetSessionBuffers() {
        reassembler.reset();
        bigData.reset();
        bigBiz = -1;
        bigCmd = -1;
    }

    private CommandCallback noop() {
        return (code, data, message) -> {
        };
    }

    private void notifyState() {
        CgControl.State state = assembler.snapshot().connection();
        for (CgControl.Listener listener : listeners) {
            listener.onStateChanged(state);
        }
    }

    private void notifySnapshot() {
        CgDevice.Snapshot snapshot = assembler.snapshot();
        for (CgControl.Listener listener : listeners) {
            listener.onSnapshotChanged(snapshot);
        }
    }
}
