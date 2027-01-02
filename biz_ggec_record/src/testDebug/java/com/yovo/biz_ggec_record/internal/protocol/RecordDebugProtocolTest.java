package com.yovo.biz_ggec_record.internal.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_record.internal.protocol.debugcmd.DebugCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.debugcmd.DebugCommandParser;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordDebugModels;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

public final class RecordDebugProtocolTest {

    @Test
    public void debugCodecAndParserRoundTrip() {
        BfDecoded dumpStart = BfCodec.decode(BfCodec.encode(DebugCommandCodec.micDumpStart("/dump/1.dat", 9)));
        assertEquals(4, dumpStart.biz());
        assertEquals(0, dumpStart.cmd());
        assertEquals("{\"filename\":\"/dump/1.dat\",\"mode\":9}",
                new String(dumpStart.data, StandardCharsets.UTF_8));

        RecordDebugModels.EmmcLogState logState =
                (RecordDebugModels.EmmcLogState) DebugCommandParser.parse(5, new byte[]{1});
        assertTrue(logState.enabled());

        RecordDebugModels.BinaryPayload logBytes =
                (RecordDebugModels.BinaryPayload) DebugCommandParser.parse(7, new byte[]{0x01, 0x02});
        assertArrayEquals(new byte[]{0x01, 0x02}, logBytes.data());
    }
}
