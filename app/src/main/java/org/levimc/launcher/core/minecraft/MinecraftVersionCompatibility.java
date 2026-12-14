package org.levimc.launcher.core.minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Central Minecraft Bedrock version handling.
 *
 * Bedrock used 1.21.x numbering and later moved to 26.x. Internally both are
 * normalized to the same comparable form: 26.60.3 -> 1.26.60.3.
 */
public final class MinecraftVersionCompatibility {
    private static final Pattern VERSION_PATTERN =
            Pattern.compile("(?<!\\d)(\\d+(?:\\.\\d+){1,4})(?!\\d)");

    private static volatile String currentVersion = "";

    private MinecraftVersionCompatibility() {
    }

    public static void setCurrentVersion(String version) {
        currentVersion = version == null ? "" : version.trim();
    }

    public static String getCurrentVersion() {
        return currentVersion;
    }

    /**
     * Unknown version strings are allowed through, matching the launcher's
     * previous fail-open behavior. Recognized versions outside the range are
     * rejected.
     */
    public static boolean isSupportedVersion(String version) {
        int[] parts = parseNormalized(version);
        if (parts == null || parts.length < 2) {
            return true;
        }
        if (parts[0] != 1 || parts[1] < 21 || parts[1] > 26) {
            return false;
        }
        // Keep the launcher's pre-existing 1.21.80 minimum: older 1.21 builds
        // were explicitly rejected and their runtime layout is not verified here.
        return parts[1] > 21 || compare(parts, new int[]{1, 21, 80}) >= 0;
    }

    public static boolean isAtLeast(String version, String targetVersion) {
        int[] current = parseNormalized(version);
        int[] target = parseNormalized(targetVersion);
        if (current == null || target == null) {
            return false;
        }
        return compare(current, target) >= 0;
    }

    public static int compareVersions(String left, String right) {
        int[] leftParts = parseNormalized(left);
        int[] rightParts = parseNormalized(right);
        if (leftParts == null || rightParts == null) {
            throw new IllegalArgumentException("Unrecognized Minecraft version");
        }
        return compare(leftParts, rightParts);
    }

    /**
     * The existing CameraAPI and VanillaCameraAPI vtable-slot hooks in this
     * project were written for the 1.26.52 family only. Do not call them on
     * other versions until their ABI has a matching, tested profile.
     */
    public static boolean hasCameraApiVtableProfile(String version) {
        int[] parts = parseNormalized(version);
        return parts != null && parts.length >= 3
                && parts[0] == 1 && parts[1] == 26 && parts[2] == 52
                && (parts.length < 4 || parts[3] <= 99);
    }

    public static boolean hasCurrentCameraApiVtableProfile() {
        return hasCameraApiVtableProfile(currentVersion);
    }

    /**
     * The bundled Preloader rules are ordered from newest minimum version to oldest.
     * From 1.26.60 onward they try the 1.26.60 signature family; if a signature no
     * longer matches, native hooks fail closed and the global Mod Menu is used.
     */
    public static boolean hasPreloaderMenuHookProfile(String version) {
        return isAtLeast(version, "1.26.30.0") && isSupportedVersion(version);
    }

    private static int[] parseNormalized(String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }

        Matcher matcher = VERSION_PATTERN.matcher(value);
        if (!matcher.find()) {
            return null;
        }

        String[] tokens = matcher.group(1).split("\\.");
        List<Integer> parsed = new ArrayList<>(tokens.length + 1);
        try {
            for (String token : tokens) {
                parsed.add(Integer.parseInt(token));
            }
        } catch (NumberFormatException exception) {
            return null;
        }

        // Normalize the post-1.21 Bedrock version scheme: 26.60 -> 1.26.60.
        if (!parsed.isEmpty() && parsed.get(0) == 26) {
            parsed.add(0, 1);
        }

        int[] result = new int[parsed.size()];
        for (int i = 0; i < parsed.size(); i++) {
            result[i] = parsed.get(i);
        }
        return result;
    }

    private static int compare(int[] left, int[] right) {
        int count = Math.max(left.length, right.length);
        for (int i = 0; i < count; i++) {
            int leftPart = i < left.length ? left[i] : 0;
            int rightPart = i < right.length ? right[i] : 0;
            if (leftPart != rightPart) {
                return Integer.compare(leftPart, rightPart);
            }
        }
        return 0;
    }
}
