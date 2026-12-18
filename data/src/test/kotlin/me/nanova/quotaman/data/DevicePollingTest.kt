package me.nanova.quotaman.data

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DevicePollingTest {
    @Test fun temporaryOutageBacksOffAndResumesPolling() = runBlocking {
        val waits = mutableListOf<Long>()
        val result = pollDeviceCode(5, { waits.add(it) }) {
            when (waits.size) {
                1 -> throw SocketTimeoutException()
                2 -> throw UnknownHostException()
                else -> "approved"
            }
        }
        assertEquals(listOf(5000L, 10000L, 20000L), waits)
        assertEquals("approved", result)
    }

    @Test fun persistentTimeoutStopsAfterTwoRetries() {
        var attempts = 0
        assertThrows(SocketTimeoutException::class.java) {
            runBlocking {
                pollDeviceCode<Unit>(5, {}) {
                    attempts++
                    throw SocketTimeoutException()
                }
            }
        }
        assertEquals(3, attempts)
    }

    @Test fun transientHttpStatusBacksOffAndResumesPolling() = runBlocking {
        val waits = mutableListOf<Long>()
        var attempts = 0
        val result = pollDeviceCode(5, { waits.add(it) }) {
            if (++attempts < 3) throw TransientHttpException(429) else "approved"
        }
        assertEquals(listOf(5000L, 10000L, 20000L), waits)
        assertEquals("approved", result)
    }

    @Test fun persistentHttpStatusStopsAfterTwoRetries() {
        var attempts = 0
        val error = assertThrows(TransientHttpException::class.java) {
            runBlocking {
                pollDeviceCode<Unit>(5, {}) {
                    attempts++
                    throw TransientHttpException(503)
                }
            }
        }
        assertEquals(503, error.code)
        assertEquals(3, attempts)
    }

    @Test fun otherFailuresAreNotRetried() {
        var attempts = 0
        assertThrows(IOException::class.java) {
            runBlocking {
                pollDeviceCode<Unit>(5, {}) {
                    attempts++
                    throw IOException()
                }
            }
        }
        assertEquals(1, attempts)
    }

    @Test fun cancellationDuringBackoffStopsPolling() {
        var attempts = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                pollDeviceCode<Unit>(5, { if (attempts > 0) throw CancellationException() }) {
                    attempts++
                    throw SocketTimeoutException()
                }
            }
        }
        assertEquals(1, attempts)
    }
}
