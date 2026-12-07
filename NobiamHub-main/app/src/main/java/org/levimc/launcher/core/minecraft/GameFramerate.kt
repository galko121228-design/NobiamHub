package org.levimc.launcher.core.minecraft

import android.content.Context
import android.content.Intent
import android.util.Log
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager
import org.levimc.launcher.core.mods.inbuilt.model.ModIds
import java.io.File

/**
 * The game-side half of "FPS Unlock".
 *
 * Bedrock keeps its own frame cap in `games/com.mojang/minecraftpe/options.txt` (`gfx_max_framerate`,
 * plus `gfx_vsync`). It reads the file once at startup, so it has to be edited before launch.
 *
 * Only lines that already exist are touched (no invented keys), every other line stays byte-for-byte
 * as the game wrote it, and the user's original values are remembered so that turning the mod off
 * puts them back - unless the user has changed the value in the meantime.
 */
object GameFramerate {
    private const val TAG = "GameFramerate"
    private const val OPTIONS_PATH = "games/com.mojang/minecraftpe/options.txt"
    private const val PREFS = "fps_unlock_options_backup"

    const val KEY_MAX_FPS = "gfx_max_framerate"
    const val KEY_VSYNC = "gfx_vsync"
    const val UNLOCKED_MAX_FPS = "999"
    const val UNLOCKED_VSYNC = "0"

    private fun unlockedValue(key: String): String? = when (key) {
        KEY_MAX_FPS -> UNLOCKED_MAX_FPS
        KEY_VSYNC -> UNLOCKED_VSYNC
        else -> null
    }

    /** Call before launching the game: applies or reverts the options.txt edit to match the mod's state. */
    @JvmStatic
    fun syncWithMod(context: Context, launchIntent: Intent) {
        val enabled = try {
            InbuiltModManager.getInstance(context).resolveInbuiltModEnabled(ModIds.FPS_UNLOCK, false)
        } catch (error: Throwable) {
            Log.w(TAG, "Could not read FPS unlock state", error)
            return
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        // Internal and external storage each have their own options.txt; the game picks one, so handle both.
        val roots = listOfNotNull(
            launchIntent.getStringExtra(MinecraftLauncher.EXTRA_STORAGE_FILES_DIR),
            launchIntent.getStringExtra(MinecraftLauncher.EXTRA_STORAGE_EXTERNAL_FILES_DIR)
        ).filter { it.isNotBlank() }.distinct()

        for (root in roots) {
            val optionsFile = File(root, OPTIONS_PATH)
            if (!optionsFile.isFile) continue
            try {
                if (enabled) unlock(optionsFile, prefs) else restore(optionsFile, prefs)
            } catch (error: Throwable) {
                // Never block a launch over a frame-rate preference.
                Log.w(TAG, "Could not update ${optionsFile.absolutePath}", error)
            }
        }
    }

    private fun savedKey(file: File) = "${file.absolutePath}|saved"
    private fun valueKey(file: File, key: String) = "${file.absolutePath}|$key"

    private fun unlock(file: File, prefs: android.content.SharedPreferences) {
        val original = file.readText(Charsets.UTF_8)
        val previous = mutableMapOf<String, String>()
        val updated = unlockText(original, previous)
        if (previous.isNotEmpty() && !prefs.getBoolean(savedKey(file), false)) {
            val edit = prefs.edit().putBoolean(savedKey(file), true)
            for ((key, value) in previous) edit.putString(valueKey(file, key), value)
            edit.apply()
        }
        if (updated != original) file.writeText(updated, Charsets.UTF_8)
    }

    private fun restore(file: File, prefs: android.content.SharedPreferences) {
        if (!prefs.getBoolean(savedKey(file), false)) return
        val originals = mutableMapOf<String, String>()
        for (key in listOf(KEY_MAX_FPS, KEY_VSYNC)) {
            prefs.getString(valueKey(file, key), null)?.let { originals[key] = it }
        }
        val current = file.readText(Charsets.UTF_8)
        val updated = restoreText(current, originals)
        if (updated != current) file.writeText(updated, Charsets.UTF_8)
        val edit = prefs.edit().remove(savedKey(file))
        for (key in listOf(KEY_MAX_FPS, KEY_VSYNC)) edit.remove(valueKey(file, key))
        edit.apply()
    }

    /** Rewrites only lines `key:value` for which [transform] returns a new value. */
    private fun rewrite(text: String, transform: (String, String) -> String?): String {
        val newline = if (text.contains("\r\n")) "\r\n" else "\n"
        val lines = text.split(newline).toMutableList()
        for (i in lines.indices) {
            val line = lines[i]
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon)
            val value = line.substring(colon + 1).trim()
            val replacement = transform(key, value) ?: continue
            if (replacement != value) lines[i] = "$key:$replacement"
        }
        return lines.joinToString(newline)
    }

    /** Sets the unlocked values on existing lines; [previous] receives the values that were replaced. */
    @JvmStatic
    fun unlockText(text: String, previous: MutableMap<String, String>): String =
        rewrite(text) { key, value ->
            val target = unlockedValue(key)
            if (target != null && value != target) previous[key] = value
            target
        }

    /** Puts [originals] back, but only on lines that still hold the unlocked value. */
    @JvmStatic
    fun restoreText(text: String, originals: Map<String, String>): String =
        rewrite(text) { key, value ->
            val original = originals[key]
            if (original != null && value == unlockedValue(key)) original else null
        }
}
