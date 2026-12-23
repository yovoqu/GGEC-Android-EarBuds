package com.yovo.biz_ggec_record.internal.protocol.model;

/** Parsed AI (biz 7) request, response & indication models per CG01 AI Pendant spec v1.04 §3.8. */
public final class RecordAiModels {

    private RecordAiModels() {
    }

    /** Device -> App REQ for CmdAiSessionOpen (cmd 0). */
    public record SessionOpenReq(int sessionId, int avType) {
    }

    /** Device -> App REQ for CmdAiSessionStop (cmd 1). */
    public record SessionStopReq(int sessionId, int reason) {
    }

    /** App -> Device IND for CmdNetwork (cmd 2). */
    public record NetworkState(boolean online) {
    }

    /** Device -> App ACK/IND for CmdAiSessionStatus (cmd 3): 0=no session, 1=in session. */
    public record SessionStatus(int status) {
    }

    /** Device -> App ACK/IND for CmdAiEnable (cmd 4). */
    public record AiEnabled(boolean enabled) {
    }
}
