package org.adaway.model.error

import org.adaway.model.adblocking.AdBlockModel
import org.adaway.model.error.HostError.DOWNLOAD_FAILED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class HostErrorExceptionTest {
    @Test
    fun singleArgumentConstructorAllowsTheCauseToBeAttachedLater() {
        val failure = HostErrorException(DOWNLOAD_FAILED)
        val cause = IOException()
        failure.initCause(cause)
        assertSame(cause, failure.cause)
        assertSame(DOWNLOAD_FAILED, failure.getError())
        assertEquals("An host error DOWNLOAD_FAILED occurred", failure.message)
    }

    @Test
    fun explicitCauseIsFinalEvenWhenNull() {
        for (cause in listOf(IOException(), null)) {
            val failure = HostErrorException(DOWNLOAD_FAILED, cause)
            assertSame(cause, failure.cause)
            assertSame(DOWNLOAD_FAILED, failure.getError())
            assertThrows(IllegalStateException::class.java) { failure.initCause(IOException()) }
        }
    }

    @Test
    fun protectionOperationsDeclareCheckedFailuresForJavaCallers() {
        for (name in listOf("apply", "revert", "applyAfterBackgroundRefresh")) {
            val method = AdBlockModel::class.java.getDeclaredMethod(name)
            assertEquals(name, listOf(HostErrorException::class.java), method.exceptionTypes.toList())
        }
    }
}
