package com.yovo.biz_agent.internal.kernel.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.workflow.WorkflowCheckpoint;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 持久化工作流检查点存储（按 {@code (runId, superstep)} 索引全量历史检查点）。
 * 提供纯 Java 内存实现与原子文件落盘实现，支撑进程崩溃恢复与时间旅行重放。
 */
public interface DurableWorkflowCheckpointStore {

    void save(@NonNull WorkflowCheckpoint checkpoint);

    @Nullable
    WorkflowCheckpoint loadLatest(@NonNull String runId);

    @Nullable
    WorkflowCheckpoint loadAtSuperstep(@NonNull String runId, int superstep);

    @NonNull
    List<WorkflowCheckpoint> listHistory(@NonNull String runId);

    @NonNull
    List<WorkflowCheckpoint> listRuns();

    void deleteRun(@NonNull String runId);

    @NonNull
    static DurableWorkflowCheckpointStore inMemory() {
        return new InMemoryStore(new TypedJsonCheckpointCodec());
    }

    @NonNull
    static DurableWorkflowCheckpointStore inMemory(@NonNull TypedJsonCheckpointCodec codec) {
        return new InMemoryStore(codec);
    }

    @NonNull
    static DurableWorkflowCheckpointStore atomicFile(@NonNull Path rootDir) {
        return new AtomicFileStore(rootDir, new TypedJsonCheckpointCodec());
    }

    @NonNull
    static DurableWorkflowCheckpointStore atomicFile(
            @NonNull Path rootDir,
            @NonNull TypedJsonCheckpointCodec codec) {
        return new AtomicFileStore(rootDir, codec);
    }

    /** 内存实现：通过 TypedJsonCheckpointCodec 序列化存储，确保与磁盘行为完全一致。 */
    final class InMemoryStore implements DurableWorkflowCheckpointStore {

        private final TypedJsonCheckpointCodec codec;
        private final ConcurrentHashMap<String, ConcurrentSkipListMap<Integer, String>> store =
                new ConcurrentHashMap<>();

        public InMemoryStore(@NonNull TypedJsonCheckpointCodec codec) {
            this.codec = Objects.requireNonNull(codec, "codec");
        }

        @Override
        public void save(@NonNull WorkflowCheckpoint checkpoint) {
            Objects.requireNonNull(checkpoint, "checkpoint");
            String encoded = codec.encodeCheckpoint(checkpoint);
            store.computeIfAbsent(checkpoint.runId(), k -> new ConcurrentSkipListMap<>())
                    .put(checkpoint.superstep(), encoded);
        }

        @Nullable
        @Override
        public WorkflowCheckpoint loadLatest(@NonNull String runId) {
            ConcurrentSkipListMap<Integer, String> history = store.get(Objects.requireNonNull(runId, "runId"));
            if (history == null || history.isEmpty()) {
                return null;
            }
            Map.Entry<Integer, String> last = history.lastEntry();
            return last == null ? null : codec.decodeCheckpoint(last.getValue());
        }

        @Nullable
        @Override
        public WorkflowCheckpoint loadAtSuperstep(@NonNull String runId, int superstep) {
            ConcurrentSkipListMap<Integer, String> history = store.get(Objects.requireNonNull(runId, "runId"));
            if (history == null) {
                return null;
            }
            String raw = history.get(superstep);
            return raw == null ? null : codec.decodeCheckpoint(raw);
        }

        @NonNull
        @Override
        public List<WorkflowCheckpoint> listHistory(@NonNull String runId) {
            ConcurrentSkipListMap<Integer, String> history = store.get(Objects.requireNonNull(runId, "runId"));
            if (history == null || history.isEmpty()) {
                return List.of();
            }
            List<WorkflowCheckpoint> out = new ArrayList<>(history.size());
            for (String raw : history.values()) {
                out.add(codec.decodeCheckpoint(raw));
            }
            return List.copyOf(out);
        }

