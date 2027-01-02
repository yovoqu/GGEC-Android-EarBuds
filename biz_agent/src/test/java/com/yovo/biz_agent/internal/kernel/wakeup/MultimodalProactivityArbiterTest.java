package com.yovo.biz_agent.internal.kernel.wakeup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.model.perception.ProactiveCandidate;
import com.yovo.biz_agent.model.perception.SceneObservation;
import com.yovo.biz_agent.model.wakeup.CompanionPreferences;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryChannel;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryEvent;
import com.yovo.biz_agent.model.wakeup.ProactiveHelpDomain;
import com.yovo.biz_agent.model.wakeup.ProactiveSensitivityLevel;

import org.junit.Test;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

public final class MultimodalProactivityArbiterTest {

    private static long utcMs(int hour, int minute) {
        return ZonedDateTime.of(2026, 12, 31, hour, minute, 0, 0, ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli();
    }

    private static SceneObservation candidateObs(
            long ts,
            ProactiveHelpDomain domain,
            int urgency,
            String topicKey,
            boolean privacySensitive) {
        return new SceneObservation(
                ts,
                "indoor_kitchen",
                "preparing_food",
                List.of("carton"),
                List.of(),
                "moderate",
                privacySensitive,
                "Kitchen scene observation.",
                new ProactiveCandidate(
                        true,
                        domain,
                        urgency,
                        topicKey,
                        "Relevant cue detected",
                        "Offer concise assistance."));
    }

    @Test
    public void enforcesAllFourSensitivityLevels() {
        AtomicLong now = new AtomicLong(utcMs(14, 0));
        ProactivityEngine engine = new ProactivityEngine(now::get, ZoneOffset.UTC);
        MultimodalProactivityArbiter arbiter = new MultimodalProactivityArbiter(engine, now::get);

        // OFF suppresses even urgency 10
        arbiter.setPreferences(new CompanionPreferences(
                ProactiveSensitivityLevel.OFF, false, 23, 7,
                ProactiveHelpDomain.allActive(), ProactiveDeliveryChannel.all()));
        assertEquals(0, ProactiveSensitivityLevel.OFF.maxProactivePerHour());
        MultimodalProactivityArbiter.Decision offDec = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.SAFETY_ERROR, 10, "t_off", false),
                null, null, false, false, true);
        assertTrue(offDec instanceof MultimodalProactivityArbiter.Decision.Suppress);
        assertEquals("sensitivity_off", ((MultimodalProactivityArbiter.Decision.Suppress) offDec).reason());

