package com.yuki.yukihub.ethornell;

import android.util.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Ordered, append-only diagnostics. Only the worker touches files. */
final class EthornellLog implements AutoCloseable {
    private static final String TAG = "EthornellLog";
    private static final long BATCH_DELAY_MS = 50;
    private static final int BATCH_SIZE = 128;
    private static final int MAX_PENDING_APPENDS = 512;
    private static final int MAX_PENDING_CHARS = 1024 * 1024;
    private static final int MAX_PENDING_EXPORTS = 16;
    private static final int MAX_MESSAGE_CHARS = 16 * 1024;
    private static final int MAX_EXPORT_BYTES = 512 * 1024;
    private static final int MAX_ENGINE_LINES = 4000;
    private static final String TRUNCATED = "...(truncated)";
    // Activities can overlap during recreation and may share the public destination.
    // The lock is used only by workers, never by a caller enqueuing work.
    private static final Object PUBLIC_FILE_LOCK = new Object();

    interface ExportCallback {
        /** Called on the worker; text is empty when the target is absent or cannot be read. */
        void onExport(String text);
    }

    private interface Operation {}

    @FunctionalInterface
    private interface Export extends Operation {
        void run();
    }

    private static final class Append implements Operation {
        final long time;
        final String level;
        final String message;

        Append(long time, String level, String message) {
            this.time = time;
            this.level = level;
            this.message = message;
        }

        int chars() {
            return message.length() + (level == null ? 0 : level.length());
        }
    }

    private static final class Snapshot {
        final long fileSize;
        final boolean truncated;
        final String text;

        Snapshot(long fileSize, boolean truncated, String text) {
            this.fileSize = fileSize;
            this.truncated = truncated;
            this.text = text;
        }
    }

