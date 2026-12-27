package mcc.core

import java.time.Duration
import mcc.core.agenda.DeliveryForecast
import org.junit.Assert.*
import org.junit.Test

/** 0.8.24: the delivery of a request has no guaranteed time; the phone shows a forecast, the average of
 *  its last five completed requests, and a time that is not known is a value of its own, never a zero. */
class DeliveryForecastTest {
    private fun s(seconds: Long) = Duration.ofSeconds(seconds)

    @Test fun theForecastIsTheAverageOfTheLastFiveCompletedRequests() {
        assertEquals(DeliveryForecast.Usual(s(30), 1), DeliveryForecast.of(listOf(s(30))))
        assertEquals(DeliveryForecast.Usual(s(20), 2), DeliveryForecast.of(listOf(s(10), s(30))))
        // six completed: the oldest is left out, (20 + 30 + 40 + 50 + 60) / 5 = 40 and not 35 of all six
        assertEquals(DeliveryForecast.Usual(s(40), 5), DeliveryForecast.of(listOf(10L, 20L, 30L, 40L, 50L, 60L).map { s(it) }))
        assertEquals(5, DeliveryForecast.LAST)
    }

    @Test fun withoutACompletedRequestTheForecastIsUnknownAndNotAZero() {
        val none = DeliveryForecast.of(emptyList())
        assertSame(DeliveryForecast.Unknown, none)
        assertFalse("unknown is not a time of zero", none is DeliveryForecast.Usual)
        // a request answered within the same millisecond is a measurement: its zero is a time, and is not «unknown»
        assertEquals(DeliveryForecast.Usual(Duration.ZERO, 1), DeliveryForecast.of(listOf(Duration.ZERO)))
    }

    @Test fun aTimeThatRunsBackwardsIsNotAMeasurement() {
        // the phone's clock was moved between the sending and the receipt
        assertSame(DeliveryForecast.Unknown, DeliveryForecast.of(listOf(s(-5))))
        assertEquals(DeliveryForecast.Usual(s(30), 1), DeliveryForecast.of(listOf(s(-5), s(30))))
    }
}
