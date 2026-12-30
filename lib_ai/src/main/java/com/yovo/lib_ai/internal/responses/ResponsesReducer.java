package com.yovo.lib_ai.internal.responses;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.internal.json.Jsons;
import com.yovo.lib_ai.responses.YoResponseObject;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 把 Responses 事件折成和一次性调用相同的对象。
 * 条目的 type 在创建时定死：文本增量不改 function_call，参数增量不改 message。
 * 服务端快照只有带上非空 output 时才替换已折叠的条目。
 */
public final class ResponsesReducer {

    private JSONObject response = new JSONObject();
    private List<ItemState> items = new ArrayList<>();

    public void apply(JSONObject event) throws JSONException {
        String type = event.optString("type");
        JSONObject snapshot = Jsons.optObject(event, "response");
        if (snapshot != null && isResponseSnapshot(type)) {
            response = Jsons.copy(snapshot);
            JSONArray snapshotOutput = Jsons.optArray(snapshot, "output");
            if (snapshotOutput != null && snapshotOutput.length() > 0) {
                replaceOutput(snapshotOutput);
            }
        }
        switch (type) {
            case ResponsesEvents.OUTPUT_ITEM_ADDED, ResponsesEvents.OUTPUT_ITEM_DONE -> {
                JSONObject item = Jsons.optObject(event, "item");
                if (item != null) {
                    putOutput(event.optInt("output_index", items.size()), Jsons.copy(item));
                }
            }
            case ResponsesEvents.CONTENT_PART_ADDED -> {
                JSONObject part = Jsons.optObject(event, "part");
                if (part != null) {
                    putPart(event.optInt("output_index", 0), event.optInt("content_index", 0), Jsons.copy(part));
                }
            }
            case ResponsesEvents.OUTPUT_TEXT_DELTA -> appendText(
                    event.optInt("output_index", 0),
                    event.optInt("content_index", 0),
                    event.optString("delta", ""));
            case ResponsesEvents.OUTPUT_TEXT_DONE -> {
                if (event.has("text")) {
                    setText(
                            event.optInt("output_index", 0),
                            event.optInt("content_index", 0),
                            event.optString("text", ""));
                }
            }
            case ResponsesEvents.FUNCTION_CALL_ARGUMENTS_DELTA -> appendArguments(
                    event.optInt("output_index", 0),
                    event.optString("delta", ""));
            case ResponsesEvents.FUNCTION_CALL_ARGUMENTS_DONE -> {
                if (event.has("arguments")) {
                    setArguments(event.optInt("output_index", 0), event.optString("arguments", ""));
                }
            }
            case ResponsesEvents.REASONING_SUMMARY_TEXT_DELTA -> appendSummary(
                    event.optInt("output_index", 0),
                    event.optInt("summary_index", 0),
                    event.optString("delta", ""));
            case ResponsesEvents.REASONING_SUMMARY_TEXT_DONE -> {
                if (event.has("text")) {
                    setSummary(
                            event.optInt("output_index", 0),
                            event.optInt("summary_index", 0),
                            event.optString("text", ""));
                }
            }
            case ResponsesEvents.REFUSAL_DELTA -> appendRefusal(
                    event.optInt("output_index", 0),
                    event.optInt("content_index", 0),
                    event.optString("delta", ""));
            case ResponsesEvents.REFUSAL_DONE -> {
                if (event.has("refusal")) {
                    setRefusal(
                            event.optInt("output_index", 0),
                            event.optInt("content_index", 0),
                            event.optString("refusal", ""));
                }
            }
            default -> {
                // 未识别的事件仍留在监听器收到的原始 JSON 里。
            }
        }
    }

    public YoResponseObject toObject() {
        writeOutput();
        return ResponsesCodec.decodeResponse(response);
    }

    private static boolean isResponseSnapshot(String type) {
        return ResponsesEvents.CREATED.equals(type)
                || ResponsesEvents.IN_PROGRESS.equals(type)
                || ResponsesEvents.COMPLETED.equals(type)
                || ResponsesEvents.FAILED.equals(type)
                || ResponsesEvents.INCOMPLETE.equals(type);
    }

    private void replaceOutput(JSONArray snapshotOutput) throws JSONException {
        List<ItemState> replacement = new ArrayList<>(snapshotOutput.length());
        for (int i = 0; i < snapshotOutput.length(); i++) {
            JSONObject item = snapshotOutput.optJSONObject(i);
            replacement.add(new ItemState(item == null ? new JSONObject() : Jsons.copy(item)));
        }
        items = replacement;
    }

