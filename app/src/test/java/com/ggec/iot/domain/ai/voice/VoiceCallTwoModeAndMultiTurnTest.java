package com.ggec.iot.domain.ai.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public final class VoiceCallTwoModeAndMultiTurnTest {

    @Test
    public void switchingDuplexMidCallEmitsSyncRemoteTurnDetection() {
        VoiceCallReducer.Model model = VoiceCallReducer.Model.initial(VoiceDuplex.HALF_DUPLEX);
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.Start(), 10L).model();
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.Opened(24_000, false), 20L).model();

        VoiceCallReducer.Transition toFull = VoiceCallReducer.reduce(
                model, new VoiceCallEvent.SetDuplex(VoiceDuplex.FULL_DUPLEX), 30L);
        assertTrue(toFull.effects().contains(
                new VoiceCallEffect.SyncRemoteTurnDetection(true, false)));

        VoiceCallReducer.Transition backToHalf = VoiceCallReducer.reduce(
                toFull.model(), new VoiceCallEvent.SetDuplex(VoiceDuplex.HALF_DUPLEX), 40L);
        assertTrue(backToHalf.effects().contains(
                new VoiceCallEffect.SyncRemoteTurnDetection(false, false)));
    }

    @Test
    public void cancelledResponseDropsStaleInFlightAudioAndTextFrames() {
        VoiceCallReducer.Model model = VoiceCallReducer.Model.initial(VoiceDuplex.FULL_DUPLEX);
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.Start(), 10L).model();
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.Opened(24_000, false), 20L).model();
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.ResponseCreated("resp_1"), 30L).model();
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.AssistantText("第一轮", "resp_1"), 40L).model();

        // User interrupts response 1
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.Interrupt(), 50L).model();
        assertEquals(VoiceCallState.LISTENING, model.state());

        // Stale in-flight frames from resp_1 must be dropped completely
        VoiceCallReducer.Transition staleText = VoiceCallReducer.reduce(
                model, new VoiceCallEvent.AssistantText("残余尾巴", "resp_1"), 60L);
        assertTrue(staleText.effects().isEmpty());
        assertEquals("第一轮", staleText.model().turns().get(0).text());

        VoiceCallReducer.Transition staleAudio = VoiceCallReducer.reduce(
                staleText.model(),
                new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, "item_1", 0, true, "resp_1"),
                70L);
        assertTrue(staleAudio.effects().isEmpty());
        assertEquals(VoiceCallState.LISTENING, staleAudio.model().state());

        // New response resp_2 proceeds normally
        model = VoiceCallReducer.reduce(staleAudio.model(), new VoiceCallEvent.ResponseCreated("resp_2"), 80L).model();
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.AssistantText("第二轮", "resp_2"), 90L).model();
        assertEquals(2, model.turns().size());
        assertEquals("第二轮", model.turns().get(1).text());
    }

    @Test
    public void inputCommittedPreservesMultiTurnUserTranscriptOrdering() {
        VoiceCallReducer.Model model = VoiceCallReducer.Model.initial(VoiceDuplex.FULL_DUPLEX);
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.Start(), 10L).model();
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.Opened(24_000, false), 20L).model();

        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.InputCommitted("u1"), 30L).model();
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.AssistantText("答1", "r1"), 40L).model();
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.ResponseDone("r1"), 50L).model();
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.InputCommitted("u2"), 60L).model();

        // Late transcripts arrive out of order: u2 first, u1 second
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.UserTranscript("问2", "u2"), 70L).model();
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.UserTranscript("问1", "u1"), 80L).model();

        List<AiVoiceSnapshot.Turn> turns = model.turns();
        assertEquals(3, turns.size());
        assertEquals("u1", turns.get(0).id());
        assertEquals("问1", turns.get(0).text());
        assertFalse(turns.get(1).user());
        assertEquals("答1", turns.get(1).text());
        assertEquals("u2", turns.get(2).id());
        assertEquals("问2", turns.get(2).text());
    }

    @Test
    public void commitTurnAndSendTextWorkInNonLiveSessions() {
        VoiceCallReducer.Model model = VoiceCallReducer.Model.initial(VoiceDuplex.HALF_DUPLEX);
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.Start(), 10L).model();
        model = VoiceCallReducer.reduce(model, new VoiceCallEvent.Opened(24_000, false), 20L).model();

        VoiceCallReducer.Transition committed = VoiceCallReducer.reduce(
                model, new VoiceCallEvent.CommitTurn(), 30L);
        assertEquals(VoiceCallState.THINKING, committed.model().state());
        assertTrue(committed.effects().contains(new VoiceCallEffect.CommitUplink()));

        VoiceCallReducer.Transition sent = VoiceCallReducer.reduce(
                model, new VoiceCallEvent.SendText("帮我总结一下"), 40L);
        assertEquals(VoiceCallState.THINKING, sent.model().state());
        assertEquals(1, sent.model().turns().size());
        assertEquals("帮我总结一下", sent.model().turns().get(0).text());
        assertTrue(sent.effects().contains(
                new VoiceCallEffect.SendTextMessage(false, "帮我总结一下", true)));
    }
}
