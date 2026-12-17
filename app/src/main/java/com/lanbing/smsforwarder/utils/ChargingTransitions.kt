package com.lanbing.smsforwarder.utils

/** Same fixed confirmation window as signal reminders; intermediate flapping never resets it. */
class ChargingTransitionTracker(initial: Boolean? = null, private val windowMillis: Long = 300_000L) {
    var stable: Boolean? = initial
        private set
    private var latest: Boolean? = initial
    private var windowStarted: Long? = null

    fun observe(charging: Boolean?, now: Long) {
        latest = charging
        if (stable == null && charging != null) {
            stable = charging
        } else if (windowStarted == null && charging != null && charging != stable) {
            windowStarted = now
        }
    }

    fun deadline(): Long? = windowStarted?.let { it + windowMillis }

    fun poll(now: Long): Boolean? {
        val deadline = deadline() ?: return null
        if (now < deadline) return null
        windowStarted = null
        val next = latest?.takeIf { it != stable } ?: return null
        stable = next
        return next
    }
}