        @NonNull
        @Override
        public List<WorkflowCheckpoint> listRuns() {
            List<WorkflowCheckpoint> latest = new ArrayList<>();
            for (ConcurrentSkipListMap<Integer, String> history : store.values()) {
                Map.Entry<Integer, String> last = history.lastEntry();
                if (last != null) {
                    latest.add(codec.decodeCheckpoint(last.getValue()));
                }
            }
            latest.sort(Comparator.comparingLong(WorkflowCheckpoint::updatedAtMs).reversed()
                    .thenComparing(WorkflowCheckpoint::runId));
            return List.copyOf(latest);
        }

        @Override
        public void deleteRun(@NonNull String runId) {
            store.remove(Objects.requireNonNull(runId, "runId"));
        }
    }

    /** 纯 Java 原子文件落盘实现：按 {@code <rootDir>/<runId>/step_000001.json} 写入临时文件后原子替换。 */
    final class AtomicFileStore implements DurableWorkflowCheckpointStore {

        private static final Pattern STEP_FILE_PATTERN = Pattern.compile("^step_(\\d+)\\.json$");

        private final Path rootDir;
        private final TypedJsonCheckpointCodec codec;
        private final ConcurrentHashMap<String, Object> runLocks = new ConcurrentHashMap<>();

        public AtomicFileStore(@NonNull Path rootDir, @NonNull TypedJsonCheckpointCodec codec) {
            this.rootDir = Objects.requireNonNull(rootDir, "rootDir").toAbsolutePath().normalize();
            this.codec = Objects.requireNonNull(codec, "codec");
        }

