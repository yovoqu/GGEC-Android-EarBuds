package com.yovo.agent.demo;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.tool.PendingApproval;

/**
 * 独立 Agent 全功能实机测试工作台界面。
 */
public final class AgentDemoActivity extends AppCompatActivity implements AgentDemoController.UiListener {

    private static final int REQ_RECORD_AUDIO = 1001;

    private AgentDemoController controller;
    private TextView tvLogPath;
    private TextView tvTelemetry;
    private TextView tvConsole;
    private View layoutApproval;
    private TextView tvApprovalInfo;
    private EditText etOpenAiKey;
    private EditText etQwenKey;
    private EditText etPrompt;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_agent_demo);

        controller = AgentDemoApplication.controller();
        tvLogPath = findViewById(R.id.tv_log_path);
        tvTelemetry = findViewById(R.id.tv_telemetry);
        tvConsole = findViewById(R.id.tv_console);
        layoutApproval = findViewById(R.id.layout_approval);
        tvApprovalInfo = findViewById(R.id.tv_approval_info);
        etOpenAiKey = findViewById(R.id.et_openai_key);
        etQwenKey = findViewById(R.id.et_qwen_key);
        etPrompt = findViewById(R.id.et_prompt);

        tvLogPath.setText("YoSdkLog: " + controller.logDirectoryHint());

        findViewById(R.id.btn_preset_openai_rt).setOnClickListener(
                v -> controller.selectPreset(DemoConfigStore.ProviderPreset.CHATGPT_REALTIME));
        findViewById(R.id.btn_preset_openai_live).setOnClickListener(
                v -> controller.selectPreset(DemoConfigStore.ProviderPreset.CHATGPT_LIVE));
        findViewById(R.id.btn_preset_qwen_rt).setOnClickListener(
                v -> controller.selectPreset(DemoConfigStore.ProviderPreset.QWEN_REALTIME));

        findViewById(R.id.btn_save_keys).setOnClickListener(v -> {
            String openai = etOpenAiKey.getText() != null ? etOpenAiKey.getText().toString().trim() : "";
            String qwen = etQwenKey.getText() != null ? etQwenKey.getText().toString().trim() : "";
            controller.saveKeys(openai.isEmpty() ? null : openai, qwen.isEmpty() ? null : qwen);
            etOpenAiKey.setText("");
            etQwenKey.setText("");
        });
        findViewById(R.id.btn_inspect_models).setOnClickListener(v -> controller.inspectModelClassification());

        findViewById(R.id.btn_rt_open).setOnClickListener(v -> {
            ensureMicPermission();
            controller.openRealtime(true);
        });
        findViewById(R.id.btn_rt_close).setOnClickListener(v -> controller.closeRealtime());
        findViewById(R.id.btn_rt_interrupt).setOnClickListener(v -> controller.interruptRealtime());
        findViewById(R.id.btn_rt_mute).setOnClickListener(v -> controller.toggleMute());
        findViewById(R.id.btn_rt_pause).setOnClickListener(v -> controller.togglePause());
        findViewById(R.id.btn_rt_vision).setOnClickListener(v -> controller.injectVisionFrame("MANUAL_CARD"));
        findViewById(R.id.btn_rt_audio_burst).setOnClickListener(v -> controller.injectSyntheticSpeech(600, 600));
        findViewById(R.id.btn_rt_send_text).setOnClickListener(v -> {
            String prompt = etPrompt.getText() != null ? etPrompt.getText().toString().trim() : "";
            if (!prompt.isEmpty()) {
                controller.sendRealtimeText(prompt);
            }
        });
        findViewById(R.id.btn_run_offline_suite).setOnClickListener(v -> controller.runAutomatedSuite("ALL_ENGINES"));

        findViewById(R.id.btn_send_chat).setOnClickListener(v -> {
            String prompt = etPrompt.getText() != null ? etPrompt.getText().toString().trim() : "";
            if (!prompt.isEmpty()) {
                controller.sendTextChat(prompt);
            }
        });
        findViewById(R.id.btn_test_memory).setOnClickListener(v -> controller.verifyMemorySkillsAndFaults());

        findViewById(R.id.btn_approve).setOnClickListener(v -> controller.resolveFirstPendingApproval(true));
        findViewById(R.id.btn_deny).setOnClickListener(v -> controller.resolveFirstPendingApproval(false));
    }

    @Override
    protected void onStart() {
        super.onStart();
        controller.addListener(this);
    }

    @Override
    protected void onStop() {
        controller.removeListener(this);
        super.onStop();
    }

    @Override
    public void onStateChanged(@NonNull AgentRuntimeSnapshot snapshot, @NonNull String consoleText) {
        runOnUiThread(() -> {
            tvTelemetry.setText(controller.formatTelemetry(snapshot));
            tvConsole.setText(consoleText);
            if (!snapshot.pendingApprovals().isEmpty()) {
                PendingApproval p = snapshot.pendingApprovals().get(0);
                tvApprovalInfo.setText("HITL Approval Required\nTool: " + p.toolName()
                        + "\nRunId: " + p.runId() + "\nArgs: " + p.argumentsJson());
                layoutApproval.setVisibility(View.VISIBLE);
            } else {
                layoutApproval.setVisibility(View.GONE);
            }
        });
    }

    private void ensureMicPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                    this,
                    new String[]{Manifest.permission.RECORD_AUDIO},
                    REQ_RECORD_AUDIO);
        }
    }
}