        // RESERVED: minUrgency = 8, cooldown = 180s, maxPerHour = 4
        assertEquals(0.35f, ProactiveSensitivityLevel.RESERVED.visualDeltaThreshold(), 0.001f);
        assertEquals(8, ProactiveSensitivityLevel.RESERVED.minUrgency());
        assertEquals(180_000L, ProactiveSensitivityLevel.RESERVED.cooldownMs());
        assertEquals(4, ProactiveSensitivityLevel.RESERVED.maxProactivePerHour());
        arbiter.setPreferences(new CompanionPreferences(
                ProactiveSensitivityLevel.RESERVED, false, 23, 7,
                ProactiveHelpDomain.allActive(), ProactiveDeliveryChannel.all()));
        MultimodalProactivityArbiter.Decision resLow = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.SAFETY_ERROR, 7, "t_r1", false),
                null, null, false, false, true);
        assertEquals("below_min_urgency", ((MultimodalProactivityArbiter.Decision.Suppress) resLow).reason());
        MultimodalProactivityArbiter.Decision resHigh = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.SAFETY_ERROR, 8, "t_r2", false),
                null, null, false, false, true);
        assertTrue(resHigh instanceof MultimodalProactivityArbiter.Decision.Emit);

        // BALANCED: minUrgency = 6, cooldown = 60s, maxPerHour = 10
        assertEquals(0.22f, ProactiveSensitivityLevel.BALANCED.visualDeltaThreshold(), 0.001f);
        assertEquals(6, ProactiveSensitivityLevel.BALANCED.minUrgency());
        assertEquals(60_000L, ProactiveSensitivityLevel.BALANCED.cooldownMs());
        assertEquals(10, ProactiveSensitivityLevel.BALANCED.maxProactivePerHour());
        engine.reset();
        arbiter.reset();
        arbiter.setPreferences(new CompanionPreferences(
                ProactiveSensitivityLevel.BALANCED, false, 23, 7,
                ProactiveHelpDomain.allActive(), ProactiveDeliveryChannel.all()));
        MultimodalProactivityArbiter.Decision balLow = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.ENVIRONMENT_OBJECT, 5, "t_b1", false),
                null, null, false, false, true);
        assertEquals("below_min_urgency", ((MultimodalProactivityArbiter.Decision.Suppress) balLow).reason());
        MultimodalProactivityArbiter.Decision balOk = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.ENVIRONMENT_OBJECT, 6, "t_b2", false),
                null, null, false, false, true);
        assertTrue(balOk instanceof MultimodalProactivityArbiter.Decision.Emit);

        // PROACTIVE: minUrgency = 4, cooldown = 20s, maxPerHour = 24
        assertEquals(0.12f, ProactiveSensitivityLevel.PROACTIVE.visualDeltaThreshold(), 0.001f);
        assertEquals(4, ProactiveSensitivityLevel.PROACTIVE.minUrgency());
        assertEquals(20_000L, ProactiveSensitivityLevel.PROACTIVE.cooldownMs());
        assertEquals(24, ProactiveSensitivityLevel.PROACTIVE.maxProactivePerHour());
        engine.reset();
        arbiter.reset();
        arbiter.setPreferences(new CompanionPreferences(
                ProactiveSensitivityLevel.PROACTIVE, false, 23, 7,
                ProactiveHelpDomain.allActive(), ProactiveDeliveryChannel.all()));
        MultimodalProactivityArbiter.Decision proOk = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.EMOTIONAL_COMPANION, 4, "t_p1", false),
                null, null, false, false, true);
        assertTrue(proOk instanceof MultimodalProactivityArbiter.Decision.Emit);
    }

    @Test
    public void enforcesDomainTogglesChannelTogglesTopicDedupQuietHoursSocialAndPrivacy() {
        AtomicLong now = new AtomicLong(utcMs(15, 0));
        ProactivityEngine engine = new ProactivityEngine(now::get, ZoneOffset.UTC);
        MultimodalProactivityArbiter arbiter = new MultimodalProactivityArbiter(engine, now::get);

        // 1. Domain toggle: disable ENVIRONMENT_OBJECT
        arbiter.setPreferences(new CompanionPreferences(
                ProactiveSensitivityLevel.PROACTIVE,
                true, 23, 7,
                Set.of(ProactiveHelpDomain.SAFETY_ERROR, ProactiveHelpDomain.LIFE_EFFICIENCY),
                Set.of(ProactiveDeliveryChannel.CHAT_TIMELINE_CARD, ProactiveDeliveryChannel.AMBIENT_MICRO_BUBBLE)));
        MultimodalProactivityArbiter.Decision domSup = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.ENVIRONMENT_OBJECT, 7, "menu_1", false),
                null, null, false, false, true);
        assertEquals("domain_disabled:ENVIRONMENT_OBJECT",
                ((MultimodalProactivityArbiter.Decision.Suppress) domSup).reason());

        // 2. Enabled domain emits with exact enabled channel subset and image attachment
        byte[] img = new byte[] {1, 2, 3, 4};
        MultimodalProactivityArbiter.Decision emitted = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.LIFE_EFFICIENCY, 7, "calendar_1", false),
                img, "image/jpeg", false, false, true);
        assertTrue(emitted instanceof MultimodalProactivityArbiter.Decision.Emit);
        ProactiveDeliveryEvent ev = ((MultimodalProactivityArbiter.Decision.Emit) emitted).event();
        assertEquals(
                Set.of(ProactiveDeliveryChannel.CHAT_TIMELINE_CARD, ProactiveDeliveryChannel.AMBIENT_MICRO_BUBBLE),
                ev.targetChannels());
        assertEquals("calendar_1", ev.topicKey());
        assertEquals("image/jpeg", ev.triggerImageMimeType());
        assertEquals(4, ev.triggerImageBytes().length);

        // 3. Topic deduplication blocks same topic within 10 minutes even after engine cooldown (20s)
        now.addAndGet(60_000L);
        MultimodalProactivityArbiter.Decision dupSup = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.LIFE_EFFICIENCY, 7, "calendar_1", false),
                null, null, false, false, true);
        assertEquals("topic_cooldown", ((MultimodalProactivityArbiter.Decision.Suppress) dupSup).reason());

        // After 10 minutes, same topic is eligible again
        now.addAndGet(10L * 60_000L);
        MultimodalProactivityArbiter.Decision afterDedup = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.LIFE_EFFICIENCY, 7, "calendar_1", false),
                null, null, false, false, true);
        assertTrue(afterDedup instanceof MultimodalProactivityArbiter.Decision.Emit);

        // 4. Empty delivery channels suppresses
        now.addAndGet(60_000L);
        arbiter.setPreferences(new CompanionPreferences(
                ProactiveSensitivityLevel.PROACTIVE, true, 23, 7,
                ProactiveHelpDomain.allActive(), Set.of()));
        MultimodalProactivityArbiter.Decision noChan = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.SAFETY_ERROR, 9, "no_chan_topic", false),
                null, null, false, false, true);
        assertEquals("no_delivery_channels", ((MultimodalProactivityArbiter.Decision.Suppress) noChan).reason());

        // 5. Privacy-sensitive frame is ALWAYS blocked even at urgency 10
        arbiter.setPreferences(CompanionPreferences.DEFAULT);
        MultimodalProactivityArbiter.Decision privBlock = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.SAFETY_ERROR, 10, "priv_topic", true),
                null, null, false, false, true);
        assertEquals("privacy_sensitive", ((MultimodalProactivityArbiter.Decision.Suppress) privBlock).reason());

        // 6. Social conversation protection blocks urgency 7, allows urgency 9
        now.addAndGet(120_000L);
        MultimodalProactivityArbiter.Decision socialSup = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.LIFE_EFFICIENCY, 7, "social_t1", false),
                null, null, false, true, true);
        assertEquals("user_in_active_dialog", ((MultimodalProactivityArbiter.Decision.Suppress) socialSup).reason());
        MultimodalProactivityArbiter.Decision socialUrgent = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.SAFETY_ERROR, 9, "social_t2", false),
                null, null, false, true, true);
        assertTrue(socialUrgent instanceof MultimodalProactivityArbiter.Decision.Emit);

        // 7. Quiet hours (23:30 UTC): urgency 7 suppressed, non-SAFETY urgency 10 STILL suppressed,
        //    only SAFETY_ERROR urgency >= 9 emergency bypasses!
        now.set(utcMs(23, 30));
        engine.reset();
        arbiter.reset();
        arbiter.setPreferences(CompanionPreferences.DEFAULT);
        MultimodalProactivityArbiter.Decision quietSup = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.SAFETY_ERROR, 7, "quiet_t1", false),
                null, null, false, false, true);
        assertEquals("quiet_hours", ((MultimodalProactivityArbiter.Decision.Suppress) quietSup).reason());
        MultimodalProactivityArbiter.Decision quietNonSafetyUrgent = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.LIFE_EFFICIENCY, 10, "quiet_non_safety", false),
                null, null, false, false, true);
        assertEquals("quiet_hours", ((MultimodalProactivityArbiter.Decision.Suppress) quietNonSafetyUrgent).reason());
        MultimodalProactivityArbiter.Decision dialogNonSafetyUrgent = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.ENVIRONMENT_OBJECT, 9, "dialog_non_safety", false),
                null, null, true, false, true);
        assertEquals("user_in_active_dialog",
                ((MultimodalProactivityArbiter.Decision.Suppress) dialogNonSafetyUrgent).reason());
        MultimodalProactivityArbiter.Decision quietUrgent = arbiter.evaluate(
                candidateObs(now.get(), ProactiveHelpDomain.SAFETY_ERROR, 9, "quiet_t2", false),
                null, null, false, false, true);
        assertTrue(quietUrgent instanceof MultimodalProactivityArbiter.Decision.Emit);
    }
}
