package com.bu.cc.tv;

/**
 * JNI bridge to the prebuilt {@code yangshipin.so} CMG runtime (from TvWasm/cjs).
 * Mirrors the method signatures the library exports (Java_com_bu_cc_tv_NativeCmgDecryptor_*).
 *
 * Thread-safety: the native CMG wasm runtime is not re-entrant; callers must serialise
 * (see {@code YangshipinCmgProxy}) or use the {@code synchronized} methods below.
 */
public final class NativeCmgDecryptor {
    private static boolean sLoaded;

    private NativeCmgDecryptor() {
    }

    public static synchronized boolean ensureLoaded() {
        if (sLoaded) return true;
        try {
            NativeYspSigner.ensureLoaded();   // yangshipin.so holds both signer and CMG runtime
            sLoaded = true;
        } catch (Throwable t) {
            sLoaded = false;
        }
        return sLoaded;
    }

    public static synchronized native String probeRuntime();

    public static synchronized native boolean configureRuntimeForProbe(String playerTag, int updateTag);

    public static synchronized native void configureLocationForProbe(String href);

    public static synchronized native void setClockForProbe(long epochMillis);

    public static synchronized native void clearClockForProbe();

    public static synchronized native void setPlayerTagForProbe(String playerTag);

    public static synchronized native boolean initializeRuntimeForProbe();

    public static synchronized native void resetRuntimeForProbe();

    public static synchronized native int getPlayerInitResultForProbe();

    public static synchronized native void touchActiveForProbe();

    public static synchronized native int updateSessionForProbe();

    public static synchronized native void setUpdateTagForProbe(int updateTag);

    public static synchronized native byte[] decodeNalForProbe(byte[] nal, boolean live, boolean runSteps);

    public static synchronized native int decodeNalRangeInPlace(byte[] data, int offset, int length,
                                                                boolean live, boolean runSteps);

    public static synchronized native byte[] decodeNalSingleStepForProbe(byte[] nal, boolean live, int step);
}
