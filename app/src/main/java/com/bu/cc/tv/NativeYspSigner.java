package com.bu.cc.tv;

import android.util.Log;

/**
 * JNI bridge to the prebuilt {@code yangshipin.so} (from TvWasm/cjs, site yangshipin.cn).
 * The exported symbols are {@code Java_com_bu_cc_tv_NativeYspSigner_*} because the library was built
 * for the CJS host; TVBox declares the same class/method signatures in this package to bind them.
 */
public final class NativeYspSigner {
    private static boolean sLoaded;

    private NativeYspSigner() {
    }

    public static synchronized boolean ensureLoaded() {
        if (sLoaded) return true;
        Throwable first = null;
        try {
            System.loadLibrary("yangshipin");
            sLoaded = true;
            return true;
        } catch (Throwable t) {
            first = t;
        }
        // Fallback: load the extracted .so by absolute path (nativeLibraryDir).
        try {
            android.content.Context ctx = com.tvbox.android44.app.TvBoxApp.get();
            String dir = ctx.getApplicationInfo().nativeLibraryDir;
            System.load(dir + "/libyangshipin.so");
            sLoaded = true;
            return true;
        } catch (Throwable t2) {
            Log.e("YspNative", "loadLibrary(yangshipin) failed: " + first + " | System.load failed: " + t2);
        }
        return false;
    }

    /** Random nonce for the open/token request. */
    public static synchronized native String tokenRnd(String guid, String timestampMs);

    /** Signature for the get_live_info SDK input. */
    public static synchronized native String signature(String guid, String token, String input);
}
