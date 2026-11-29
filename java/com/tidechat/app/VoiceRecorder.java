package com.tidechat.app;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * 麦克风录音器：固定 16 kHz / 单声道 / 16 bit PCM，停止时自己拼 44 字节 WAV 头，
 * 把文件写到应用缓存目录（{@code voice-<时间戳>.wav}），供 {@link AsrClient} 上传。
 *
 * <p>只做录音这一件事：不申请权限（调用方负责先拿到 RECORD_AUDIO）、不弹 UI、
 * 不上传。所有回调都切到主线程。录音在后台线程进行，{@link #start()} 立即返回。</p>
 *
 * <p>典型用法（长按说话、松手发送、上滑取消）：</p>
 * <pre>
 * recorder.setCallback(new VoiceRecorder.Callback() {
 *     public void onStarted() { ... }                       // 显示「正在录音」浮层
 *     public void onFinished(File wav, int ms) { ... }      // 松手后上传转文字
 *     public void onError(String msg) { Ui.toast(ctx, msg); }
 *     public void onCancelled() { ... }                     // 上滑取消，文件已丢弃
 * });
 * recorder.start();
 * // ... ACTION_UP: recorder.stop()   /   ACTION_CANCEL 或上滑越界: recorder.cancel()
 * </pre>
 */
public class VoiceRecorder {
    public interface Callback {
        /** 录音线程已真正开始采集（成功启动后回调一次）。 */
        void onStarted();

        /** 正常停止：写出 WAV 文件；durationMs 由实际 PCM 字节数算出。 */
        void onFinished(File wav, int durationMs);

        /** 录音失败（无权限、设备被占用、读取异常、写文件失败等）。 */
        void onError(String message);

        /** 上滑取消：已停止录音且没有留下文件。 */
        void onCancelled();
    }

    /** DeepSeek ASR 支持的采样率之一。 */
    public static final int SAMPLE_RATE = 16000;

    private static final int CHANNELS = 1;
    private static final int BITS_PER_SAMPLE = 16;
    /** buffer 下限：getMinBufferSize 偏小时给读循环留出足够空间。 */
    private static final int MIN_BUFFER_BYTES = 4096;
    /** 接口要求时长不超过 120 秒，到点自动停。 */
    private static final int MAX_DURATION_MS = 120_000;
    /** 接口要求文件不超过 8 MiB，到点自动停。 */
    private static final long MAX_WAV_BYTES = 8L * 1024 * 1024;
    /** 44 字节 WAV 头之外的 PCM 数据上限。 */
    private static final int MAX_PCM_BYTES = (int) (MAX_WAV_BYTES - 44);

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());

    /** 会话状态锁：只保护 sessionOpen / stopRequested / worker 的读写和启动跨线程竞争。 */
    private final Object lock = new Object();

    private volatile Callback callback;
    private AudioRecord record;
    private Thread worker;
    /** 实际使用的 buffer 字节数（getMinBufferSize 与 4096 取大者）。 */
    private int bufferSize = MIN_BUFFER_BYTES;

    /** 采集循环是否在跑（外部 isRecording 用）。 */
    private volatile boolean recording;
    /** 本次会话是否还没给出终态回调：防止重复 stop/cancel 造成重复回调。 */
    private volatile boolean sessionOpen;
    private volatile boolean stopRequested;
    private volatile boolean cancelled;
    private volatile long startedAt;
    private volatile long lastDurationMs;

    public VoiceRecorder(Context c) {
        Context app = c == null ? null : c.getApplicationContext();
        context = app != null ? app : c;
    }

    public void setCallback(Callback cb) {
        callback = cb;
    }

    /**
     * 开始录音：同步创建并启动 AudioRecord（失败时回调 onError 并返回 false），
     * 然后把采集循环丢到后台线程，立即返回。重复调用返回 false。
     */
    public boolean start() {
        synchronized (lock) {
            if (recording || sessionOpen) return false;

            int minBuffer = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            if (minBuffer <= 0) {
                postError("当前设备不支持 16 kHz 单声道录音");
                return false;
            }
            bufferSize = Math.max(minBuffer, MIN_BUFFER_BYTES);

            AudioRecord r;
            try {
                r = new AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize);
            } catch (SecurityException e) {
                postError("没有麦克风权限，请先在系统设置里允许录音");
                return false;
            } catch (Throwable t) {
                postError("麦克风初始化失败：" + describe(t));
                return false;
            }

            // 初始化后必须确认状态，否则 startRecording 会抛 IllegalStateException。
            if (r.getState() != AudioRecord.STATE_INITIALIZED) {
                releaseQuietly(r);
                postError("麦克风不可用（可能被其他应用占用）");
                return false;
            }
            try {
                r.startRecording();
            } catch (Throwable t) {
                releaseQuietly(r);
                postError("麦克风启动失败：" + describe(t));
                return false;
            }
            if (r.getState() != AudioRecord.STATE_INITIALIZED
                    || r.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                releaseQuietly(r);
                postError("麦克风启动失败，请重试");
                return false;
            }

            record = r;
            stopRequested = false;
            cancelled = false;
            sessionOpen = true;
            startedAt = System.currentTimeMillis();
            lastDurationMs = 0;
            recording = true;
            worker = new Thread(this::recordLoop, "voice-recorder");
            worker.setDaemon(true);
            worker.start();
            return true;
        }
    }

    /**
     * 松手：请求停止，最多等 500ms 让后台线程收尾。
     * 文件写出与 onFinished 回调由录音线程完成（主线程回调）。
     */
    public void stop() {
        Thread t;
        synchronized (lock) {
            if (!sessionOpen || stopRequested) return;
            stopRequested = true;
            t = worker;
        }
        joinQuietly(t, 500);
    }

    /**
     * 上滑取消：请求停止并丢弃本次录音，不写文件，回 onCancelled。
     * 后台线程退出时释放 AudioRecord。
     */
    public void cancel() {
        Thread t;
        synchronized (lock) {
            if (!sessionOpen) return;
            cancelled = true;
            stopRequested = true;
            t = worker;
        }
        joinQuietly(t, 500);
    }

    public boolean isRecording() {
        return recording;
    }

    /** 已录时长（毫秒）；停止后返回本次录音的总时长。 */
    public long elapsedMs() {
        if (recording) {
            long ms = System.currentTimeMillis() - startedAt;
            return Math.max(0, Math.min(ms, MAX_DURATION_MS));
        }
        return Math.max(0, lastDurationMs);
    }

    // ---------------------------------------------------------------- 录音线程

    /** 后台采集循环：read() 写 PCM，检查时长/大小上限，最后统一收尾。 */
    private void recordLoop() {
        final int bufSize = bufferSize;
        final byte[] buffer = new byte[bufSize];
        ByteArrayOutputStream pcm = new ByteArrayOutputStream(64 * 1024);
        AudioRecord rec = record;
        String error = null;
        long total = 0;

        try {
            postStarted();
            while (!stopRequested) {
                int n;
                try {
                    n = rec.read(buffer, 0, buffer.length);
                } catch (Throwable t) {
                    // stop() 之后设备被回收等场景也会抛异常，此时按正常停止处理，保留已录部分。
                    if (stopRequested) break;
                    error = "录音读取失败：" + describe(t);
                    break;
                }
                if (n < 0) {
                    // stop() 之后 read() 可能返回错误码，不算失败。
                    if (stopRequested) break;
                    error = "录音读取失败（错误码 " + n + "）";
                    break;
                }
                if (n == 0) continue;
                pcm.write(buffer, 0, n);
                total += n;
                // 触达接口上限就自动停：走正常收尾，把已录部分交出去。
                if (total >= MAX_PCM_BYTES || pcmToMs(total) >= MAX_DURATION_MS) {
                    stopRequested = true;
                }
            }
        } catch (Throwable t) {
            error = "录音异常：" + describe(t);
        } finally {
            recording = false;
            lastDurationMs = pcmToMs(total);
            releaseRecord();
        }

        final long durationMs = lastDurationMs;
        if (cancelled) {
            finishCancelled();
            return;
        }
        if (error != null) {
            finishError(error);
            return;
        }
        if (total == 0) {
            finishError("没有录到声音，请重试");
            return;
        }

        File wav = null;
        try {
            wav = writeWav(pcm.toByteArray());
        } catch (Throwable t) {
            if (wav != null) wav.delete();
            finishError("录音文件写入失败：" + describe(t));
            return;
        }
        finishFinished(wav, (int) durationMs);
    }

    /** 把 PCM 数据写成 44 字节头的标准 WAV。 */
    private File writeWav(byte[] pcm) throws IOException {
        File dir = context.getCacheDir();
        if (dir == null || (!dir.exists() && !dir.mkdirs())) {
            dir = context.getFilesDir();
        }
        if (dir == null) throw new IOException("缓存目录不可用");
        File file = new File(dir, "voice-" + System.currentTimeMillis() + ".wav");
        try (FileOutputStream fos = new FileOutputStream(file);
             BufferedOutputStream out = new BufferedOutputStream(fos, 64 * 1024)) {
            out.write(buildWavHeader(pcm.length));
            out.write(pcm);
            out.flush();
        }
        return file;
    }

    /**
     * 标准 44 字节 RIFF/WAVE 头：PCM、单声道、16 bit、16000 Hz。
     * 布局：RIFF + size + WAVE + "fmt " + 16 + fmt 数据 + "data" + size。
     */
    private static byte[] buildWavHeader(int dataLength) {
        int byteRate = SAMPLE_RATE * CHANNELS * BITS_PER_SAMPLE / 8;
        int blockAlign = CHANNELS * BITS_PER_SAMPLE / 8;
        ByteBuffer b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        b.put(ascii("RIFF"));
        b.putInt(36 + dataLength);          // 除 "RIFF"+size 之外的全部字节
        b.put(ascii("WAVE"));
        b.put(ascii("fmt "));
        b.putInt(16);                       // fmt 区块长度
        b.putShort((short) 1);              // 音频格式：1 = PCM
        b.putShort((short) CHANNELS);       // 声道数
        b.putInt(SAMPLE_RATE);              // 采样率
        b.putInt(byteRate);                 // 每秒字节数
        b.putShort((short) blockAlign);     // 每帧字节数
        b.putShort((short) BITS_PER_SAMPLE);// 位深
        b.put(ascii("data"));
        b.putInt(dataLength);               // PCM 数据长度
        return b.array();
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static long pcmToMs(long pcmBytes) {
        return pcmBytes * 1000L / (SAMPLE_RATE * 2L);
    }

    // ---------------------------------------------------------------- 释放与回调

    /** 停止并释放 AudioRecord（幂等，只由录音线程或初始化失败路径调用）。 */
    private void releaseRecord() {
        AudioRecord r = record;
        record = null;
        releaseQuietly(r);
    }

    private static void releaseQuietly(AudioRecord r) {
        if (r == null) return;
        try {
            if (r.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) r.stop();
        } catch (Throwable ignored) {}
        try {
            r.release();
        } catch (Throwable ignored) {}
    }

    /** read() 可能在 stop() 后立刻返回，也可能等一个 buffer；最多等 500ms 兜底。 */
    private static void joinQuietly(Thread t, long ms) {
        if (t == null || t == Thread.currentThread()) return;
        try {
            t.join(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String describe(Throwable t) {
        if (t == null) return "未知错误";
        String msg = t.getMessage();
        return msg == null || msg.isEmpty() ? t.getClass().getSimpleName() : msg;
    }

    private void postStarted() {
        final Callback cb = callback;
        if (cb == null) return;
        synchronized (lock) {
            if (!sessionOpen || cancelled) return;
        }
        main.post(cb::onStarted);
    }

    private void finishFinished(File wav, int durationMs) {
        final Callback cb = callback;
        closeSession();
        if (cb == null) return;
        main.post(() -> cb.onFinished(wav, durationMs));
    }

    private void finishError(String message) {
        final Callback cb = callback;
        closeSession();
        if (cb == null) return;
        main.post(() -> cb.onError(message));
    }

    private void finishCancelled() {
        final Callback cb = callback;
        closeSession();
        if (cb == null) return;
        main.post(cb::onCancelled);
    }

    private void postError(String message) {
        final Callback cb = callback;
        if (cb == null) return;
        main.post(() -> cb.onError(message));
    }

    private void closeSession() {
        synchronized (lock) {
            sessionOpen = false;
            stopRequested = true;
        }
    }
}