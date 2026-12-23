package com.yovo.biz_ggec_record.internal.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_record.internal.protocol.aicmd.AiCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.aicmd.AiCommandParser;
import com.yovo.biz_ggec_record.internal.protocol.cameracmd.CameraCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.cameracmd.CameraCommandParser;
import com.yovo.biz_ggec_record.internal.protocol.customcmd.CustomCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.customcmd.CustomCommandParser;
import com.yovo.biz_ggec_record.internal.protocol.debugcmd.DebugCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.debugcmd.DebugCommandParser;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordAiModels;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordCameraModels;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordCustomModels;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordDebugModels;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordOtaModels;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordWifiModels;
import com.yovo.biz_ggec_record.internal.protocol.otacmd.OtaCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.otacmd.OtaCommandParser;
import com.yovo.biz_ggec_record.internal.protocol.wificmd.WifiCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.wificmd.WifiCommandParser;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

public class RecordBizProtocolsTest {

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void customCodecAndParserRoundTrip() {
        BfDecoded start = BfCodec.decode(BfCodec.encode(CustomCommandCodec.recordStart()));
        assertEquals(5, start.biz());
        assertEquals(0, start.cmd());

        BfDecoded getAudio = BfCodec.decode(BfCodec.encode(CustomCommandCodec.getAudio("rec_1.opus")));
        assertEquals(4, getAudio.cmd());
        assertEquals("rec_1.opus", new String(getAudio.data, StandardCharsets.UTF_8));

        RecordCustomModels.AudioFile stopped = (RecordCustomModels.AudioFile) CustomCommandParser.parse(1,
                utf8("{\"filename\":\"a.wav\",\"size\":\"123\",\"duration\":12.5,\"url\":\"/audio/a.wav\"}"));
        assertEquals("a.wav", stopped.filename());
        assertEquals(12.5, stopped.duration(), 0.001);

        RecordCustomModels.RecordStatus status = (RecordCustomModels.RecordStatus) CustomCommandParser.parse(2,
                utf8("{\"status\":1,\"duration\":45.0,\"filename\":\"record_1.wav\"}"));
        assertEquals(1, status.status());
        assertEquals("record_1.wav", status.filename());

        RecordCustomModels.Count count = (RecordCustomModels.Count) CustomCommandParser.parse(11,
                new byte[]{0x00, 0x00, 0x00, 0x07});
        assertEquals(7L, count.count());
    }

