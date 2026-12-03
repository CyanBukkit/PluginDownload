package com.cyanbukkit.observer.recording;

import java.util.regex.Pattern;

/** Pure local UI text policy, separate from the strict item/count AI projection. */
public final class LocalCapturePolicy {
    private static final Pattern UUID = Pattern.compile("(?i)(?<![0-9a-f])[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(?![0-9a-f])");
    private static final Pattern COMPACT_UUID = Pattern.compile("(?i)(?<![0-9a-f])[0-9a-f]{32}(?![0-9a-f])");
    private static final Pattern SECRET = Pattern.compile("(?i)\\b(access[_ -]?token|refresh[_ -]?token|session[_ -]?id|authorization|password|bearer)\\s*[:= ]\\s*[^\\s,;]+");
    private static final Pattern PROFILE_FIELD = Pattern.compile("(?i)\\b(profile[_ -]?name|player[_ -]?name|skull[_ -]?owner|owner[_ -]?uuid)\\s*[:=]\\s*[^\\s,;]+");
    private LocalCapturePolicy() {}

    public record SafeText(String text, boolean truncated, boolean redacted) {}

    public static SafeText text(String value, int limit) {
        if (limit < 0) throw new IllegalArgumentException("Negative text limit");
        String source = value == null ? "" : value;
        // Bound processing before regex. Ordinary visible item/menu names are not profile names.
        boolean truncated = source.length() > limit;
        // Look slightly past the display bound so a UUID/token crossing it is redacted, not half exposed.
        int processingLimit = (int) Math.min(Integer.MAX_VALUE, (long) limit + 256);
        String bounded = source.substring(0, Math.min(source.length(), processingLimit));
        String safe = UUID.matcher(bounded).replaceAll("[redacted_uuid]");
        safe = COMPACT_UUID.matcher(safe).replaceAll("[redacted_uuid]");
        safe = SECRET.matcher(safe).replaceAll("[redacted_secret]");
        safe = PROFILE_FIELD.matcher(safe).replaceAll("[redacted_profile]");
        boolean redacted = !safe.equals(bounded);
        if (safe.length() > limit) { safe = safe.substring(0, limit); truncated = true; }
        return new SafeText(safe, truncated, redacted);
    }

    public static boolean identityComponent(String id) {
        String path = id == null ? "" : id.toLowerCase(java.util.Locale.ROOT);
        return path.contains("profile") || path.contains("skull") || path.contains("uuid")
                || path.contains("owner") || path.contains("player_name");
    }
}
