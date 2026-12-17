package com.k2fsa.sherpa.onnx;

import android.content.res.AssetManager;
import dev.abotmaker.ramblerenhancements.RamblerOfflineNativeLoader;

public final class OfflineRecognizer {
    static {
        RamblerOfflineNativeLoader.ensureLoadedIfInitialized();
    }

    private final OfflineRecognizerConfig config;
    private long ptr;

    public OfflineRecognizer(AssetManager assetManager, OfflineRecognizerConfig config) {
        this.config = config == null ? new OfflineRecognizerConfig() : config;
        this.ptr = assetManager != null
                ? newFromAsset(assetManager, this.config)
                : newFromFile(this.config);
    }

    public OfflineRecognizer(OfflineRecognizerConfig config) {
        this(null, config);
    }

    public OfflineRecognizerConfig getConfig() { return config; }

    public OfflineStream createStream() {
        return new OfflineStream(createStream(ptr));
    }

    public OfflineStream createStream(String hotwords) {
        return new OfflineStream(createStreamWithHotwords(ptr, hotwords == null ? "" : hotwords));
    }

    public OfflineRecognizerResult getResult(OfflineStream stream) {
        return getResult(stream.getPtr());
    }

    public void decode(OfflineStream stream) {
        decode(ptr, stream.getPtr());
    }

    public void setConfig(OfflineRecognizerConfig config) {
        setConfig(ptr, config);
    }

    public synchronized void release() {
        if (ptr != 0L) {
            delete(ptr);
            ptr = 0L;
        }
    }

    @Override
    protected void finalize() throws Throwable {
        try { release(); } finally { super.finalize(); }
    }

    private native void delete(long ptr);
    private native long createStream(long ptr);
    private native long createStreamWithHotwords(long ptr, String hotwords);
    private native void setConfig(long ptr, OfflineRecognizerConfig config);
    private native long newFromAsset(AssetManager assetManager, OfflineRecognizerConfig config);
    private native long newFromFile(OfflineRecognizerConfig config);
    private native void decode(long ptr, long streamPtr);
    private native OfflineRecognizerResult getResult(long streamPtr);
    public static native void prependAdspLibraryPath(String path);
}
