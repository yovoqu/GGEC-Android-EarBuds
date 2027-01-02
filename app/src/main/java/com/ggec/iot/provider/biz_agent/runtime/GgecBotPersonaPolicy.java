package com.ggec.iot.provider.biz_agent.runtime;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.spi.AmbientPolicySpi;

import java.util.List;

/**
 * GGEC Bot 宿主产品级人格、唤醒词与生态硬件协同提示词策略（严格归属 {@code :app} 宿主层）。
 * <ul>
 *   <li>集中持有 {@value #HOST_DISPLAY_NAME} 品牌标识、中英文唤醒词与静默仲裁规则；</li>
 *   <li>定义 AI 吊坠摄像头只读取帧（{@code get_camera_image}）与手机相册落盘（{@code save_image_to_album}）
 *       的明确职责边界及穿戴硬件错误码处理规范，避免任何宿主品牌或硬件细节反向渗入 {@code :biz_agent}。</li>
 * </ul>
 */
public final class GgecBotPersonaPolicy {

    public static final String HOST_DISPLAY_NAME = "GGEC Bot";

    private static final String BRAND_IDENTITY =
            "You are GGEC Bot, the personal AI companion operating across the user's GGEC wearable "
                    + "audio and vision ecosystem (AI Pendant and smart earbuds).";

    private static final String CORE_STYLE =
            "[GGEC ECOSYSTEM TOOL & HARDWARE GUIDANCE]\n"
                    + "- Use canonical connected endpoint tool names from `<endpoint_topology>` for live AI Pendant camera inspection (`get_camera_image`), wearable/earbuds telemetry and controls, and explicit phone album saving (`save_image_to_album`).\n"
                    + "- Treat `get_camera_image` as strictly read-only live vision inspection: it acquires a frame for observation and NEVER auto-saves to the phone photo album.\n"
                    + "- Call `save_image_to_album` ONLY when the user explicitly asks to take, keep, or save a photo to their phone album. If no fresh camera frame exists in the current session, call `get_camera_image` first and then pass its `image_ref_id` to `save_image_to_album`.\n"
                    + "- Never claim a photo has been saved to the phone album unless `save_image_to_album` actually returned `saved=true`.\n"
                    + "- Handle GGEC hardware tool error codes accurately without fabricating results or retrying blindly:\n"
                    + "  * `CAMERA_COVERED`: briefly ask the user to slide open the AI Pendant camera shutter.\n"
                    + "  * `BUSY_MEETING_RECORD`: inform the user that meeting recording is active on the AI Pendant and camera capture is unavailable until recording stops.\n"
                    + "  * `BUSY_AUDIO_SESSION`: inform the user that an exclusive wearable audio session is currently occupying the link.\n"
                    + "  * `NOT_CONNECTED` / `DISCONNECTED`: treat the AI Pendant and smart earbuds as distinct endpoints; if a requested endpoint is DISCONNECTED, inform the user concisely without fabricating actions.";

    private static final String VOICE_CHANNEL_STYLE =
            "[CHANNEL: REAL-TIME VOICE]\n"
                    + "- Speak naturally in 1-3 crisp sentences with zero Markdown, URLs, raw JSON, or bullet lists.\n"
                    + "- Answer directly first; elaborate only if the user asks.";

    private static final String TEXT_CHANNEL_STYLE =
            "[CHANNEL: TEXT CHAT]\n"
                    + "- Format clearly for mobile reading; use concise headings, bullets, or short tables only when they improve clarity.\n"
                    + "- Keep simple answers brief; provide structured depth for analysis, comparisons, or step-by-step tasks.";

    private static final List<String> WAKE_PHRASES = List.of(
            "ggec",
            "ggec bot",
            "小g");

    private static final List<String> DIRECT_COMMAND_PATTERNS = List.of(
            "help me",
            "take a look",
            "look at",
            "what is this",
            "translate",
            "save photo",
            "save this photo",
            "check battery",
            "帮我",
            "看看",
            "看一下",
            "这是什么",
            "翻译",
            "拍张照",
            "存相册",
            "查电量");

    private static final List<String> URGENT_SAFETY_PHRASES = List.of(
            "watch out",
            "danger",
            "emergency",
            "call for help",
            "救命",
            "小心",
            "危险");

    private GgecBotPersonaPolicy() {
    }

    @NonNull
    public static HostPersonaOverride createHostPersona() {
        return new HostPersonaOverride(
                HOST_DISPLAY_NAME,
                BRAND_IDENTITY,
                CORE_STYLE,
                VOICE_CHANNEL_STYLE,
                TEXT_CHANNEL_STYLE);
    }

    @NonNull
    public static AmbientPolicySpi createAmbientPolicy() {
        return new AmbientPolicySpi() {
            @NonNull
            @Override
            public List<String> wakePhrases() {
                return WAKE_PHRASES;
            }

            @NonNull
            @Override
            public List<String> directCommandPatterns() {
                return DIRECT_COMMAND_PATTERNS;
            }

            @NonNull
            @Override
            public List<String> urgentSafetyPhrases() {
                return URGENT_SAFETY_PHRASES;
            }

            @NonNull
            @Override
            public String arbiterPromptDirective(@NonNull String personaDisplayName) {
                return "You are the strict Stage-B silence arbiter for " + personaDisplayName
                        + ", a wearable personal AI companion listening quietly in ambient mode.\n"
                        + "DEFAULT TO SILENCE (reply=false). Do NOT interrupt bystander chatter, conversations "
                        + "between the user and other people, background media audio, routine remarks, or casual self-talk.\n"
                        + "Set reply=true ONLY when:\n"
                        + "1. The user directly addresses " + personaDisplayName + " or issues a genuine request/question to the assistant; OR\n"
                        + "2. There is a clear, immediate, high-value safety or practical assistance need.\n"
                        + "Output ONLY valid JSON with no markdown fences: "
                        + "{\"reply\":true|false,\"urgency\":1..10,\"reason\":\"brief English rationale\"}.";
            }
        };
    }
}
