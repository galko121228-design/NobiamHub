#include <jni.h>
#include <android/log.h>
#include <EGL/egl.h>
#include <chrono>
#include <atomic>
#include <cstdint>
#include <mutex>

#include "common/gloss_once.h"

#define LOG_TAG "LeviFPS"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static std::mutex g_installMutex;           // serialises hook installation (UI thread toggles)
static std::atomic<bool> g_initialized{false}; // Swap hook installed
static std::atomic<bool> g_counterEnabled{false};
static std::atomic<bool> g_resetFpsWindow{true};
static bool g_swapHookInstalled = false;
static bool g_unlockHooksInstalled = false;
static uint32_t g_frameCount = 0; // Render-thread only; no atomic needed.
static std::atomic<int> g_currentFps{0};
static std::chrono::steady_clock::time_point g_lastFpsTime;
static EGLContext g_targetContext = EGL_NO_CONTEXT;
static EGLSurface g_targetSurface = EGL_NO_SURFACE;

// ---- FPS unlock state ---------------------------------------------------------------------------
// The game (or the driver default) asks for a swap interval of 1 = wait for vsync = frame rate capped to
// the screen refresh. While unlock is on we silently turn that into 0 and re-apply it for every new
// surface; when it is turned off again we restore whatever the game last asked for.
static std::atomic<bool> g_unlock{false};
static std::atomic<int> g_gameSwapInterval{1};
static std::atomic<bool> g_unlockApplied{false}; // Render thread writes; JNI may read.

static EGLBoolean (*g_orig_eglSwapBuffers)(EGLDisplay, EGLSurface) = nullptr;
static EGLBoolean (*g_orig_eglSwapInterval)(EGLDisplay, EGLint) = nullptr;
// ANativeWindow_setFrameRate* are API 30+; declared with an opaque window so older NDK headers are not required.
static int32_t (*g_orig_setFrameRate)(void*, float, int8_t) = nullptr;
static int32_t (*g_orig_setFrameRateStrategy)(void*, float, int8_t, int8_t) = nullptr;

static EGLBoolean hook_eglSwapInterval(EGLDisplay dpy, EGLint interval) {
    if (!g_orig_eglSwapInterval) return EGL_FALSE;
    g_gameSwapInterval = interval;
    return g_orig_eglSwapInterval(dpy, g_unlock.load() ? 0 : interval);
}

// 0 = "no preference": the app stops telling SurfaceFlinger to hold the display at a low rate.
static int32_t hook_setFrameRate(void* window, float frameRate, int8_t compatibility) {
    if (!g_orig_setFrameRate) return -1;
    return g_orig_setFrameRate(window, g_unlock.load() ? 0.0f : frameRate, compatibility);
}

static int32_t hook_setFrameRateStrategy(void* window, float frameRate, int8_t compatibility, int8_t strategy) {
    if (!g_orig_setFrameRateStrategy) return -1;
    return g_orig_setFrameRateStrategy(window, g_unlock.load() ? 0.0f : frameRate, compatibility, strategy);
}

static void applyUnlockOnSwap(EGLDisplay dpy) {
    const bool want = g_unlock.load();
    if (want == g_unlockApplied.load(std::memory_order_relaxed)) return;
    const EGLint interval = want ? 0 : g_gameSwapInterval.load();
    if (g_orig_eglSwapInterval) {
        g_orig_eglSwapInterval(dpy, interval);
    } else {
        eglSwapInterval(dpy, interval);
    }
    g_unlockApplied.store(want, std::memory_order_relaxed);
}

static EGLBoolean hook_eglSwapBuffers(EGLDisplay dpy, EGLSurface surf) {
    if (!g_orig_eglSwapBuffers) return EGL_FALSE;

    // The hook remains installed after an overlay is closed. Avoid all EGL queries and timing
    // work when neither the FPS counter nor FPS unlock is currently in use.
    const bool counterEnabled = g_counterEnabled.load(std::memory_order_relaxed);
    const bool unlockEnabled = g_unlock.load(std::memory_order_relaxed);
    const bool unlockApplied = g_unlockApplied.load(std::memory_order_relaxed);
    if (!counterEnabled && !unlockEnabled && !unlockApplied) {
        return g_orig_eglSwapBuffers(dpy, surf);
    }

    EGLContext ctx = eglGetCurrentContext();
    if (ctx == EGL_NO_CONTEXT) return g_orig_eglSwapBuffers(dpy, surf);

    // Surface dimensions and render-buffer type are stable for the lifetime of the EGL
    // surface. Query them only when a new context/surface pair appears, not on every frame.
    if (ctx != g_targetContext || surf != g_targetSurface) {
        EGLint w = 0, h = 0, buf = 0;
        const bool hasDimensions =
                eglQuerySurface(dpy, surf, EGL_WIDTH, &w) == EGL_TRUE &&
                eglQuerySurface(dpy, surf, EGL_HEIGHT, &h) == EGL_TRUE;
        if (hasDimensions && w >= 500 && h >= 500 &&
                eglQuerySurface(dpy, surf, EGL_RENDER_BUFFER, &buf) == EGL_TRUE &&
                buf == EGL_BACK_BUFFER) {
            g_targetContext = ctx;
            g_targetSurface = surf;
            g_frameCount = 0;
            g_unlockApplied.store(false, std::memory_order_relaxed);
            g_resetFpsWindow.store(true, std::memory_order_relaxed);
        }
    }

    if (ctx == g_targetContext && surf == g_targetSurface) {
        if (unlockEnabled) {
            applyUnlockOnSwap(dpy);
        } else if (g_unlockApplied.load(std::memory_order_relaxed)) {
            // Restore the game's last requested interval when unlock is switched off.
            applyUnlockOnSwap(dpy);
        }

        if (counterEnabled) {
            const auto now = std::chrono::steady_clock::now();
            if (g_resetFpsWindow.exchange(false, std::memory_order_relaxed)) {
                g_frameCount = 0;
                g_lastFpsTime = now;
                g_currentFps.store(0, std::memory_order_relaxed);
            }

            ++g_frameCount;
            const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
                    now - g_lastFpsTime).count();
            if (elapsed >= 1000) {
                g_currentFps.store(static_cast<int>(g_frameCount * 1000 / elapsed),
                                   std::memory_order_relaxed);
                g_frameCount = 0;
                g_lastFpsTime = now;
            }
        }
    }

    return g_orig_eglSwapBuffers(dpy, surf);
}