    private void putOutput(int index, JSONObject item) {
        while (items.size() <= index) {
            items.add(new ItemState(new JSONObject()));
        }
        items.set(index, new ItemState(item));
    }

    @NonNull
    private ItemState slot(int index) {
        while (items.size() <= index) {
            items.add(new ItemState(new JSONObject()));
        }
        return items.get(index);
    }

    @Nullable
    private ItemState typedItem(int index, String type) throws JSONException {
        ItemState item = slot(index);
        if (item.base.length() == 0) {
            item.base.put("type", type);
            return item;
        }
        if (!type.equals(item.base.optString("type"))) {
            return null;
        }
        return item;
    }

    private void appendText(int outputIndex, int contentIndex, String delta) throws JSONException {
        PartState part = textPart(outputIndex, contentIndex);
        if (part != null) {
            part.appendText(delta);
        }
    }

    private void setText(int outputIndex, int contentIndex, String text) throws JSONException {
        PartState part = textPart(outputIndex, contentIndex);
        if (part != null) {
            part.setText(text);
        }
    }

    @Nullable
    private PartState textPart(int outputIndex, int contentIndex) throws JSONException {
        ItemState item = typedItem(outputIndex, ResponsesEvents.ITEM_MESSAGE);
        if (item == null) {
            return null;
        }
        if (!item.base.has("role")) {
            item.base.put("role", "assistant");
        }
        return item.ensureContentPart(contentIndex, ResponsesEvents.PART_OUTPUT_TEXT, "text");
    }

    private void appendArguments(int outputIndex, String delta) throws JSONException {
        ItemState item = functionItem(outputIndex);
        if (item != null) {
            item.appendArguments(delta);
        }
    }

    private void setArguments(int outputIndex, String arguments) throws JSONException {
        ItemState item = functionItem(outputIndex);
        if (item != null) {
            item.setArguments(arguments);
        }
    }

    @Nullable
    private ItemState functionItem(int outputIndex) throws JSONException {
        ItemState item = typedItem(outputIndex, ResponsesEvents.ITEM_FUNCTION_CALL);
        if (item == null) {
            return null;
        }
        if (!item.base.has("arguments")) {
            item.base.put("arguments", "");
        }
        return item;
    }

    private void appendSummary(int outputIndex, int summaryIndex, String delta) throws JSONException {
        PartState part = summaryPart(outputIndex, summaryIndex);
        if (part != null) {
            part.appendText(delta);
        }
    }

    private void setSummary(int outputIndex, int summaryIndex, String text) throws JSONException {
        PartState part = summaryPart(outputIndex, summaryIndex);
        if (part != null) {
            part.setText(text);
        }
    }

    @Nullable
    private PartState summaryPart(int outputIndex, int summaryIndex) throws JSONException {
        ItemState item = typedItem(outputIndex, ResponsesEvents.ITEM_REASONING);
        if (item == null) {
            return null;
        }
        return item.ensureSummaryPart(summaryIndex);
    }

    private void appendRefusal(int outputIndex, int contentIndex, String delta) throws JSONException {
        PartState part = refusalPart(outputIndex, contentIndex);
        if (part != null) {
            part.appendRefusal(delta);
        }
    }

    private void setRefusal(int outputIndex, int contentIndex, String refusal) throws JSONException {
        PartState part = refusalPart(outputIndex, contentIndex);
        if (part != null) {
            part.setRefusal(refusal);
        }
    }

    @Nullable
    private PartState refusalPart(int outputIndex, int contentIndex) throws JSONException {
        ItemState item = typedItem(outputIndex, ResponsesEvents.ITEM_MESSAGE);
        if (item == null) {
            return null;
        }
        return item.ensureContentPart(contentIndex, ResponsesEvents.PART_REFUSAL, "refusal");
    }

    private void putPart(int outputIndex, int contentIndex, JSONObject part) throws JSONException {
        ItemState item = typedItem(outputIndex, ResponsesEvents.ITEM_MESSAGE);
        if (item == null) {
            return;
        }
        item.putContentPart(contentIndex, part);
    }

