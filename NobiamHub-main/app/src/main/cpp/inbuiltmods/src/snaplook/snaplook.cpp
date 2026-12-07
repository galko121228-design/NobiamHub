#include <android/log.h>
#include <atomic>
#include <cinttypes>
#include <cstdint>
#include <jni.h>

#include "pl/memory/Hook.hpp"
#include "pl/memory/Vtable.hpp"

#define LOG_TAG "LeviSnaplook"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static bool g_initialized = false;
static std::atomic<bool> g_snaplookActive{false};
static std::atomic<int> g_targetPerspective{2}; // 1 = сзади, 2 = спереди

static int (*g_VanillaCameraAPI_getPlayerViewPerspectiveOption_orig)(void *) =
    nullptr;

static int VanillaCameraAPI_getPlayerViewPerspectiveOption_hook(void *thisPtr) {
  if (!g_VanillaCameraAPI_getPlayerViewPerspectiveOption_orig) {
    return 0;
  }
  const int original =
      g_VanillaCameraAPI_getPlayerViewPerspectiveOption_orig(thisPtr);
  // Пока удерживается Snaplook, временно принудительно включаем выбранный
  // ракурс. Это работает и из первого лица, и из любого режима третьего лица.
  // После отпускания возвращается исходное значение самой игры.
  if (g_snaplookActive.load(std::memory_order_relaxed)) {
    return g_targetPerspective.load(std::memory_order_relaxed);
  }
  return original;
}

static bool findAndHookVanillaCameraAPI() {
  const uintptr_t target = pl::memory::resolveVtableFunction(
      "16VanillaCameraAPI", 7, "libminecraftpe.so");
  if (target == 0) {
    LOGE("Failed to resolve VanillaCameraAPI::getPlayerViewPerspectiveOption: "
         "0x%" PRIxPTR,
         target);
    return false;
  }

  if (pl::memory::hook(
          reinterpret_cast<void *>(target),
          reinterpret_cast<void *>(
              VanillaCameraAPI_getPlayerViewPerspectiveOption_hook),
          reinterpret_cast<void **>(
              &g_VanillaCameraAPI_getPlayerViewPerspectiveOption_orig)) != 0) {
    LOGE("Failed to install VanillaCameraAPI::getPlayerViewPerspectiveOption "
         "hook at 0x%" PRIxPTR,
         target);
    return false;
  }

  LOGI("Successfully hooked VanillaCameraAPI::getPlayerViewPerspectiveOption");
  return true;
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_SnaplookMod_nativeInit(
    JNIEnv *env, jclass clazz) {
  if (g_initialized) {
    return JNI_TRUE;
  }

  LOGI("Initializing snaplook mod...");

  if (!findAndHookVanillaCameraAPI()) {
    LOGE("Failed to hook VanillaCameraAPI");
    return JNI_FALSE;
  }

  g_initialized = true;
  LOGI("Snaplook mod initialized successfully");
  return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_SnaplookMod_nativeOnKeyDown(
    JNIEnv *env, jclass clazz) {
  if (!g_initialized)
    return;
  g_snaplookActive = true;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_SnaplookMod_nativeOnKeyUp(
    JNIEnv *env, jclass clazz) {
  if (!g_initialized)
    return;
  g_snaplookActive = false;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_SnaplookMod_nativeSetPerspective(
    JNIEnv *env, jclass clazz, jint perspective) {
  g_targetPerspective = (perspective == 2) ? 2 : 1;
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_SnaplookMod_nativeIsActive(
    JNIEnv *env, jclass clazz) {
  return g_snaplookActive.load() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_SnaplookMod_nativeIsInitialized(
    JNIEnv *env, jclass clazz) {
  return g_initialized ? JNI_TRUE : JNI_FALSE;
}
}
