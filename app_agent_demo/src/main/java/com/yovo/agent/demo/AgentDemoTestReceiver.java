package com.yovo.agent.demo;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import androidx.annotation.NonNull;

import com.yovo.lib_common.log.YoLog;

/**
 * 仅用于独立 Test Demo APP 的 ADB 实机自动化测试入口广播：
 * <ul>
 *   <li>{@code com.yovo.agent.demo.ACTION_RUN_SUITE} --es suite OFFLINE_FULL|ALL_ENGINES|CHATGPT_REALTIME|CHATGPT_LIVE|QWEN_REALTIME|ALL_CLOUD|FULL|FULL_ALL</li>
 *   <li>{@code com.yovo.agent.demo.ACTION_SET_CONFIG} --es openai_key ... --es qwen_key ... --es openai_live_model ...</li>
 *   <li>{@code com.yovo.agent.demo.ACTION_COMMAND} --es cmd inspect|memory|close|approve|deny|reload_file</li>
 * </ul>
 */
public final class AgentDemoTestReceiver extends BroadcastReceiver {

    private static final String TAG = "AgentDemoRx";

    public static final String ACTION_RUN_SUITE = "com.yovo.agent.demo.ACTION_RUN_SUITE";
    public static final String ACTION_SET_CONFIG = "com.yovo.agent.demo.ACTION_SET_CONFIG";
    public static final String ACTION_COMMAND = "com.yovo.agent.demo.ACTION_COMMAND";

    @Override
    public void onReceive(@NonNull Context context, @NonNull Intent intent) {
        String action = intent.getAction();
        if (action == null) {
            return;
        }
        AgentDemoController ctrl = AgentDemoApplication.controller();
        switch (action) {
            case ACTION_RUN_SUITE -> {
                String suite = intent.getStringExtra("suite");
                if (suite == null || suite.isBlank()) {
                    suite = "OFFLINE_FULL";
                }
                YoLog.i(TAG, "ADB trigger suite=" + suite);
                ctrl.runAutomatedSuite(suite);
            }
            case ACTION_SET_CONFIG -> {
                ctrl.configStore().updateOverrides(
                        intent.getStringExtra("openai_base_url"),
                        intent.getStringExtra("openai_key"),
                        intent.getStringExtra("openai_realtime_model"),
                        intent.getStringExtra("openai_live_model"),
                        intent.getStringExtra("openai_chat_model"),
                        intent.getStringExtra("qwen_base_url"),
                        intent.getStringExtra("qwen_realtime_base_url"),
                        intent.getStringExtra("qwen_key"),
                        intent.getStringExtra("qwen_realtime_model"),
                        intent.getStringExtra("qwen_chat_model"));
                YoLog.i(TAG, "ADB updated config (keys redacted): " + ctrl.configStore().load().redactedSummary());
            }
            case ACTION_COMMAND -> {
                String cmd = intent.getStringExtra("cmd");
                if (cmd == null) {
                    return;
                }
                switch (cmd) {
                    case "inspect" -> ctrl.inspectModelClassification();
                    case "memory" -> ctrl.verifyMemorySkillsAndFaults();
                    case "close" -> ctrl.closeRealtime();
                    case "approve" -> ctrl.resolveFirstPendingApproval(true);
                    case "deny" -> ctrl.resolveFirstPendingApproval(false);
                    case "reload_file" -> ctrl.configStore().tryImportExternalConfigFile();
                    default -> YoLog.w(TAG, "Unknown ADB command: " + cmd);
                }
            }
            default -> {
            }
        }
    }
}
