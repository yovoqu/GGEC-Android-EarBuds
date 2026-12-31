package com.yovo.biz_ggec_hs.internal.center.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_hs.internal.center.HsProtocolEngine;
import com.yovo.biz_ggec_hs.internal.center.protocol.dualconnectioncmd.GetDualConnectionPageCommand;
import com.yovo.biz_ggec_hs.internal.center.protocol.functioncmd.FindAlertLeftCommand;
import com.yovo.biz_ggec_hs.internal.center.protocol.functioncmd.FindAlertStopCommand;
import com.yovo.biz_ggec_hs.internal.center.protocol.musiccmd.EQModeCommand;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 引擎的命令往返：提交走链路端口，完成结果以 {@link CommandCompletion} 回到提交方。
 */
public class HsProtocolEngineTest {

    private static final String REAL_HS02_DUAL_PAGE_RESPONSE =
            "99ECBD"
                    + "010101"
                    + "020101"
                    + "030063"
                    + "02"
                    + "001CE6989FE69C9FE585ABE79A845265646D69204B34302047616D696E67"
                    + "01061721AF3D7A8C020101030101050101060101040100"
                    + "00146D6F746F726F6C6120656467652036302070726F"
                    + "01068E72CDDCA1C8020100030101050100060101040100"
                    + "1234";

    @Test
    public void eqCommandRoundTripsThroughTheLinkPort() throws Exception {
        FakeHsCommandLink link = new FakeHsCommandLink();
        HsProtocolEngine engine = new HsProtocolEngine(link);
        try {
            engine.connect("00:11:22:33:44:55");
            link.ready();

            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<CommandCompletion> result = new AtomicReference<>();
            engine.submit(new EQModeCommand(EQModeCommand.MUSIC_MODE), (command, completion) -> {
                result.set(completion);
                done.countDown();
            });
            assertTrue(link.awaitWritten("99EC830001001234"));
            link.inbound("99EC83000200001234");
            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertTrue(result.get().isSuccess());
            assertEquals(EQModeCommand.MUSIC_MODE, result.get().getResultValue());
        } finally {
            engine.release();
        }
    }

    @Test
    public void hs02DualConnectionPageThenFindAlertCommandsSucceedWithoutTimeout() throws Exception {
        FakeHsCommandLink link = new FakeHsCommandLink();
        HsProtocolEngine engine = new HsProtocolEngine(link);
        engine.applySessionIntake(true, false);
        try {
            engine.connect("74:D0:82:7E:12:A7");
            link.ready();

            CountDownLatch bdDone = new CountDownLatch(1);
            AtomicReference<CommandCompletion> bdResult = new AtomicReference<>();
            engine.submit(new GetDualConnectionPageCommand(), (command, completion) -> {
                bdResult.set(completion);
                bdDone.countDown();
            });
            assertTrue(link.awaitWritten("99ECBD0001001234"));
            link.inbound(REAL_HS02_DUAL_PAGE_RESPONSE);
            assertTrue(bdDone.await(2, TimeUnit.SECONDS));
            assertTrue(bdResult.get().isSuccess());
            ProtocolDual dual = (ProtocolDual) bdResult.get().getData();
            assertTrue(dual.dualEnabled());
            assertEquals("", dual.priorityAddress());
            assertEquals(2, dual.devices().size());
            assertEquals("星期八的Redmi K40 Gaming", dual.devices().get(0).name());
            assertEquals("motorola edge 60 pro", dual.devices().get(1).name());

            CountDownLatch leftDone = new CountDownLatch(1);
            AtomicReference<CommandCompletion> leftResult = new AtomicReference<>();
            engine.submit(new FindAlertLeftCommand(true), (command, completion) -> {
                leftResult.set(completion);
                leftDone.countDown();
            });
            assertTrue(link.awaitWritten("99EC8C000200011234"));
            link.inbound("99EC8C000200011234");
            assertTrue(leftDone.await(2, TimeUnit.SECONDS));
            assertTrue(leftResult.get().isSuccess());

            CountDownLatch stopDone = new CountDownLatch(1);
            AtomicReference<CommandCompletion> stopResult = new AtomicReference<>();
            engine.submit(new FindAlertStopCommand(), (command, completion) -> {
                stopResult.set(completion);
                stopDone.countDown();
            });
            assertTrue(link.awaitWritten("99EC8C000202001234"));
            link.inbound("99EC8C000202001234");
            assertTrue(stopDone.await(2, TimeUnit.SECONDS));
            assertTrue(stopResult.get().isSuccess());
        } finally {
            engine.release();
        }
    }

    @Test
    public void standardFrameAcceptsLengthAndTrailer() {
        assertTrue(ProtocolValues.isProtocolFrame("99EC83000200001234"));
        assertTrue(ProtocolValues.isCompleteFrame("99EC830001001234", "99EC83"));
        assertTrue(ProtocolValues.isProtocolFrame(REAL_HS02_DUAL_PAGE_RESPONSE));
    }
}
