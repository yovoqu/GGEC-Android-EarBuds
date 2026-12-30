package com.yovo.lib_ai.internal.messages;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.internal.json.Jsons;
import com.yovo.lib_ai.messages.YoMessage;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public final class MessageAccumulator {

    /** message_delta 里可能出现的用量字段，逐个搬运，其余原样保留在 message_start 的结果里。 */
    private static final String[] USAGE_KEYS = {
            "input_tokens", "output_tokens", "cache_creation_input_tokens", "cache_read_input_tokens"
    };

    private JSONObject message = new JSONObject();
    private final List<BlockState> blocks = new ArrayList<>();
    private boolean stop;
    private boolean error;
    private String errorMessage;

    public void apply(JSONObject event) throws JSONException {
        String type = event.optString("type");
        switch (type) {
            case "message_start" -> {
                JSONObject started = Jsons.optObject(event, "message");
                if (started != null) {
                    message = Jsons.copy(started);
                    message.put("content", new JSONArray());
                }
            }
            case "content_block_start" -> putBlock(
                    event.optInt("index", blocks.size()),
                    Jsons.optObject(event, "content_block"));
            case "content_block_delta" -> applyDelta(event);
            case "message_delta" -> applyMessageDelta(event);
            case "message_stop" -> stop = true;
            case "error" -> {
                error = true;
                errorMessage = errorMessage(event);
            }
            case "ping", "content_block_stop" -> {
                // Heartbeats and block boundaries do not change the accumulated message.
            }
            default -> {
                // Keep unknown events on the listener payload only.
            }
        }
    }

    public boolean isStop() {
        return stop;
    }

    public boolean isError() {
        return error;
    }

    public String errorMessage() {
        return errorMessage == null ? "Anthropic stream error" : errorMessage;
    }

    public YoMessage toMessage() {
        try {
            message.put("content", materializeContent());
        } catch (JSONException exception) {
            throw new YoAiProtocolException(exception.getMessage(), message.toString(), exception);
        }
        return MessagesCodec.decode(message);
    }

    private void applyDelta(JSONObject event) {
        JSONObject delta = Jsons.optObject(event, "delta");
        if (delta == null) {
            return;
        }
        int index = event.optInt("index", 0);
        String deltaType = delta.optString("type");
        BlockState block = ensureBlock(index);
        switch (deltaType) {
            case "text_delta" -> block.appendText(delta.optString("text", ""));
            case "thinking_delta" -> block.appendThinking(delta.optString("thinking", ""));
            case "input_json_delta" -> block.appendPartialJson(delta.optString("partial_json", ""));
            case "signature_delta" -> block.appendSignature(delta.optString("signature", ""));
            default -> {
                // 未识别的增量仍留在监听器收到的原始事件里。
            }
        }
    }

    private void applyMessageDelta(JSONObject event) throws JSONException {
        JSONObject delta = Jsons.optObject(event, "delta");
        if (delta != null) {
            if (delta.has("stop_reason")) {
                message.put("stop_reason", delta.get("stop_reason"));
            }
            if (delta.has("stop_sequence")) {
                message.put("stop_sequence", delta.get("stop_sequence"));
            }
        }
        JSONObject usage = Jsons.optObject(event, "usage");
        if (usage != null) {
            JSONObject current = Jsons.optObject(message, "usage");
            if (current == null) {
                current = new JSONObject();
            }
            // message_delta 的 usage 是增量，只带它自己知道的字段：
            // 缓存读写在 message_start 里，不在这里抄一遍就会在合并时丢掉。
            for (String key : USAGE_KEYS) {
                if (usage.has(key) && !usage.isNull(key)) {
                    current.put(key, usage.get(key));
                }
            }
            message.put("usage", current);
        }
    }

    private void putBlock(int index, @Nullable JSONObject block) throws JSONException {
        while (blocks.size() <= index) {
            blocks.add(new BlockState(new JSONObject()));
        }
        blocks.set(index, new BlockState(block == null ? new JSONObject() : Jsons.copy(block)));
    }

    @NonNull
    private BlockState ensureBlock(int index) {
        while (blocks.size() <= index) {
            blocks.add(new BlockState(new JSONObject()));
        }
        return blocks.get(index);
    }

    @NonNull
    private JSONArray materializeContent() throws JSONException {
        JSONArray materialized = new JSONArray();
        for (BlockState block : blocks) {
            if (!block.isEmpty()) {
                materialized.put(block.materialize());
            }
        }
        return materialized;
    }

    private static String errorMessage(JSONObject event) {
        JSONObject error = Jsons.optObject(event, "error");
        if (error != null && Jsons.optString(error, "message") != null) {
            return Jsons.optString(error, "message");
        }
        return "Anthropic stream error";
    }

    private static final class BlockState {
        private final JSONObject base;
        @Nullable
        private StringBuilder text;
        @Nullable
        private StringBuilder thinking;
        @Nullable
        private StringBuilder signature;
        @Nullable
        private StringBuilder partialJson;

        BlockState(@NonNull JSONObject base) {
            this.base = base;
        }

        void appendText(@NonNull String delta) {
            if (text == null) {
                text = new StringBuilder(base.optString("text", ""));
            }
            text.append(delta);
        }

        void appendThinking(@NonNull String delta) {
            if (thinking == null) {
                thinking = new StringBuilder(base.optString("thinking", ""));
            }
            thinking.append(delta);
        }

        void appendSignature(@NonNull String delta) {
            if (signature == null) {
                signature = new StringBuilder(base.optString("signature", ""));
            }
            signature.append(delta);
        }

        void appendPartialJson(@NonNull String delta) {
            if (partialJson == null) {
                partialJson = new StringBuilder();
            }
            partialJson.append(delta);
        }

        boolean isEmpty() {
            return base.length() == 0
                    && text == null
                    && thinking == null
                    && signature == null
                    && partialJson == null;
        }

        @NonNull
        JSONObject materialize() throws JSONException {
            JSONObject copy = Jsons.copy(base);
            if (text != null) {
                copy.put("text", text.toString());
            }
            if (thinking != null) {
                copy.put("thinking", thinking.toString());
            }
            if (signature != null) {
                copy.put("signature", signature.toString());
            }
            if (partialJson != null && "tool_use".equals(copy.optString("type"))) {
                String raw = partialJson.toString();
                if (!raw.isBlank()) {
                    try {
                        copy.put("input", new JSONObject(raw));
                    } catch (JSONException exception) {
                        copy.put("input_json", raw);
                    }
                }
            }
            return copy;
        }
    }
}