    private void writeOutput() {
        try {
            JSONArray materialized = new JSONArray();
            for (ItemState item : items) {
                if (!item.isEmpty()) {
                    materialized.put(item.materialize());
                }
            }
            response.put("output", materialized);
        } catch (JSONException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static final class ItemState {
        private final JSONObject base;
        @Nullable
        private StringBuilder arguments;
        @Nullable
        private List<PartState> contentParts;
        @Nullable
        private List<PartState> summaryParts;

        ItemState(@NonNull JSONObject base) {
            this.base = base;
        }

        void appendArguments(@NonNull String delta) {
            if (arguments == null) {
                arguments = new StringBuilder(base.optString("arguments", ""));
            }
            arguments.append(delta);
        }

        void setArguments(@NonNull String value) {
            if (arguments == null) {
                arguments = new StringBuilder(value);
            } else {
                arguments.setLength(0);
                arguments.append(value);
            }
        }

        @NonNull
        private List<PartState> contentList() throws JSONException {
            if (contentParts == null) {
                contentParts = loadParts(Jsons.optArray(base, "content"));
            }
            return contentParts;
        }

        @NonNull
        private List<PartState> summaryList() throws JSONException {
            if (summaryParts == null) {
                summaryParts = loadParts(Jsons.optArray(base, "summary"));
            }
            return summaryParts;
        }

        void putContentPart(int contentIndex, @NonNull JSONObject part) throws JSONException {
            List<PartState> list = contentList();
            while (list.size() <= contentIndex) {
                list.add(new PartState(new JSONObject()));
            }
            list.set(contentIndex, new PartState(part));
        }

        @NonNull
        PartState ensureContentPart(int contentIndex, String partType, String valueField) throws JSONException {
            List<PartState> list = contentList();
            while (list.size() <= contentIndex) {
                list.add(new PartState(new JSONObject()));
            }
            PartState part = list.get(contentIndex);
            if (part.base.length() == 0) {
                part.base.put("type", partType);
                part.base.put(valueField, "");
            } else if (!part.base.has("type")) {
                part.base.put("type", partType);
            }
            return part;
        }

        @NonNull
        PartState ensureSummaryPart(int summaryIndex) throws JSONException {
            List<PartState> list = summaryList();
            while (list.size() <= summaryIndex) {
                list.add(new PartState(new JSONObject()));
            }
            PartState part = list.get(summaryIndex);
            if (part.base.length() == 0) {
                part.base.put("type", ResponsesEvents.PART_SUMMARY_TEXT);
                part.base.put("text", "");
            }
            return part;
        }

        boolean isEmpty() {
            return base.length() == 0
                    && arguments == null
                    && contentParts == null
                    && summaryParts == null;
        }

        @NonNull
        JSONObject materialize() throws JSONException {
            JSONObject copy = Jsons.copy(base);
            if (arguments != null) {
                copy.put("arguments", arguments.toString());
            }
            if (contentParts != null) {
                JSONArray array = new JSONArray();
                for (PartState part : contentParts) {
                    array.put(part.materialize());
                }
                copy.put("content", array);
            }
            if (summaryParts != null) {
                JSONArray array = new JSONArray();
                for (PartState part : summaryParts) {
                    array.put(part.materialize());
                }
                copy.put("summary", array);
            }
            return copy;
        }

        @NonNull
        private static List<PartState> loadParts(@Nullable JSONArray existing) throws JSONException {
            if (existing == null || existing.length() == 0) {
                return new ArrayList<>();
            }
            List<PartState> list = new ArrayList<>(existing.length());
            for (int i = 0; i < existing.length(); i++) {
                JSONObject part = existing.optJSONObject(i);
                list.add(new PartState(part == null ? new JSONObject() : Jsons.copy(part)));
            }
            return list;
        }
    }

    private static final class PartState {
        private final JSONObject base;
        @Nullable
        private StringBuilder text;
        @Nullable
        private StringBuilder refusal;

        PartState(@NonNull JSONObject base) {
            this.base = base;
        }

        void appendText(@NonNull String delta) {
            if (text == null) {
                text = new StringBuilder(base.optString("text", ""));
            }
            text.append(delta);
        }

        void setText(@NonNull String value) {
            if (text == null) {
                text = new StringBuilder(value);
            } else {
                text.setLength(0);
                text.append(value);
            }
        }

        void appendRefusal(@NonNull String delta) {
            if (refusal == null) {
                refusal = new StringBuilder(base.optString("refusal", ""));
            }
            refusal.append(delta);
        }

        void setRefusal(@NonNull String value) {
            if (refusal == null) {
                refusal = new StringBuilder(value);
            } else {
                refusal.setLength(0);
                refusal.append(value);
            }
        }

        @NonNull
        JSONObject materialize() throws JSONException {
            JSONObject copy = Jsons.copy(base);
            if (text != null) {
                copy.put("text", text.toString());
            }
            if (refusal != null) {
                copy.put("refusal", refusal.toString());
            }
            return copy;
        }
    }
}
