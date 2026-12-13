/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors may
 *   be used to endorse or promote products derived from this software without
 *   specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.opengl;

import com.jme3.renderer.rgi.RGICommandList.RecordingStatus;
import com.jme3.renderer.rgi.RGICommandList.State;
import com.jme3.renderer.rgi.RGIProfilingQuery;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Bounded producer handles and device-owned elapsed-time query measurements.
 * This helper performs no command recording and creates no thread. Native IDs
 * never leave the device side. Every measurement is a distinct retained resource,
 * including when the same virtual task is measured again after a ready result.
 * The host must register/retain the ticket before publishing its typed begin/end
 * commands and retire it after recording the end. Only a retention destructor
 * proving that CPU/GPU holds are gone may call {@link #destroy(Measurement)}.
 * Deleting virtual task IDs closes producer access but preserves sealed work.
 * Failed/unpublished captures also need retirement; capacity never grows silently.
 *
 * <p>Producer polling and result reads never call the bridge or wait for GPU
 * work. Device polling checks availability before reading. The shared context's
 * elapsed-time query owner must reject overlap with other sessions/direct users.
 * The bridge's disjoint check must participate in one context-wide GLES timing
 * epoch service: an independent destructive read would hide a discontinuity
 * from other clients. Desktop GL bridges return false. A reported discontinuity
 * invalidates completed and pending tickets, not only the next result.</p>
 *
 * <p>Task and live-measurement limits are independent. IDs are monotonically
 * allocated and never recycled; exhausting the positive int namespace rejects
 * generation. Native queries are deleted only after successful end/retirement;
 * deletion failure retains ownership and capacity for retry. Context loss
 * invalidates all results and abandons native IDs without issuing GL calls.
 * A new context requires a new helper. This is an internal integration contract,
 * not an enabled recording path; existing direct profiling remains unchanged.</p>
 *
 * <pre>{@code
 * // 第一步：设备创建 bridge，并安全发布只含能力快照与线程归属的 helper。
 * LegacyProfilingQueries timers = new LegacyProfilingQueries(
 *         gameThread, rgiThread, bridge, timerSupported, 4096, 8192);
 * // 第二步：生产线程创建虚拟 ID，保存本批稳定状态并录制有类型的 begin/end。
 * int id = timers.generateTasks(1)[0];
 * Measurement measurement = timers.start(id, list.getRecordingStatus());
 * // 宿主注册 measurement 到 retention，再将它写入 typed begin 命令。
 * timers.stop(list.getRecordingStatus());
 * // typed end 使用同一 measurement；宿主随后 retire，保留已有 CPU/GPU holds。
 * // 第三步：设备按原命令顺序调用 begin/end，帧末非阻塞 poll。
 * timers.begin(measurement);
 * timers.end(measurement);
 * timers.poll();
 * // 第四步：生产线程只读取已发布结果，未知/未完成结果不会隐式等待。
 * if (timers.isReady(id)) {
 *     long nanoseconds = timers.time(id);
 * }
 * // 第五步：deleteTasks 返回尚存票据，宿主退休它们；实际删除只走 destroy。
 * for (Measurement retired : timers.deleteTasks(id)) {
 *     retention.retireSnapshotVersion(retired);
 * }
 * }</pre>
 */
final class LegacyProfilingQueries {
    /** Restricted device bridge; every invocation is on the declared device thread. */
    interface Bridge {
        int create();
        void begin(int query);
        void end();
        boolean available(int query);
        long time(int query);
        void delete(int query);
        boolean consumeDisjoint();
    }

    private enum Phase { RESERVED, BEGUN, ENDED, READY }

    private static final class Task {
        Measurement latest;
        boolean closed;
    }

    static final class Measurement implements RGIProfilingQuery {
        final LegacyProfilingQueries owner;
        private final Task task;
        private final RecordingStatus beginStatus;
        private RecordingStatus endStatus;
        private Phase phase = Phase.RESERVED;
        private String invalid;
        private int query;
        private long nanoseconds;
        private boolean released;
        private boolean retirementRequested;
        private boolean disjoint;

        private Measurement(LegacyProfilingQueries owner, Task task, RecordingStatus status) {
            this.owner = owner;
            this.task = task;
            beginStatus = status;
        }
    }

    private final Object monitor = new Object();
    private final Thread producer;
    private final Thread device;
    private final Bridge bridge;
    private final boolean supported;
    private final int maximumTasks;
    private final int maximumMeasurements;
    private final Map<Integer, Task> tasks = new HashMap<>();
    private final IdentityHashMap<Measurement, Boolean> measurements = new IdentityHashMap<>();
    private long nextId = 1;
    private Measurement producerActive;
    private Measurement deviceActive;
    private boolean lost;
    private boolean producerClosed;
    private boolean deviceBusy;
    private long disjointSerial;
    private long producerDisjointSerial;

    LegacyProfilingQueries(Thread producer, Thread device, Bridge bridge, boolean supported,
            int maximumTasks, int maximumMeasurements) {
        this.producer = Objects.requireNonNull(producer, "producer");
        this.device = Objects.requireNonNull(device, "device");
        this.bridge = Objects.requireNonNull(bridge, "bridge");
        if (maximumTasks < 1 || maximumMeasurements < 1) {
            throw new IllegalArgumentException("Positive profiling capacities are required");
        }
        this.supported = supported;
        this.maximumTasks = maximumTasks;
        this.maximumMeasurements = maximumMeasurements;
    }

    private void checkProducer() {
        if (Thread.currentThread() != producer) {
            throw new IllegalStateException("Profiling handles belong to their producer");
        }
        if (Thread.currentThread() == device && deviceBusy) {
            throw new IllegalStateException("Profiling bridge callbacks cannot reenter producer operations");
        }
        if (lost || producerClosed) {
            throw new IllegalStateException("Profiling producer is closed or its context was lost");
        }
        if (!supported) {
            throw new UnsupportedOperationException("GPU timer queries are unsupported");
        }
    }

    int[] generateTasks(int count) {
        synchronized (monitor) {
            checkProducer();
            if (count < 0 || count > maximumTasks - tasks.size() || count > Integer.MAX_VALUE - nextId + 1) {
                throw new IllegalArgumentException("Profiling task capacity exhausted");
            }
            int[] ids = new int[count];
            for (int i = 0; i < count; i++) {
                ids[i] = (int) nextId++;
                tasks.put(ids[i], new Task());
            }
            return ids;
        }
    }

    Measurement start(int id, RecordingStatus status) {
        synchronized (monitor) {
            checkProducer();
            requireRecording(status);
            Task task = task(id);
            if (producerActive != null) {
                throw new IllegalStateException("Elapsed-time queries cannot nest");
            }
            if (task.latest != null) {
                if (!task.latest.disjoint) {
                    validate(task.latest);
                } else if (cancelled(task.latest.beginStatus)
                        || task.latest.endStatus != null && cancelled(task.latest.endStatus)) {
                    throw new IllegalStateException("Profiling recording was cancelled or failed");
                }
                if (!task.latest.disjoint && task.latest.phase != Phase.READY) {
                    throw new IllegalStateException("The previous measurement is still pending");
                }
            }
            if (measurements.size() >= maximumMeasurements) {
                throw new IllegalStateException("Profiling measurement capacity exhausted; retire completed work");
            }
            Measurement measurement = new Measurement(this, task, status);
            measurements.put(measurement, Boolean.TRUE);
            task.latest = measurement;
            producerActive = measurement;
            return measurement;
        }
    }

    Measurement stop(RecordingStatus status) {
        synchronized (monitor) {
            checkProducer();
            requireRecording(status);
            Measurement measurement = producerActive;
            if (measurement != null) {
                measurement.endStatus = status;
                producerActive = null;
            }
            return measurement;
        }
    }

    boolean isActive() {
        synchronized (monitor) {
            checkProducer();
            return producerActive != null;
        }
    }

    boolean isReady(int id) {
        synchronized (monitor) {
            checkProducer();
            Measurement measurement = task(id).latest;
            if (measurement == null) {
                return false;
            }
            validate(measurement);
            return measurement.phase == Phase.READY;
        }
    }

    long time(int id) {
        synchronized (monitor) {
            checkProducer();
            Measurement measurement = task(id).latest;
            if (measurement == null) {
                throw new IllegalStateException("No measurement was submitted");
            }
            validate(measurement);
            if (measurement.phase != Phase.READY) {
                throw new IllegalStateException("Profiling result is still pending");
            }
            return measurement.nanoseconds;
        }
    }

    boolean consumeDisjoint() {
        synchronized (monitor) {
            checkProducer();
            boolean changed = producerDisjointSerial != disjointSerial;
            producerDisjointSerial = disjointSerial;
            return changed;
        }
    }

    Measurement[] deleteTasks(int... ids) {
        synchronized (monitor) {
            checkProducer();
            Objects.requireNonNull(ids, "ids");
            for (int id : ids) {
                Task task = tasks.get(id);
                if (producerActive != null && producerActive.task == task) {
                    throw new IllegalStateException("Stop an active profiling task before deleting it");
                }
            }
            IdentityHashMap<Task, Boolean> removed = new IdentityHashMap<>();
            for (int id : ids) {
                Task task = tasks.remove(id);
                if (task != null) {
                    task.closed = true;
                    removed.put(task, Boolean.TRUE);
                }
            }
            ArrayList<Measurement> retired = new ArrayList<>();
            for (Measurement measurement : measurements.keySet()) {
                if (removed.containsKey(measurement.task)) {
                    retired.add(measurement);
                }
            }
            return retired.toArray(new Measurement[0]);
        }
    }

    /** Seals producer handles; the caller must retire returned live tickets. */
    Measurement[] closeProducer() {
        synchronized (monitor) {
            if (Thread.currentThread() != producer || Thread.currentThread() == device && deviceBusy) {
                throw new IllegalStateException("Profiling close belongs to its idle producer");
            }
            if (producerClosed) {
                return new Measurement[0];
            }
            if (!lost && producerActive != null && !cancelled(producerActive.beginStatus)) {
                throw new IllegalStateException("Stop profiling before closing the producer");
            }
            producerClosed = true;
            producerActive = null;
            for (Task task : tasks.values()) {
                task.closed = true;
            }
            tasks.clear();
            return measurements.keySet().toArray(new Measurement[0]);
        }
    }

    private Task task(int id) {
        Task task = tasks.get(id);
        if (task == null) {
            throw new IllegalArgumentException("Unknown or deleted virtual profiling task");
        }
        return task;
    }

    private static void requireRecording(RecordingStatus status) {
        if (status == null || status.getState() != State.RECORDING) {
            throw new IllegalArgumentException("Profiling commands require an active recording status");
        }
    }

    private void validate(Measurement measurement) {
        if (measurement.owner != this) {
            throw new IllegalArgumentException("Foreign profiling measurement");
        }
        if (lost || measurement.invalid != null) {
            throw new IllegalStateException(measurement.invalid == null ? "Profiling context was lost" : measurement.invalid);
        }
        if (cancelled(measurement.beginStatus) || measurement.endStatus != null && cancelled(measurement.endStatus)) {
            throw new IllegalStateException("Profiling recording was cancelled or failed");
        }
    }

    private static boolean cancelled(RecordingStatus status) {
        return status.getState() == State.EMPTY || status.getState() == State.FAILED;
    }

    private void enterDevice() {
        synchronized (monitor) {
            if (Thread.currentThread() != device || deviceBusy) {
                throw new IllegalStateException("Profiling queries require their idle device owner");
            }
            deviceBusy = true;
        }
    }

    private void leaveDevice() {
        synchronized (monitor) {
            deviceBusy = false;
        }
    }

    private void requireLiveTicket(Measurement measurement) {
        validate(Objects.requireNonNull(measurement, "measurement"));
        if (measurement.released || !measurements.containsKey(measurement)) {
            throw new IllegalStateException("Profiling measurement was already destroyed");
        }
    }

    void begin(Measurement measurement) {
        enterDevice();
        try {
            synchronized (monitor) {
                requireLiveTicket(measurement);
                if (deviceActive != null || measurement.phase != Phase.RESERVED) {
                    throw new IllegalStateException("Overlapping or repeated device profiling begin");
                }
            }
            int query = bridge.create();
            if (query <= 0) {
                throw new IllegalStateException("Device returned an invalid profiling query");
            }
            synchronized (monitor) {
                measurement.query = query;
                deviceActive = measurement;
            }
            try {
                bridge.begin(query);
            } catch (RuntimeException | Error failure) {
                synchronized (monitor) {
                    measurement.invalid = "Native profiling begin failed";
                }
                try {
                    endActive(measurement);
                } catch (RuntimeException | Error cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
            synchronized (monitor) {
                measurement.phase = Phase.BEGUN;
            }
        } finally {
            leaveDevice();
        }
    }

    void end(Measurement measurement) {
        enterDevice();
        try {
            synchronized (monitor) {
                if (measurement == null || measurement.owner != this || deviceActive != measurement
                        || measurement.endStatus == null) {
                    throw new IllegalStateException("Device profiling end does not match its recorded begin");
                }
            }
            try {
                endActive(measurement);
            } catch (RuntimeException | Error failure) {
                synchronized (monitor) {
                    measurement.invalid = "Native profiling end failed";
                }
                throw failure;
            }
            synchronized (monitor) {
                measurement.phase = Phase.ENDED;
            }
        } finally {
            leaveDevice();
        }
    }

    private void endActive(Measurement measurement) {
        bridge.end();
        synchronized (monitor) {
            if (deviceActive == measurement) {
                deviceActive = null;
            }
        }
    }

    /** Device-only nonblocking result publication; no bridge callback holds the metadata monitor. */
    void poll() {
        enterDevice();
        try {
            synchronized (monitor) {
                if (lost || !supported) {
                    return;
                }
            }
            checkDisjoint();
            Measurement[] pending;
            synchronized (monitor) {
                pending = measurements.keySet().toArray(new Measurement[0]);
            }
            for (Measurement measurement : pending) {
                boolean queryResult;
                boolean stopFailedQuery;
                synchronized (monitor) {
                    boolean cancelledRecording = cancelled(measurement.beginStatus)
                            || measurement.endStatus != null && cancelled(measurement.endStatus);
                    if (cancelledRecording) {
                        measurement.invalid = "Profiling recording was cancelled or failed";
                    }
                    queryResult = measurement.phase == Phase.ENDED && measurement.invalid == null;
                    stopFailedQuery = deviceActive == measurement && (cancelledRecording
                            || measurement.invalid != null && !measurement.disjoint);
                }
                if (stopFailedQuery) {
                    endActive(measurement);
                    synchronized (monitor) {
                        measurement.phase = Phase.ENDED;
                    }
                }
                if (queryResult) {
                    try {
                        if (bridge.available(measurement.query)) {
                            long result = bridge.time(measurement.query);
                            if (result < 0) {
                                throw new IllegalStateException("Negative GPU elapsed time");
                            }
                            synchronized (monitor) {
                                measurement.nanoseconds = result;
                                measurement.phase = Phase.READY;
                            }
                        }
                    } catch (RuntimeException | Error failure) {
                        synchronized (monitor) {
                            measurement.invalid = "Native profiling result query failed";
                        }
                        throw failure;
                    }
                }
            }
            checkDisjoint();
            for (Measurement measurement : pending) {
                if (measurement.retirementRequested) {
                    finishDestroy(measurement);
                }
            }
        } finally {
            leaveDevice();
        }
    }

    private void checkDisjoint() {
        if (bridge.consumeDisjoint()) {
            synchronized (monitor) {
                disjointSerial++;
                for (Measurement measurement : measurements.keySet()) {
                    measurement.invalid = "GPU timer clock became disjoint";
                    measurement.disjoint = true;
                }
                // Released query tickets may still be the latest published value.
                for (Task task : tasks.values()) {
                    if (task.latest != null) {
                        task.latest.invalid = "GPU timer clock became disjoint";
                        task.latest.disjoint = true;
                    }
                }
            }
        }
    }

    /**
     * Called only after CPU/GPU retention permits destruction. A normal ended
     * query whose result is not available remains owned and capacity-charged
     * until poll publishes its result and finishes deletion. A GPU fence alone
     * does not authorize discarding that result. Deleted tasks may discard it.
     */
    void destroy(Measurement measurement) {
        enterDevice();
        try {
            synchronized (monitor) {
                if (measurement == null || measurement.owner != this) {
                    throw new IllegalArgumentException("Foreign profiling measurement");
                }
                if (measurement.released) {
                    return;
                }
                measurement.retirementRequested = true;
            }
            finishDestroy(measurement);
        } finally {
            leaveDevice();
        }
    }

    private void finishDestroy(Measurement measurement) {
        boolean active;
        synchronized (monitor) {
            if (measurement.released) {
                return;
            }
            if (cancelled(measurement.beginStatus)
                    || measurement.endStatus != null && cancelled(measurement.endStatus)) {
                measurement.invalid = "Profiling recording was cancelled or failed";
            }
            if (!lost && !measurement.task.closed && measurement.invalid == null
                    && measurement.phase == Phase.ENDED) {
                return;
            }
            active = deviceActive == measurement;
        }
        if (active) {
            endActive(measurement);
        }
        if (measurement.query != 0) {
            bridge.delete(measurement.query);
            measurement.query = 0;
        }
        synchronized (monitor) {
            if (measurement.phase != Phase.READY && measurement.invalid == null) {
                measurement.invalid = "Profiling measurement retired before a result was published";
            }
            measurement.released = true;
            measurements.remove(measurement);
        }
    }

    /** Context-loss path: native names are forgotten, never deleted in the replacement context. */
    void abandonContext() {
        enterDevice();
        try {
            synchronized (monitor) {
                lost = true;
                deviceActive = null;
                producerActive = null;
                for (Measurement measurement : measurements.keySet()) {
                    measurement.invalid = "Profiling context was lost";
                    measurement.query = 0;
                }
            }
        } finally {
            leaveDevice();
        }
    }

    /** Final cleanup after producer handles have been sealed. */
    void finishDeviceCleanup() {
        Measurement[] pending;
        synchronized (monitor) {
            pending = measurements.keySet().toArray(new Measurement[0]);
        }
        for (Measurement measurement : pending) {
            destroy(measurement);
        }
    }

    int liveMeasurements() {
        synchronized (monitor) {
            return measurements.size();
        }
    }
}
