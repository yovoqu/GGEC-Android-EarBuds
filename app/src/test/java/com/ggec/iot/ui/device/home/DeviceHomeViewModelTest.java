package com.ggec.iot.ui.device.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.ggec.iot.domain.device.model.BatterySnapshot;
import com.ggec.iot.domain.device.model.ConnectionState;
import com.ggec.iot.domain.device.model.DeviceFacts;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceIdentity;
import com.ggec.iot.domain.device.model.DeviceProfileView;
import com.ggec.iot.domain.device.model.DeviceRecord;
import com.ggec.iot.domain.device.model.DeviceRoster;
import com.ggec.iot.domain.device.model.DeviceState;
import com.ggec.iot.domain.device.model.DeviceStatus;
import com.ggec.iot.domain.device.model.RecordOrigin;
import com.ggec.iot.domain.device.model.WearState;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.domain.device.session.DeviceSession;
import com.ggec.iot.domain.device.usecase.ForgetDevice;
import com.ggec.iot.domain.device.usecase.ListDeviceEntries;
import com.ggec.iot.domain.device.usecase.ObserveDeviceRoster;
import com.ggec.iot.domain.device.usecase.OpenDevice;
import com.ggec.iot.domain.device.usecase.WriteDeviceControl;
import com.ggec.iot.testing.device.FakeDeviceLinkPort;
import com.ggec.iot.testing.device.MemoryDeviceRosterRepository;
import com.ggec.iot.ui.device.roster.DeviceRosterEvent;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class DeviceHomeViewModelTest {

    @Rule
    public final InstantTaskExecutorRule tasks = new InstantTaskExecutorRule();

    private static final DeviceId ACTIVE_ID = new DeviceId("HS01", "AA:BB:CC:DD:EE:01");
    private static final DeviceId SAVED_ID = new DeviceId("HS01", "AA:BB:CC:DD:EE:02");

    private static final DeviceCapabilityCatalog CATALOG = new DeviceCapabilityCatalog() {
        @Override
        public List<DeviceProfileView> models() {
            return List.of(new DeviceProfileView("HS01", "HS01 耳机", List.of()));
        }

        @Override
        public Optional<DeviceProfileView> model(String modelId) {
            return models().stream().filter(m -> m.modelId().equals(modelId)).findFirst();
        }
    };

    private MemoryDeviceRosterRepository roster;
    private DeviceHomeViewModel viewModel;

    @Before
    public void setUp() {
        FakeDeviceLinkPort port = new FakeDeviceLinkPort();
        DeviceSession session = new DeviceSession(port);
        roster = new MemoryDeviceRosterRepository();
        roster.update(current -> new DeviceRoster(
                List.of(
                        record(ACTIVE_ID, "Vidda V1", RecordOrigin.LIVE, ConnectionState.READY, 2000L),
                        record(SAVED_ID, "Vidda V2", RecordOrigin.ARCHIVED, ConnectionState.DISCONNECTED, 1000L)
                ),
                Optional.of(ACTIVE_ID)));
        viewModel = new DeviceHomeViewModel(
                new ObserveDeviceRoster(roster, session, () -> 3000L),
                new ListDeviceEntries(CATALOG),
                new OpenDevice(session),
                new WriteDeviceControl(port),
                new DeviceHomeUiMapper(CATALOG),
                null,
                new ForgetDevice(roster, session));
        viewModel.start();
    }

    @Test
    public void forgetRemovesSavedDeviceRecordFromRosterAndChoices() {
        assertEquals(2, viewModel.uiState().getValue().devices().size());

        viewModel.forget(SAVED_ID.key());

        assertTrue(roster.current().find(SAVED_ID).isEmpty());
        assertEquals(1, viewModel.uiState().getValue().devices().size());
        assertEquals(ACTIVE_ID.key(), viewModel.uiState().getValue().devices().get(0).key());
    }

    @Test
    public void forgetMissingKeyPostsDeviceMissingEvent() {
        List<DeviceRosterEvent> emitted = new ArrayList<>();
        viewModel.events().observeForever(emitted::add);

        viewModel.forget("HS01:00:00:00:00:00");

        assertEquals(1, emitted.size());
        assertTrue(emitted.get(0) instanceof DeviceRosterEvent.DeviceMissing);
    }

    private static DeviceRecord record(DeviceId id, String name, RecordOrigin origin,
                                       ConnectionState state, long seenMillis) {
        return new DeviceRecord(
                id,
                name,
                new DeviceIdentity(name, id.address(), ""),
                new DeviceStatus(origin, state, seenMillis),
                new DeviceFacts(BatterySnapshot.unknown(), "1.0.0", WearState.UNKNOWN, 0),
                new DeviceState(Map.of()));
    }
}
