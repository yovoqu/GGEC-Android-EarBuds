package com.yovo.biz_ggec_cg.internal.center.interact;

import com.yovo.biz_ggec_cg.api.CgControl.Value;
import com.yovo.biz_ggec_cg.api.CgDevice.Capability;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfFrame;
import com.yovo.biz_ggec_cg.internal.center.protocol.devcmd.DevCommandCodec;

/**
 * Maps CG01 capabilities to DEV command frames and protocol option indices.
 * Protocol enum indices belong in L1 biz_ggec_cg, never in app/provider.
 */
public final class CgCapabilityMap {

    public static final long DEFAULT_TIMEOUT_MS = 2000L;

    private CgCapabilityMap() {
    }

    public static BfFrame readFrame(Capability capability) {
        switch (capability) {
            case DEVICE_INFO: return DevCommandCodec.info();
            case BATTERY: return DevCommandCodec.battery();
            case CHARGER: return DevCommandCodec.chargerGet();
            case TIME: return DevCommandCodec.timeGet();
            case BACKLIGHT: return DevCommandCodec.backlightGet();
            case LANGUAGE: return DevCommandCodec.languageGet();
            case EQ_MODE: return DevCommandCodec.eqModeGet();
            case GAME_MODE: return DevCommandCodec.gameModeGet();
            case PROMPT_VOLUME: return DevCommandCodec.promptVolGet();
            case STANDBY_TIME: return DevCommandCodec.standbyTimeGet();
            case PRIVACY_MODE: return DevCommandCodec.privacyModeGet();
            case STORAGE: return DevCommandCodec.storageGet();
            case WEAR_DETECT: return DevCommandCodec.wearDetectionGet();
            case BLUETOOTH_NAME: return DevCommandCodec.bluetoothNameGet();
            case INDICATOR_LIGHT: return DevCommandCodec.indicatorLightGet();
            case AUTO_PHOTO: return DevCommandCodec.autoPhotoGet();
            default: return null;
        }
    }

    public static BfFrame writeFrame(Capability capability, Value value) {
        if (capability == Capability.FACTORY_RESET) {
            return DevCommandCodec.factoryReset();
        }
        if (value == null) {
            return null;
        }
        switch (capability) {
            case TIME:
                return (value instanceof Value.Level l) ? DevCommandCodec.timeSet(l.value()) : null;
            case BACKLIGHT:
                return DevCommandCodec.backlightSet(toInt(capability, value));
            case LANGUAGE:
                return DevCommandCodec.languageSet(toInt(capability, value));
            case EQ_MODE:
                return DevCommandCodec.eqModeSet(toInt(capability, value));
            case GAME_MODE:
                return DevCommandCodec.gameModeSet(toInt(capability, value));
            case PROMPT_VOLUME:
                return DevCommandCodec.promptVolSet(toInt(capability, value));
            case STANDBY_TIME:
                return DevCommandCodec.standbyTimeSet(toInt(capability, value));
            case PRIVACY_MODE:
                return DevCommandCodec.privacyModeSet(toInt(capability, value));
            case WEAR_DETECT:
                return DevCommandCodec.wearDetectionSet(toInt(capability, value));
            case BLUETOOTH_NAME:
                return (value instanceof Value.Text t) ? DevCommandCodec.bluetoothNameSet(t.text()) : null;
            case INDICATOR_LIGHT:
                return DevCommandCodec.indicatorLightSet(toInt(capability, value));
            case AUTO_PHOTO:
                return DevCommandCodec.autoPhotoSet(toInt(capability, value));
            default:
                return null;
        }
    }

    public static long writeTimeout(Capability capability) {
        return capability == Capability.PRIVACY_MODE ? DevCommandCodec.PRIVACY_TIMEOUT_MS : DEFAULT_TIMEOUT_MS;
    }

    public static String optionIdOf(Capability capability, int index) {
        return switch (capability) {
            case LANGUAGE -> index == 1 ? "EN" : "ZH";
            case EQ_MODE -> switch (index) {
                case 1 -> "BASS_BOOST";
                case 2 -> "TREBLE_BOOST";
                case 3 -> "VOCAL_BOOST";
                default -> "DEFAULT";
            };
            case PRIVACY_MODE -> switch (index) {
                case 1 -> "PRIVACY";
                case 2 -> "OUTDOOR";
                default -> "STANDARD";
            };
            case INDICATOR_LIGHT -> switch (index) {
                case 1 -> "LOW";
                case 2 -> "MID";
                case 3 -> "HIGH";
                default -> "AUTO";
            };
            default -> String.valueOf(index);
        };
    }

    private static int toInt(Capability capability, Value value) {
        if (value instanceof Value.Toggle toggle) {
            return toggle.enabled() ? 1 : 0;
        }
        if (value instanceof Value.Level level) {
            return level.value();
        }
        if (value instanceof Value.Choice choice) {
            return choiceIndex(capability, choice.optionId());
        }
        if (value instanceof Value.Text text) {
            return Integer.parseInt(text.text().trim());
        }
        return 0;
    }

    private static int choiceIndex(Capability capability, String optionId) {
        if (optionId != null && optionId.matches("-?\\d+")) {
            return Integer.parseInt(optionId);
        }
        String key = optionId == null ? "" : optionId;
        return switch (capability) {
            case LANGUAGE -> "EN".equals(key) ? 1 : 0;
            case EQ_MODE -> switch (key) {
                case "BASS_BOOST" -> 1;
                case "TREBLE_BOOST" -> 2;
                case "VOCAL_BOOST" -> 3;
                default -> 0;
            };
            case PRIVACY_MODE -> switch (key) {
                case "PRIVACY" -> 1;
                case "OUTDOOR" -> 2;
                default -> 0;
            };
            case INDICATOR_LIGHT -> switch (key) {
                case "LOW" -> 1;
                case "MID" -> 2;
                case "HIGH" -> 3;
                default -> 0;
            };
            default -> 0;
        };
    }
}