        @Override
        public void save(@NonNull WorkflowCheckpoint checkpoint) {
            Objects.requireNonNull(checkpoint, "checkpoint");
            String runId = validateRunId(checkpoint.runId());
            String json = codec.encodeCheckpoint(checkpoint);
            Object lock = runLocks.computeIfAbsent(runId, k -> new Object());
            synchronized (lock) {
                Path runDir = runDirectory(runId);
                try {
                    Files.createDirectories(runDir);
                    Path target = stepFile(runDir, checkpoint.superstep());
                    Path temp = runDir.resolve(target.getFileName().toString()
                            + "." + UUID.randomUUID().toString().replace("-", "") + ".tmp");
                    Files.write(temp, json.getBytes(StandardCharsets.UTF_8));
                    try {
                        Files.move(temp, target,
                                StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException ex) {
                        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException ex) {
                    throw new UncheckedIOException(
                            "Failed to atomically persist workflow checkpoint runId="
                                    + runId + " superstep=" + checkpoint.superstep(), ex);
                }
            }
        }

        @Nullable
        @Override
        public WorkflowCheckpoint loadLatest(@NonNull String runId) {
            String safeId = validateRunId(runId);
            Object lock = runLocks.computeIfAbsent(safeId, k -> new Object());
            synchronized (lock) {
                Path runDir = runDirectory(safeId);
                if (!Files.isDirectory(runDir)) {
                    return null;
                }
                Path latestFile = null;
                int maxStep = Integer.MIN_VALUE;
                try (Stream<Path> files = Files.list(runDir)) {
                    for (Path file : files.toList()) {
                        String name = file.getFileName().toString();
                        Matcher m = STEP_FILE_PATTERN.matcher(name);
                        if (m.matches()) {
                            int step = Integer.parseInt(m.group(1));
                            if (step > maxStep) {
                                maxStep = step;
                                latestFile = file;
                            }
                        }
                    }
                    if (latestFile == null) {
                        return null;
                    }
                    return codec.decodeCheckpoint(new String(Files.readAllBytes(latestFile), StandardCharsets.UTF_8));
                } catch (IOException ex) {
                    throw new UncheckedIOException("Failed to load latest checkpoint for runId=" + safeId, ex);
                }
            }
        }

        @Nullable
        @Override
        public WorkflowCheckpoint loadAtSuperstep(@NonNull String runId, int superstep) {
            if (superstep < 0) {
                return null;
            }
            String safeId = validateRunId(runId);
            Object lock = runLocks.computeIfAbsent(safeId, k -> new Object());
            synchronized (lock) {
                Path target = stepFile(runDirectory(safeId), superstep);
                if (!Files.isRegularFile(target)) {
                    return null;
                }
                try {
                    return codec.decodeCheckpoint(new String(Files.readAllBytes(target), StandardCharsets.UTF_8));
                } catch (IOException ex) {
                    throw new UncheckedIOException(
                            "Failed to load checkpoint runId=" + safeId + " superstep=" + superstep, ex);
                }
            }
        }

        @NonNull
        @Override
        public List<WorkflowCheckpoint> listHistory(@NonNull String runId) {
            String safeId = validateRunId(runId);
            Object lock = runLocks.computeIfAbsent(safeId, k -> new Object());
            synchronized (lock) {
                Path runDir = runDirectory(safeId);
                if (!Files.isDirectory(runDir)) {
                    return List.of();
                }
                List<Map.Entry<Integer, Path>> steps = new ArrayList<>();
                try (Stream<Path> files = Files.list(runDir)) {
                    for (Path file : files.toList()) {
                        Matcher m = STEP_FILE_PATTERN.matcher(file.getFileName().toString());
                        if (m.matches()) {
                            steps.add(Map.entry(Integer.parseInt(m.group(1)), file));
                        }
                    }
                    steps.sort(Comparator.comparingInt(Map.Entry::getKey));
                    List<WorkflowCheckpoint> result = new ArrayList<>(steps.size());
                    for (Map.Entry<Integer, Path> entry : steps) {
                        result.add(codec.decodeCheckpoint(new String(Files.readAllBytes(entry.getValue()), StandardCharsets.UTF_8)));
                    }
                    return List.copyOf(result);
                } catch (IOException ex) {
                    throw new UncheckedIOException("Failed to list checkpoint history for runId=" + safeId, ex);
                }
            }
        }

        @NonNull
        @Override
        public List<WorkflowCheckpoint> listRuns() {
            if (!Files.isDirectory(rootDir)) {
                return List.of();
            }
            List<WorkflowCheckpoint> runs = new ArrayList<>();
            try (Stream<Path> dirs = Files.list(rootDir)) {
                for (Path dir : dirs.toList()) {
                    if (Files.isDirectory(dir)) {
                        String dirName = dir.getFileName().toString();
                        WorkflowCheckpoint latest = loadLatest(dirName);
                        if (latest != null) {
                            runs.add(latest);
                        }
                    }
                }
            } catch (IOException ex) {
                throw new UncheckedIOException("Failed to list workflow runs in " + rootDir, ex);
            }
            runs.sort(Comparator.comparingLong(WorkflowCheckpoint::updatedAtMs).reversed()
                    .thenComparing(WorkflowCheckpoint::runId));
            return List.copyOf(runs);
        }

        @Override
        public void deleteRun(@NonNull String runId) {
            String safeId = validateRunId(runId);
            Object lock = runLocks.computeIfAbsent(safeId, k -> new Object());
            synchronized (lock) {
                Path runDir = runDirectory(safeId);
                if (!Files.exists(runDir)) {
                    return;
                }
                try (Stream<Path> files = Files.walk(runDir)) {
                    List<Path> toDelete = files.sorted(Comparator.reverseOrder()).toList();
                    for (Path path : toDelete) {
                        Files.deleteIfExists(path);
                    }
                } catch (IOException ex) {
                    throw new UncheckedIOException("Failed to delete workflow runId=" + safeId, ex);
                }
            }
        }

        @NonNull
        private Path runDirectory(@NonNull String safeRunId) {
            Path resolved = rootDir.resolve(safeRunId).normalize();
            if (!resolved.startsWith(rootDir)) {
                throw new IllegalArgumentException("Invalid workflow runId path: " + safeRunId);
            }
            return resolved;
        }

        @NonNull
        private static Path stepFile(@NonNull Path runDir, int superstep) {
            return runDir.resolve(String.format(Locale.ROOT, "step_%06d.json", superstep));
        }

        @NonNull
        private static String validateRunId(@NonNull String runId) {
            Objects.requireNonNull(runId, "runId");
            if (runId.isBlank() || runId.contains("..") || runId.contains("/") || runId.contains("\\")) {
                throw new IllegalArgumentException("Invalid workflow runId: " + runId);
            }
            return runId;
        }
    }
}