    private final Object queueLock = new Object();
    private final ArrayDeque<Operation> queue = new ArrayDeque<>();
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1, r -> {
        Thread thread = new Thread(r, "ethornell-log");
        thread.setDaemon(true);
        return thread;
    });
    private final Supplier<File> targetResolver;
    // The formatter is used exclusively on the worker.
    private final SimpleDateFormat dateFormat = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);
    private volatile File target;
    private boolean drainScheduled;
    private boolean closed;
    private int pendingAppends;
    private int pendingChars;
    private int pendingExports;
    private long dropped;

    EthornellLog(File target) {
        this.target = target;
        this.targetResolver = null;
    }

    /** A lazy resolver runs on the worker. A null result is retried on a later operation. */
    EthornellLog(Supplier<File> targetResolver) {
        this.targetResolver = Objects.requireNonNull(targetResolver);
    }

    /** Returns the known destination, or null if there is not one yet. Does not resolve it. */
    File getTarget() {
        return target;
    }

    boolean append(String message) {
        return append(null, message);
    }

    /** Queues a timestamped record. Returns false if closed or the append backlog is full. */
    boolean append(String level, String message) {
        Append entry = new Append(System.currentTimeMillis(), level == null ? null : limit(level, 128),
                limit(message == null ? "" : message, MAX_MESSAGE_CHARS));
        synchronized (queueLock) {
            if (closed) return false;
            if (pendingAppends >= MAX_PENDING_APPENDS || pendingChars + entry.chars() > MAX_PENDING_CHARS) {
                dropped++;
                return false;
            }
            queue.addLast(entry);
            pendingAppends++;
            pendingChars += entry.chars();
            scheduleDrain(BATCH_DELAY_MS);
            return true;
        }
    }

    boolean export(ExportCallback callback) {
        return export(callback, null);
    }

    /** Takes a bounded snapshot of the public log after earlier queued work. No callbacks on rejection. */
    boolean export(ExportCallback callback, Runnable afterSnapshot) {
        Objects.requireNonNull(callback);
        return enqueueExport(() -> {
            String text = "";
            try {
                File file = resolveTarget();
                if (file != null) {
                    synchronized (PUBLIC_FILE_LOCK) {
                        Snapshot snapshot = readSnapshot(file, true);
                        if (snapshot != null) text = snapshot.text;
                    }
                }
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "Could not export public log", e);
            } finally {
                runContinuation(afterSnapshot);
            }
            callback.onExport(text);
        });
    }

    boolean appendEngineLog(File source, String reason) {
        return appendEngineLog(source, reason, null);
    }

    /**
     * Exports the native log into the public log, preserving FIFO ordering with appends.
     * On acceptance, afterSnapshot runs on the worker once the bounded native snapshot is
     * captured and the source is closed (including when missing/unreadable), before writing
     * it to the public log. It may hand off a native launch that will truncate the source;
     * do not run slow work directly in the continuation. No callback runs on rejection.
     */
    boolean appendEngineLog(File source, String reason, Runnable afterSnapshot) {
        long time = System.currentTimeMillis();
        String label = limit(reason == null ? "" : reason, 128);
        return enqueueExport(() -> {
            Snapshot snapshot = null;
            try {
                if (source != null) snapshot = readSnapshot(source, false);
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "Could not read native log: " + source, e);
            } finally {
                runContinuation(afterSnapshot);
            }
            if (snapshot != null) writeEngineSnapshot(snapshot, label, time);
        });
    }

    /** Rejects new work; drains accepted work without waiting on the calling thread. */
    @Override
    public void close() {
        synchronized (queueLock) {
            if (closed) return;
            closed = true;
            worker.shutdown(); // A previously scheduled drain still runs after shutdown.
        }
    }

    private boolean enqueueExport(Export export) {
        synchronized (queueLock) {
            if (closed || pendingExports >= MAX_PENDING_EXPORTS) return false;
            queue.addLast(export);
            pendingExports++;
            scheduleDrain(0);
            return true;
        }
    }

    // Caller holds queueLock. Only one drain may be scheduled or running at a time.
    private void scheduleDrain(long delayMs) {
        if (drainScheduled) return;
        drainScheduled = true;
        worker.schedule(this::drain, delayMs, TimeUnit.MILLISECONDS);
    }

    private void drain() {
        List<Append> batch = new ArrayList<>(BATCH_SIZE);
        while (true) {
            Export export = null;
            long droppedCount;
            synchronized (queueLock) {
                droppedCount = dropped;
                dropped = 0;
                if (queue.isEmpty()) {
                    drainScheduled = false;
                } else if (queue.peekFirst() instanceof Append) {
                    while (batch.size() < BATCH_SIZE && queue.peekFirst() instanceof Append) {
                        Append entry = (Append) queue.removeFirst();
                        batch.add(entry);
                        pendingAppends--;
                        pendingChars -= entry.chars();
                    }
                } else {
                    export = (Export) queue.removeFirst();
                    pendingExports--;
                }
            }
            if (droppedCount != 0) Log.w(TAG, "Dropped " + droppedCount + " queued log records");
            if (!batch.isEmpty()) {
                writeAppends(batch);
                batch.clear();
            } else if (export != null) {
                try {
                    export.run();
                } catch (RuntimeException e) {
                    Log.w(TAG, "Log export callback failed", e);
                }
            } else {
                return;
            }
        }
    }

    private File resolveTarget() {
        File file = target;
        if (file == null && targetResolver != null) {
            file = targetResolver.get();
            target = file;
        }
        return file;
    }

    private void writeAppends(List<Append> batch) {
        try {
            File file = resolveTarget();
            if (file == null) return;
            synchronized (PUBLIC_FILE_LOCK) {
                try (BufferedWriter writer = openAppend(file)) {
                    for (Append entry : batch) {
                        String stamp = dateFormat.format(new Date(entry.time));
                        writeRecord(writer, stamp, entry.level, entry.message);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Could not append public log: " + target, e);
        }
    }

    private void writeEngineSnapshot(Snapshot snapshot, String reason, long time) {
        try {
            File file = resolveTarget();
            if (file == null) return;
            String stamp = dateFormat.format(new Date(time));
            synchronized (PUBLIC_FILE_LOCK) {
                try (BufferedWriter writer = openAppend(file);
                     BufferedReader reader = new BufferedReader(new StringReader(snapshot.text))) {
                    writeRecord(writer, stamp, "ENGINE", "--- engine.log reason=" + reason
                            + " size=" + snapshot.fileSize + " ---");
                    String line;
                    int count = 0;
                    while (count < MAX_ENGINE_LINES && (line = reader.readLine()) != null) {
                        writeRecord(writer, stamp, "ENGINE", line);
                        count++;
                    }
                    if (snapshot.truncated || (count == MAX_ENGINE_LINES && reader.read() != -1)) {
                        writeRecord(writer, stamp, "ENGINE", TRUNCATED);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Could not append native log: " + target, e);
        }
    }

    private static BufferedWriter openAppend(File file) throws IOException {
        return new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file, true), StandardCharsets.UTF_8));
    }

    private static void writeRecord(BufferedWriter writer, String stamp, String level, String message)
            throws IOException {
        int start = 0;
        while (true) {
            int newline = message.indexOf('\n', start);
            int end = newline < 0 ? message.length() : newline;
            writer.write(stamp);
            if (level != null) {
                writer.write(" [");
                writer.write(level);
                writer.write(']');
            }
            writer.write(' ');
            writer.write(message, start, end - start);
            writer.write('\n');
            if (newline < 0) return;
            start = newline + 1;
        }
    }

    private static Snapshot readSnapshot(File file, boolean tail) throws IOException {
        if (!file.isFile()) return null;
        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            long size = input.length();
            boolean truncated = size > MAX_EXPORT_BYTES;
            byte[] bytes = new byte[(int) Math.min(size, MAX_EXPORT_BYTES)];
            if (tail && truncated) input.seek(size - bytes.length);
            int length = 0;
            while (length < bytes.length) {
                int count = input.read(bytes, length, bytes.length - length);
                if (count <= 0) break;
                length += count;
            }
            int offset = 0;
            if (truncated && tail) {
                // Prefer whole lines when the snapshot starts mid-record.
                for (int i = 0; i + 1 < length; i++) {
                    if (bytes[i] == '\n') {
                        offset = i + 1;
                        break;
                    }
                }
            }
            String text = new String(bytes, offset, length - offset, StandardCharsets.UTF_8);
            if (truncated && tail) text = TRUNCATED + '\n' + text;
            return new Snapshot(size, truncated || length < bytes.length, text);
        } catch (FileNotFoundException e) {
            if (!file.exists()) return null;
            throw e;
        }
    }

    private static String limit(String value, int maxChars) {
        if (value.length() <= maxChars) return value;
        int end = maxChars - TRUNCATED.length();
        if (Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end) + TRUNCATED;
    }

    private static void runContinuation(Runnable continuation) {
        if (continuation == null) return;
        try {
            continuation.run();
        } catch (RuntimeException e) {
            Log.w(TAG, "Log snapshot continuation failed", e);
        }
    }
}
