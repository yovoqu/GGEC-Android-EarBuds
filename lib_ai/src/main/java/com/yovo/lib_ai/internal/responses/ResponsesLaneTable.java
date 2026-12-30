package com.yovo.lib_ai.internal.responses;

import androidx.annotation.Nullable;

import com.yovo.lib_ai.error.YoAiException;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.internal.json.Jsons;
import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.responses.YoResponseObject;
import com.yovo.lib_ai.responses.YoResponseStreamEvent;
import com.yovo.lib_ai.responses.YoResponseStreamListener;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 一条 WebSocket 上各 stream_id 的占用状态。
 * 同一通道在本轮结束前拒绝下一次 create。steered 的 incomplete 不释放通道。
 */
public final class ResponsesLaneTable {

    private final Map<String, Lane> lanes = new ConcurrentHashMap<>();

    public void begin(String laneKey, YoResponseStreamListener listener) {
        lanes.compute(laneKey, (key, existing) -> {
            if (existing != null) {
                synchronized (existing) {
                    if (existing.open) {
                        throw new IllegalStateException("Responses stream is busy: " + display(laneKey));
                    }
                }
            }
            Lane fresh = new Lane();
            fresh.listener = listener;
            fresh.reducer = new ResponsesReducer();
            fresh.open = true;
            return fresh;
        });
    }

    public void cancel(String laneKey) {
        Lane removed = lanes.remove(laneKey);
        if (removed == null) {
            return;
        }
        synchronized (removed) {
            removed.open = false;
            removed.listener = null;
            removed.reducer = new ResponsesReducer();
        }
    }

    public boolean isOpen(String laneKey) {
        Lane lane = lanes.get(laneKey);
        if (lane == null) {
            return false;
        }
        synchronized (lane) {
            return lane.open;
        }
    }

    public int activeLaneCount() {
        return lanes.size();
    }

    @Nullable
    public ResponsesDispatch push(String laneKey, JSONObject event) {
        Lane lane = lanes.get(laneKey);
        if (lane == null) {
            return null;
        }
        boolean removeLane = false;
        ResponsesDispatch dispatch = null;
        synchronized (lane) {
            if (!lane.open || lane.listener == null) {
                return null;
            }
            YoResponseStreamListener listener = lane.listener;
            ResponsesReducer reducer = lane.reducer;
            try {
                reducer.apply(event);
            } catch (JSONException exception) {
                lane.open = false;
                lane.listener = null;
                lane.reducer = new ResponsesReducer();
                removeLane = true;
                dispatch = ResponsesDispatch.failure(
                        listener,
                        ResponsesCodec.decodeEvent(event),
                        new YoAiProtocolException(exception.getMessage(), event.toString(), exception));
            }
            if (!removeLane) {
                ResponsesTurn.Kind kind = ResponsesTurn.classify(event);
                YoResponseStreamEvent decoded = ResponsesCodec.decodeEvent(event);
                if (kind == ResponsesTurn.Kind.FAIL) {
                    YoAiException failure = ProtocolSupport.streamErrorException(
                            extractError(event),
                            ResponsesTurn.errorMessage(event),
                            event.toString());
                    lane.open = false;
                    lane.listener = null;
                    lane.reducer = new ResponsesReducer();
                    removeLane = true;
                    dispatch = ResponsesDispatch.failure(listener, decoded, failure);
                } else if (kind == ResponsesTurn.Kind.CONTINUE) {
                    dispatch = ResponsesDispatch.event(listener, decoded);
                } else {
                    YoResponseObject snapshot = reducer.toObject();
                    if (kind == ResponsesTurn.Kind.COMPLETE) {
                        lane.open = false;
                        lane.listener = null;
                        lane.reducer = new ResponsesReducer();
                        removeLane = true;
                    }
                    dispatch = ResponsesDispatch.completed(listener, decoded, snapshot);
                }
            }
        }
        if (removeLane) {
            lanes.remove(laneKey, lane);
        }
        return dispatch;
    }

    public List<YoResponseStreamListener> failOpen() {
        List<YoResponseStreamListener> listeners = new ArrayList<>();
        for (Map.Entry<String, Lane> entry : lanes.entrySet()) {
            Lane lane = entry.getValue();
            synchronized (lane) {
                if (lane.open && lane.listener != null) {
                    listeners.add(lane.listener);
                }
                lane.open = false;
                lane.listener = null;
                lane.reducer = new ResponsesReducer();
            }
            lanes.remove(entry.getKey(), lane);
        }
        return listeners;
    }

    @Nullable
    private static JSONObject extractError(JSONObject event) {
        JSONObject error = Jsons.optObject(event, "error");
        if (error != null) {
            return error;
        }
        JSONObject response = Jsons.optObject(event, "response");
        return response == null ? null : Jsons.optObject(response, "error");
    }

    private static String display(String laneKey) {
        return laneKey.isEmpty() ? "(default)" : laneKey;
    }

    private static final class Lane {
        @Nullable
        private YoResponseStreamListener listener;
        private ResponsesReducer reducer = new ResponsesReducer();
        private boolean open;
    }

    public static final class ResponsesDispatch {
        public final YoResponseStreamListener listener;
        public final YoResponseStreamEvent event;
        @Nullable
        public final YoResponseObject completed;
        @Nullable
        public final YoAiException failure;

        private ResponsesDispatch(
                YoResponseStreamListener listener,
                YoResponseStreamEvent event,
                @Nullable YoResponseObject completed,
                @Nullable YoAiException failure) {
            this.listener = listener;
            this.event = event;
            this.completed = completed;
            this.failure = failure;
        }

        static ResponsesDispatch event(YoResponseStreamListener listener, YoResponseStreamEvent event) {
            return new ResponsesDispatch(listener, event, null, null);
        }

        static ResponsesDispatch completed(
                YoResponseStreamListener listener,
                YoResponseStreamEvent event,
                YoResponseObject completed) {
            return new ResponsesDispatch(listener, event, completed, null);
        }

        static ResponsesDispatch failure(
                YoResponseStreamListener listener,
                YoResponseStreamEvent event,
                YoAiException failure) {
            return new ResponsesDispatch(listener, event, null, failure);
        }
    }
}