    @Test
    public void aiCodecAndParserRoundTrip() {
        BfDecoded openAck = BfCodec.decode(BfCodec.encode(AiCommandCodec.aiSessionOpenAck(0x07, 0x12, 0x12)));
        assertEquals(7, openAck.biz());
        assertEquals(0, openAck.cmd());
        assertEquals(BfFlags.CMD_TYPE_ACK, openAck.cmdType);
        assertEquals(0x07, openAck.sid);

        BfDecoded openNck = BfCodec.decode(BfCodec.encode(
                AiCommandCodec.aiSessionOpenNck(0x08, 0x12, 0x12, RecordErrorCode.ERR_BUSY)));
        assertTrue(openNck.nck);
        assertEquals(RecordErrorCode.ERR_BUSY, openNck.errorCode);
        assertEquals(0x08, openNck.sid);

        RecordAiModels.SessionOpenReq openReq = (RecordAiModels.SessionOpenReq) AiCommandParser.parse(
                0, utf8("{\"session_id\":42,\"av_type\":1}"));
        assertEquals(42, openReq.sessionId());
        assertEquals(1, openReq.avType());

        BfDecoded stopAck = BfCodec.decode(BfCodec.encode(AiCommandCodec.aiSessionStopAck(0x09, 0x12, 0x12)));
        assertEquals(1, stopAck.cmd());
        assertEquals(BfFlags.CMD_TYPE_ACK, stopAck.cmdType);

        RecordAiModels.SessionStopReq stopReq = (RecordAiModels.SessionStopReq) AiCommandParser.parse(
                1, utf8("{\"session_id\":42,\"reason\":2}"));
        assertEquals(42, stopReq.sessionId());
        assertEquals(2, stopReq.reason());

        BfDecoded net = BfCodec.decode(BfCodec.encode(AiCommandCodec.network(true)));
        assertEquals(7, net.biz());
        assertEquals(2, net.cmd());
        assertEquals(BfFlags.CMD_TYPE_IND, net.cmdType);
        assertEquals(0x31, net.flag); // spec §3.8.4: flag = 0x31

        RecordAiModels.NetworkState netState = (RecordAiModels.NetworkState) AiCommandParser.parse(2, new byte[]{1});
        assertTrue(netState.online());

        BfDecoded statusGet = BfCodec.decode(BfCodec.encode(AiCommandCodec.aiSessionStatusGet()));
        assertEquals(3, statusGet.cmd());
        assertEquals(BfFlags.CMD_TYPE_REQ, statusGet.cmdType);
        RecordAiModels.SessionStatus sessionStatus =
                (RecordAiModels.SessionStatus) AiCommandParser.parse(3, new byte[]{1});
        assertEquals(1, sessionStatus.status());

        BfDecoded enableSet = BfCodec.decode(BfCodec.encode(AiCommandCodec.aiEnableSet(false)));
        assertEquals(BfFlags.REQ_TYPE_SETTER, enableSet.reqType);
        RecordAiModels.AiEnabled aiEnabled = (RecordAiModels.AiEnabled) AiCommandParser.parse(4, new byte[]{0});
        assertFalse(aiEnabled.enabled());

        BfDecoded endReq = BfCodec.decode(BfCodec.encode(AiCommandCodec.aiSessionEnd()));
        assertEquals(5, endReq.cmd());
        assertEquals(BfFlags.CMD_TYPE_REQ, endReq.cmdType);
    }

    @Test
    public void cameraCodecAndParserRoundTrip() {
        BfDecoded videoParams = BfCodec.decode(BfCodec.encode(CameraCommandCodec.videoParamsSet(1200)));
        assertEquals(6, videoParams.biz());
        assertEquals(1, videoParams.cmd());
        assertEquals("{\"duration\":1200}", new String(videoParams.data, StandardCharsets.UTF_8));

        RecordCameraModels.VideoParams parsedVp = (RecordCameraModels.VideoParams) CameraCommandParser.parse(1,
                utf8("{\"duration\":300}"));
        assertEquals(300, parsedVp.duration());

        RecordCameraModels.SnapParams sp = (RecordCameraModels.SnapParams) CameraCommandParser.parse(0,
                utf8("{\"width\":1920,\"height\":1080,\"live_photo\":1,\"hdr\":0}"));
        assertEquals(1920, sp.width());
        assertEquals(1, sp.livePhoto());

        BfDecoded avSet = BfCodec.decode(BfCodec.encode(CameraCommandCodec.avParamsSet(32, 0.5)));
        assertEquals(11, avSet.cmd());
        assertEquals("{\"audio_rate\":32,\"video_fps\":0.5}", new String(avSet.data, StandardCharsets.UTF_8));

        RecordCameraModels.AvParams avParams = (RecordCameraModels.AvParams) CameraCommandParser.parse(11,
                utf8("{\"audio_rate\":64,\"video_fps\":1.0}"));
        assertEquals(64, avParams.audioRate());
        assertEquals(1.0, avParams.videoFps(), 0.001);

        BfDecoded avStart = BfCodec.decode(BfCodec.encode(CameraCommandCodec.avStart()));
        assertEquals(12, avStart.cmd());

        RecordCameraModels.AvStatus avStatus = (RecordCameraModels.AvStatus) CameraCommandParser.parse(13,
                utf8("{\"status\":2,\"av_type\":0,\"duration\":18}"));
        assertEquals(2, avStatus.status());
        assertEquals(0, avStatus.avType());
        assertEquals(18, avStatus.duration());
    }

