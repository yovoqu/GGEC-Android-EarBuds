package com.ggec.iot.testing.ai;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRoutePort;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Event;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Model;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Transition;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * 测试用双向音频路由端口：内部复用 {@link AudioRouteStateMachine} 保证与真实路由器语义一致。
 */
public final class FakeAudioRoutePort implements AiAudioRoutePort {

    private final CopyOnWriteArraySet<Observer> observers = new CopyOnWriteArraySet<>();
    private Model model = Model.initial();

    public int activates;
    public int releases;
    public final List<AiAudioRoute> selectedRoutes = new ArrayList<>();

    @NonNull
    @Override
    public AiAudioRouteSnapshot snapshot() {
        return model.toSnapshot();
    }

    @Override
    public void activate() {
        activates++;
        apply(new Event.Activate());
    }

    @Override
    public void selectRoute(@NonNull AiAudioRoute route) {
        selectedRoutes.add(Objects.requireNonNull(route, "route"));
        apply(new Event.SelectRoute(route));
    }

    @Override
    public void release() {
        releases++;
        apply(new Event.Release());
    }

    public void setBluetoothAvailable(boolean available, @Nullable String deviceName) {
        apply(new Event.BluetoothAvailabilityChanged(available, deviceName));
    }

    @Override
    public void addObserver(@NonNull Observer observer) {
        observers.add(Objects.requireNonNull(observer, "observer"));
    }

    @Override
    public void removeObserver(@NonNull Observer observer) {
        observers.remove(observer);
    }

    public int observerCount() {
        return observers.size();
    }

    private void apply(@NonNull Event event) {
        AiAudioRouteSnapshot before = model.toSnapshot();
        Transition transition = AudioRouteStateMachine.reduce(model, event);
        model = transition.model();
        AiAudioRouteSnapshot after = model.toSnapshot();
        if (!Objects.equals(before, after)) {
            for (Observer observer : observers) {
                observer.onRouteChanged(after);
            }
        }
    }
}
