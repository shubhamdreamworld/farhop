package app.farhop.transport

/**
 * The pure half of the "connection doctor": what is wrong, in plain words,
 * and when the radio should be restarted. No Android imports, so every rule
 * here is unit-tested (see NetworkHealthTest). [NetworkDoctor] feeds it a
 * [Snapshot] of the phone and acts on what comes back.
 */
object NetworkHealth {

    enum class Severity {
        /** The mesh cannot work at all until this is fixed. */
        BLOCKING,
        /** The mesh works, but worse than it could. */
        DEGRADED,
        /** Worth knowing; the user may choose to ignore it. */
        INFO,
    }

    /** What tapping the button on a problem row does. */
    sealed interface Fix {
        /** Nothing for the user to do: the app is fixing it by itself. */
        data object Automatic : Fix
        data object TurnOnBluetooth : Fix
        data object TurnOnWifi : Fix
        data object TurnOnLocation : Fix
        data class GrantPermissions(val permissions: List<String>) : Fix
        data object AllowBackground : Fix
        /** Restart advertising and discovery now instead of waiting for the backoff. */
        data object RetryNow : Fix
        /** The maker's own battery-saver page (Samsung, Xiaomi, Huawei, Oppo, Vivo, OnePlus) that kills background apps. */
        data class OpenOemBattery(val maker: String, val components: List<Pair<String, String>>) : Fix
    }

    data class Problem(
        /** Stable key, used for dismissals and list animation. */
        val id: String,
        val severity: Severity,
        /** One line, no jargon: what is wrong. */
        val title: String,
        /** One or two lines: why it matters and what the app is doing about it. */
        val detail: String,
        val fix: Fix,
        /** True when the app is already working on it without the user. */
        val selfHealing: Boolean = fix is Fix.Automatic,
        /** True for advice the user may wave away for this session. */
        val dismissible: Boolean = severity == Severity.INFO,
    ) {
        val blocking: Boolean get() = severity == Severity.BLOCKING
    }

    /** Everything the rules need to know about the phone right now. */
    data class Snapshot(
        val sdk: Int,
        val bluetoothSupported: Boolean = true,
        val bluetoothOn: Boolean = true,
        val wifiOn: Boolean = true,
        /** Android 10-11 (API 29-30) refuse Nearby scans while location services are off. */
        val locationOn: Boolean = true,
        val missingPermissions: List<String> = emptyList(),
        val batteryExempt: Boolean = true,
        /** True when the user asked the mesh to keep running in the background. */
        val wantsBackground: Boolean = true,
        /** The transport was started (RUNNING or ERROR), so radio problems matter. */
        val transportStarted: Boolean = false,
        /** A restart is scheduled; how long until it fires. */
        val retryInMs: Long? = null,
        /** Consecutive restart attempts since the radio last worked. */
        val attempts: Int = 0,
        /** The last Nearby failure, in words, or null once the radio works again. */
        val lastFailure: String? = null,
        /** Links keep failing even though phones are found. */
        val linksFlapping: Boolean = false,
        /** Build.MANUFACTURER, lower-cased. */
        val manufacturer: String = "",
    ) {
        val locationRequired: Boolean get() = sdk <= 30
    }