// Shared by the FPS counter and FPS unlock: eglSwapBuffers must only be hooked once.
static bool ensureSwapHook() {
    if (g_swapHookInstalled) return true;
    glossInitOnce();

    GHandle hEGL = GlossOpen("libEGL.so");
    if (!hEGL) {
        LOGE("Failed to open libEGL.so");
        return false;
    }

    void* swap = (void*)GlossSymbol(hEGL, "eglSwapBuffers", nullptr);
    if (!swap) {
        LOGE("Failed to find eglSwapBuffers");
        return false;
    }

    GHook h = GlossHook(swap, (void*)hook_eglSwapBuffers, (void**)&g_orig_eglSwapBuffers);
    if (!h) {
        LOGE("Failed to hook eglSwapBuffers");
        return false;
    }

    g_swapHookInstalled = true;
    LOGI("Successfully hooked eglSwapBuffers");
    return true;
}

static bool installUnlockHooks() {
    if (g_unlockHooksInstalled) return true;
    if (!ensureSwapHook()) return false;

    GHandle hEGL = GlossOpen("libEGL.so");
    void* swapInterval = hEGL ? (void*)GlossSymbol(hEGL, "eglSwapInterval", nullptr) : nullptr;
    if (swapInterval && GlossHook(swapInterval, (void*)hook_eglSwapInterval, (void**)&g_orig_eglSwapInterval)) {
        LOGI("Hooked eglSwapInterval");
    } else {
        // Not fatal: applyUnlockOnSwap() still forces interval 0 on the render thread.
        LOGE("eglSwapInterval hook unavailable");
    }

    // Optional (Android 11+): stop the game from pinning the display refresh rate.
    GHandle hAndroid = GlossOpen("libandroid.so");
    if (hAndroid) {
        void* sfr = (void*)GlossSymbol(hAndroid, "ANativeWindow_setFrameRate", nullptr);
        if (sfr && GlossHook(sfr, (void*)hook_setFrameRate, (void**)&g_orig_setFrameRate)) {
            LOGI("Hooked ANativeWindow_setFrameRate");
        }
        void* sfrs = (void*)GlossSymbol(hAndroid, "ANativeWindow_setFrameRateWithChangeStrategy", nullptr);
        if (sfrs && GlossHook(sfrs, (void*)hook_setFrameRateStrategy, (void**)&g_orig_setFrameRateStrategy)) {
            LOGI("Hooked ANativeWindow_setFrameRateWithChangeStrategy");
        }
    }

    g_unlockHooksInstalled = true;
    return true;
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeInit(JNIEnv* env, jclass clazz) {
    std::lock_guard<std::mutex> lock(g_installMutex);
    if (g_initialized.load(std::memory_order_acquire)) {
        return JNI_TRUE;
    }

    LOGI("Initializing FPS mod...");

    if (!ensureSwapHook()) {
        return JNI_FALSE;
    }

    g_initialized.store(true, std::memory_order_release);
    LOGI("FPS mod initialized successfully");
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeGetFps(JNIEnv* env, jclass clazz) {
    return g_currentFps.load();
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeSetCounterEnabled(
        JNIEnv* env, jclass clazz, jboolean enabled) {
    g_counterEnabled.store(enabled == JNI_TRUE, std::memory_order_relaxed);
    g_resetFpsWindow.store(true, std::memory_order_relaxed);
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeIsInitialized(JNIEnv* env, jclass clazz) {
    return g_initialized.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeInitUnlock(JNIEnv* env, jclass clazz) {
    std::lock_guard<std::mutex> lock(g_installMutex);
    return installUnlockHooks() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeSetUnlock(JNIEnv* env, jclass clazz, jboolean enabled) {
    g_unlock = enabled == JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_FpsMod_nativeIsUnlockActive(JNIEnv* env, jclass clazz) {
    return (g_unlock.load(std::memory_order_relaxed) &&
            g_unlockApplied.load(std::memory_order_relaxed)) ? JNI_TRUE : JNI_FALSE;
}

}
