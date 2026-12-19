package io.github.rushiranpise.aanext

// Where a hook's row in Hook status leads. Most hooks are controlled by a switch on one category screen;
// focus names the preference key of that switch, so the screen can scroll to it and highlight it. Hooks
// that only have a screen (Spotify's service hiding, app labels, the launcher as a whole) still open the
// category that explains or controls them. flags opens the flag editor directly.
data class HookTarget(
    val category: Category,
    val focus: String? = null,
    val flags: Boolean = false,
) {
    companion object {
        const val PHONE_SCREEN = "phone_screen"

        fun of(name: String): HookTarget? = when (name) {
            "system access" -> HookTarget(Category.SYSTEM, Prefs.MICROG)
            "flags" -> HookTarget(Category.SYSTEM, flags = true)
            "spotify car app" -> HookTarget(Category.APPS)
            "phone screen", "phone screen on USB changes" -> HookTarget(Category.SCREEN, PHONE_SCREEN)
            "lockouts", "driving status: parcels", "driving status: sensor", "driving status: parked fusion" ->
                HookTarget(Category.DRIVING, Prefs.NO_LOCKOUTS)
            "forced apps" -> HookTarget(Category.APPS, Prefs.NO_FORCED_APPS)
            "app allowlist" -> HookTarget(Category.APPS, Prefs.ANY_CAR_APP)
            "telemetry binds" -> HookTarget(Category.SYSTEM, Prefs.NO_TELEMETRY)
            "microG" -> HookTarget(Category.SYSTEM, Prefs.MICROG)
            "launcher tabs", "phone app rail", "media app launches", "all phone apps", "phone app taskbar" ->
                HookTarget(Category.APPS, Prefs.ANY_APP_LAUNCHER)
            "phone app size" -> HookTarget(Category.APPS, Prefs.PHONE_APP_SCALE)
            "pinned apps" -> HookTarget(Category.APPS, Prefs.PINNED_APPS)
            "open apps" -> HookTarget(Category.APPS)
            "start on launcher" -> HookTarget(Category.APPS, Prefs.START_ON_LAUNCHER)
            "recents", "recents compose", "rail recents" -> HookTarget(Category.APPS, Prefs.RECENTS)
            "frame rate" -> HookTarget(Category.SCREEN, Prefs.LIGHTER)
            "resolution" -> HookTarget(Category.SCREEN, Prefs.VIDEO_RESOLUTION)
            "assistant tiles" -> HookTarget(Category.APPS, Prefs.HIDE_NEWS_WEATHER)
            "default apps" -> HookTarget(Category.APPS, Prefs.DEFAULT_NAV)
            "notifications" -> HookTarget(Category.NOTIFICATIONS, Prefs.MUTE_NOTIFICATIONS)
            "app labels" -> HookTarget(Category.APPS, Prefs.ANY_APP_LAUNCHER)
            else -> null
        }
    }
}