    /** The rules. Ordered by what to fix first. */
    fun diagnose(s: Snapshot): List<Problem> = buildList {
        if (!s.bluetoothSupported) {
            add(
                Problem(
                    "no-bluetooth", Severity.BLOCKING,
                    "This phone has no Bluetooth",
                    "Farhop needs Bluetooth to find phones around you.",
                    Fix.Automatic, selfHealing = false, dismissible = false,
                ),
            )
            return@buildList
        }
        if (s.missingPermissions.isNotEmpty()) {
            add(
                Problem(
                    "permissions", Severity.BLOCKING,
                    "Farhop isn't allowed to use nearby devices",
                    "Without this permission the phone can't look for Farhop phones around you. Nothing leaves your phone; it is only used for Bluetooth and Wi-Fi.",
                    Fix.GrantPermissions(s.missingPermissions),
                ),
            )
        }
        if (!s.bluetoothOn) {
            add(
                Problem(
                    "bluetooth-off", Severity.BLOCKING,
                    "Bluetooth is off",
                    if (s.sdk >= 33) "Farhop finds phones over Bluetooth. Turn it on and the mesh starts again by itself."
                    else "Farhop finds phones over Bluetooth. Tap to turn it on; the mesh starts again by itself.",
                    Fix.TurnOnBluetooth,
                ),
            )
        }
        if (s.locationRequired && !s.locationOn) {
            add(
                Problem(
                    "location-off", Severity.BLOCKING,
                    "Location is off",
                    "On this Android version the phone refuses Bluetooth scans while Location is off. Farhop never reads where you are.",
                    Fix.TurnOnLocation,
                ),
            )
        }
        val blocked = any { it.blocking }
        if (!blocked && s.transportStarted && s.lastFailure != null) {
            val retry = s.retryInMs
            val stubborn = s.attempts >= 3
            val timing = when {
                retry != null && retry > 1_500 -> "Restarting in ${(retry + 500) / 1_000} s (try ${s.attempts + 1})."
                retry != null -> "Restarting now (try ${s.attempts + 1})."
                else -> "Restarting now."
            }
            add(
                Problem(
                    "radio", Severity.DEGRADED,
                    if (stubborn) "The radio keeps failing" else "Radio hiccup",
                    timing + " " + s.lastFailure + if (stubborn) " If it doesn't settle, turn Bluetooth off and on." else "",
                    if (stubborn) Fix.RetryNow else Fix.Automatic,
                    selfHealing = true,
                ),
            )
        }
        if (!blocked && s.transportStarted && s.lastFailure == null && s.linksFlapping) {
            add(
                Problem(
                    "flapping", Severity.DEGRADED,
                    "Phones are found but links keep dropping",
                    "Farhop is restarting its radio to clear this. Moving closer to the other phone helps too.",
                    Fix.Automatic,
                ),
            )
        }
        if (!s.wifiOn) {
            add(
                Problem(
                    "wifi-off", Severity.INFO,
                    "Wi-Fi is off",
                    "Phones still link over Bluetooth. With Wi-Fi on, voice and big messages travel much faster.",
                    Fix.TurnOnWifi,
                ),
            )
        }
        if (s.wantsBackground && !s.batteryExempt) {
            oemKiller(s.manufacturer)?.let { (maker, comps) ->
                add(
                    Problem(
                        "oem-battery", Severity.INFO,
                        "$maker may stop Farhop in the background",
                        "This maker's own battery saver closes apps that Android would leave running, so friends may not reach you. Open its page and set Farhop to \"no restrictions\" / \"unrestricted\".",
                        Fix.OpenOemBattery(maker, comps),
                    ),
                )
            }
            add(
                Problem(
                    "battery", Severity.INFO,
                    "Android may pause Farhop in the background",
                    "Friends could miss you while the screen is off. Allow Farhop to run unrestricted; it still scans in short bursts to spare the battery.",
                    Fix.AllowBackground,
                ),
            )
        }
    }

    /** Known OEM background killers and the settings page that controls them. */
    fun oemKiller(manufacturer: String): Pair<String, List<Pair<String, String>>>? = when {
        manufacturer.contains("samsung") -> "Samsung" to listOf("com.samsung.android.lool" to "com.samsung.android.sm.battery.ui.BatteryActivity", "com.samsung.android.lool" to "com.samsung.android.sm.ui.battery.BatteryActivity")
        manufacturer.contains("xiaomi") || manufacturer.contains("redmi") || manufacturer.contains("poco") -> "Xiaomi" to listOf("com.miui.powerkeeper" to "com.miui.powerkeeper.ui.HiddenAppsConfigActivity", "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity")
        manufacturer.contains("huawei") || manufacturer.contains("honor") -> "Huawei" to listOf("com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity", "com.huawei.systemmanager" to "com.huawei.systemmanager.optimize.process.ProtectActivity")
        manufacturer.contains("oppo") || manufacturer.contains("realme") -> "Oppo" to listOf("com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity", "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity")
        manufacturer.contains("vivo") -> "Vivo" to listOf("com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity", "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")
        manufacturer.contains("oneplus") -> "OnePlus" to listOf("com.oneplus.security" to "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")
        else -> null
    }

