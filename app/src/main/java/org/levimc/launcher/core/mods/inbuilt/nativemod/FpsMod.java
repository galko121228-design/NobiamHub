package org.levimc.launcher.core.mods.inbuilt.nativemod;

public class FpsMod {

    public static boolean init() {
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        return nativeInit();
    }

    /** Installs the swap-interval / frame-rate hooks used by FPS unlock (does not turn the unlock on). */
    public static boolean initUnlock() {
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        return nativeInitUnlock();
    }

    public static native boolean nativeInit();
    public static native int nativeGetFps();
    public static native void nativeSetCounterEnabled(boolean enabled);
    public static native boolean nativeIsInitialized();

    public static native boolean nativeInitUnlock();
    public static native void nativeSetUnlock(boolean enabled);
    public static native boolean nativeIsUnlockActive();
}
