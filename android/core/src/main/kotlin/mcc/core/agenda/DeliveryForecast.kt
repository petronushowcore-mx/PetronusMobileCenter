package mcc.core.agenda

import java.time.Duration

/**
 * 0.8.24: how long a request of this phone usually takes from its sending to its receipt. The delivery
 * goes through git and has no guaranteed time; the phone shows a forecast, the average over the last completed
 * requests, and says beside it that the time is not guaranteed. A time that is not known is a value of its own
 * ([Unknown]) and is never shown as a zero.
 */
sealed class DeliveryForecast {
    /** no completed request yet: nothing to take an average of */
    data object Unknown : DeliveryForecast()

    /** [usual]: the average over the last [of] completed requests, [of] from 1 to [LAST] */
    data class Usual(val usual: Duration, val of: Int) : DeliveryForecast()

    companion object {
        /** the average is taken over at most this many of the last completed requests */
        const val LAST = 5

        /** [completed]: the time from sending to receipt of every completed request, old first. A time that runs
         *  backwards (the phone's clock was moved) is not a measurement and is left out. */
        fun of(completed: List<Duration>): DeliveryForecast {
            val last = completed.filterNot { it.isNegative }.takeLast(LAST)
            if (last.isEmpty()) return Unknown
            return Usual(Duration.ofMillis(last.sumOf { it.toMillis() } / last.size), last.size)
        }
    }
}