    /**
     * Decides *when* to restart the radio. Two independent reasons:
     *
     *  - a reported failure (Nearby returned an error, or links keep failing):
     *    restart after a growing delay - 1 s, 5 s, 30 s, then every 2 min -
     *    reset as soon as the radio shows signs of life;
     *  - a stuck scan: discovery has been on for [stuckWindows] windows that
     *    found nobody, and at least [stuckAfterMs] has passed. Nearby is known
     *    to go quiet after a while; a restart wakes it up. Bounded so a phone
     *    that is simply alone restarts rarely and cheaply.
     *
     * Not thread-safe; the doctor calls it from one coroutine.
     */
    class RecoveryPlanner(
        private val steps: LongArray = longArrayOf(1_000, 5_000, 30_000, 120_000),
        private val windowMs: Long = 60_000,
        private val stuckWindows: Int = 4,
        private val stuckAfterMs: Long = 5 * 60_000,
    ) {
        /** Consecutive restart attempts since the radio last looked healthy. */
        var attempts: Int = 0
            private set

        /** Scan windows in a row (since the last reset) that found nobody. */
        var emptyWindows: Int = 0
            private set

        private var discovering = false
        private var windowStart = 0L
        private var foundInWindow = false
        private var stuckSince = 0L

        /** Delay before the next restart attempt, growing per attempt and capped. */
        fun nextDelayMs(): Long {
            val d = steps[attempts.coerceAtMost(steps.size - 1)]
            attempts++
            return d
        }

        /** The radio found or linked a phone: it works, forget the history. */
        fun onHealthy(now: Long) {
            attempts = 0
            emptyWindows = 0
            foundInWindow = true
            stuckSince = now
        }

        /** A peer was found in the current scan window. */
        fun onFound() {
            foundInWindow = true
            emptyWindows = 0
        }

        /** Discovery was switched on or off; an off edge closes the window. */
        fun onDiscovering(on: Boolean, now: Long) {
            if (on == discovering) return
            if (discovering) closeWindow()
            discovering = on
            windowStart = now
            foundInWindow = false
            if (stuckSince == 0L) stuckSince = now
        }

        /** The radio was just (re)started: start counting afresh. */
        fun onRestarted(now: Long) {
            emptyWindows = 0
            foundInWindow = false
            windowStart = now
            stuckSince = now
        }

        /**
         * Periodic check. Long continuous scans are split into [windowMs]
         * windows. Returns true when the scan looks stuck and a restart is due.
         */
        fun tick(now: Long, anyLinks: Boolean): Boolean {
            if (anyLinks) {
                emptyWindows = 0
                stuckSince = now
                return false
            }
            if (discovering && now - windowStart >= windowMs) {
                closeWindow()
                windowStart = now
            }
            return emptyWindows >= stuckWindows && now - stuckSince >= stuckAfterMs
        }

        private fun closeWindow() {
            emptyWindows = if (foundInWindow) 0 else emptyWindows + 1
            foundInWindow = false
        }
    }

    /**
     * Counts link failures over a sliding window; "flapping" means phones are
     * being found but links never come up. Three, not six: in the field Nearby's
     * Bluetooth got stuck returning I/O errors (8012) until a radio restart, and
     * waiting for six failures cost about 40 s of first contact. A restart keeps
     * existing links, and any success in the window still holds it off.
     */
    class FlapDetector(private val windowMs: Long = 120_000, private val threshold: Int = 3) {
        private val failures = ArrayDeque<Long>()
        private var lastSuccess = 0L

        fun onConnectFailed(now: Long) {
            failures.addLast(now)
            trim(now)
        }

        fun onConnected(now: Long) {
            lastSuccess = now
            failures.clear()
        }

        fun reset() = failures.clear()

        fun flapping(now: Long): Boolean {
            trim(now)
            return failures.size >= threshold && now - lastSuccess > windowMs
        }

        private fun trim(now: Long) {
            while (failures.isNotEmpty() && now - failures.first() > windowMs) failures.removeFirst()
        }
    }
}