    @Test
    public void wifiCodecAndParserRoundTrip() {
        BfDecoded statusReq = BfCodec.decode(BfCodec.encode(WifiCommandCodec.status()));
        assertEquals(3, statusReq.biz());
        assertEquals(0, statusReq.cmd());

        BfDecoded startSta = BfCodec.decode(BfCodec.encode(
                WifiCommandCodec.startSta("Home\"Net", "p\\ass")));
        assertEquals(3, startSta.biz());
        assertEquals(1, startSta.cmd());
        assertEquals(BfFlags.DATA_TYPE_JSON, startSta.dataType);
        assertEquals("{\"ssid\":\"Home\\\"Net\",\"passwd\":\"p\\\\ass\"}",
                new String(startSta.data, StandardCharsets.UTF_8));

        RecordWifiModels.WifiStatus status = (RecordWifiModels.WifiStatus) WifiCommandParser.parse(0,
                utf8("{\"mode\":\"sta\",\"status\":\"connected\",\"cause\":\"\",\"httpd\":\"off\","
                        + "\"ssid\":\"Office\",\"passwd\":\"secret\",\"ip\":\"192.168.1.8\"}"));
        assertEquals("sta", status.mode());
        assertEquals("connected", status.status());
        assertEquals("Office", status.ssid());
        assertEquals("192.168.1.8", status.ip());

        RecordWifiModels.WifiStartAck ack = (RecordWifiModels.WifiStartAck) WifiCommandParser.parse(1,
                utf8("{\"mac\":\"AA:BB:CC:DD:EE:FF\",\"ssid\":\"Office\",\"passwd\":\"secret\"}"));
        assertEquals("AA:BB:CC:DD:EE:FF", ack.mac());
        assertEquals("Office", ack.ssid());
    }

    @Test
    public void debugCodecAndParserRoundTrip() {
        BfDecoded dumpStart = BfCodec.decode(BfCodec.encode(DebugCommandCodec.micDumpStart("/dump/1.dat", 9)));
        assertEquals(4, dumpStart.biz());
        assertEquals(0, dumpStart.cmd());
        assertEquals("{\"filename\":\"/dump/1.dat\",\"mode\":9}",
                new String(dumpStart.data, StandardCharsets.UTF_8));

        RecordDebugModels.EmmcLogState logState = (RecordDebugModels.EmmcLogState) DebugCommandParser.parse(5, new byte[]{1});
        assertTrue(logState.enabled());

        RecordDebugModels.BinaryPayload logBytes = (RecordDebugModels.BinaryPayload) DebugCommandParser.parse(7,
                new byte[]{0x01, 0x02});
        assertArrayEquals(new byte[]{0x01, 0x02}, logBytes.data());
    }

    @Test
    public void otaCodecAndParserRoundTrip() {
        BfDecoded fileStop = BfCodec.decode(BfCodec.encode(OtaCommandCodec.fileStop(0x12345678L)));
        assertEquals(2, fileStop.biz());
        assertEquals(5, fileStop.cmd());
        assertEquals(BfFlags.DATA_TYPE_U32, fileStop.dataType);
        assertArrayEquals(new byte[]{0x12, 0x34, 0x56, 0x78}, fileStop.data);

        RecordOtaModels.IspStatus isp = (RecordOtaModels.IspStatus) OtaCommandParser.parse(6,
                utf8("{\"file\":\"bsp.bin\",\"progress\":55}"));
        assertEquals("bsp.bin", isp.file());
        assertEquals(55, isp.progress());

        RecordOtaModels.BesStatus besErr = (RecordOtaModels.BesStatus) OtaCommandParser.parse(7,
                new byte[]{(byte) 0xFF});
        assertEquals(-1, besErr.status());
    }
}
