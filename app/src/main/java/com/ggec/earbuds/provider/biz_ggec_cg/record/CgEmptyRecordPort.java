package com.ggec.earbuds.provider.biz_ggec_cg.record;

import androidx.annotation.NonNull;

import com.ggec.earbuds.domain.device.model.RecordMode;
import com.ggec.earbuds.domain.device.model.RecordOutcome;
import com.ggec.earbuds.domain.device.model.SavedRecordItem;
import com.ggec.earbuds.domain.device.model.StreamAudioSessionState;
import com.ggec.earbuds.domain.device.model.SyncProgressState;
import com.ggec.earbuds.domain.device.port.RecordPort;
import com.ggec.earbuds.domain.device.record.RecordFailure;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * CG01 Slice 1 has no recording feature. This port is an explicit "unsupported" endpoint:
 * every operation ends with {@link RecordFailure#NOT_CONNECTED} or {@link RecordFailure#UNSUPPORTED},
 * never a fake success. Real record/media commands arrive in a later slice.
 */
public final class CgEmptyRecordPort implements RecordPort {

    @Override
    public void startStreamRecord(@NonNull StreamRecordObserver observer) {
        observer.onError(RecordFailure.UNSUPPORTED);
    }

    @Override
    public void startStreamAudio(@NonNull StreamAudioObserver observer) {
        observer.onError(RecordFailure.UNSUPPORTED);
    }

    @Override
    public void stopStreamRecord(@NonNull Consumer<RecordOutcome> onComplete) {
        onComplete.accept(RecordOutcome.failed(RecordFailure.NOT_CONNECTED));
    }

    @Override
    public boolean isStreamRecording() {
        return false;
    }

    @Override
    public void startDeviceRecord(@NonNull Consumer<RecordOutcome> onComplete) {
        onComplete.accept(RecordOutcome.failed(RecordFailure.UNSUPPORTED));
    }

    @Override
    public void stopDeviceRecord(@NonNull Consumer<RecordOutcome> onComplete) {
        onComplete.accept(RecordOutcome.failed(RecordFailure.NOT_CONNECTED));
    }

    @Override
    public void refreshDeviceRecords(@NonNull Consumer<RecordOutcome> onComplete) {
        onComplete.accept(RecordOutcome.failed(RecordFailure.UNSUPPORTED));
    }

    @Override
    public void syncDeviceRecord(@NonNull String fileId, @NonNull SyncProgressObserver observer) {
        observer.onError(RecordFailure.UNSUPPORTED);
    }

    @Override
    public void cancelSyncDeviceRecord(@NonNull Consumer<RecordOutcome> onComplete) {
        onComplete.accept(RecordOutcome.failed(RecordFailure.NOT_CONNECTED));
    }

    @Override
    public void deleteDeviceRecord(@NonNull String fileId,
                                   @NonNull Consumer<RecordOutcome> onComplete) {
        onComplete.accept(RecordOutcome.failed(RecordFailure.UNSUPPORTED));
    }

    @NonNull
    @Override
    public List<SavedRecordItem> listLocalSavedFiles() {
        return List.of();
    }

    @NonNull
    @Override
    public RecordOutcome deleteLocalSavedFile(@NonNull String filePath) {
        return RecordOutcome.failed(RecordFailure.UNSUPPORTED);
    }

    @NonNull
    @Override
    public Set<RecordMode> supportedModes() {
        return Set.of();
    }
}
