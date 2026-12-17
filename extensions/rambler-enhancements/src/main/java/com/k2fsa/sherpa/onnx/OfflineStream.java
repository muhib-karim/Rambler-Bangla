package com.k2fsa.sherpa.onnx;

import dev.abotmaker.ramblerenhancements.RamblerOfflineNativeLoader;

public final class OfflineStream {
    static {
        RamblerOfflineNativeLoader.ensureLoadedIfInitialized();
    }

    private long ptr;

    public OfflineStream(long ptr) {
        this.ptr = ptr;
    }

    public long getPtr() { return ptr; }
    public void setPtr(long ptr) { this.ptr = ptr; }

    public void acceptWaveform(float[] samples, int sampleRate) {
        acceptWaveform(ptr, samples, sampleRate);
    }

    public void setOption(String key, String value) {
        setOption(ptr, key, value);
    }

    public String getOption(String key) {
        return getOption(ptr, key);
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

    private native void acceptWaveform(long ptr, float[] samples, int sampleRate);
    private native void setOption(long ptr, String key, String value);
    private native String getOption(long ptr, String key);
    private native void delete(long ptr);
}
