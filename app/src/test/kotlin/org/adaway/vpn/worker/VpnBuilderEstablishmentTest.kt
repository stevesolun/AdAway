package org.adaway.vpn.worker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class VpnBuilderEstablishmentTest {
    @Test
    fun retiredBuilderReturningFromConfigurationCannotReplaceANewerTunnel() {
        val active = AtomicBoolean(true)
        val opens = AtomicInteger()
        val replacement = Closeable {}
        active.set(false)
        val current = VpnBuilder.establishIfActive({ true }) {
            opens.incrementAndGet()
            replacement
        }

        // The earlier worker has just finished enumerating applications, even though
        // the platform call consumed its interrupt and its replacement is already up.
        assertThrows(InterruptedException::class.java) {
            VpnBuilder.establishIfActive(active::get) {
                opens.incrementAndGet()
                Closeable {}
            }
        }
        assertSame(replacement, current)
        assertEquals(1, opens.get())
    }

    @Test
    fun retirementDuringPlatformCallClosesItsResultBeforeReplacementEnters() {
        val active = AtomicBoolean(true)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val replacing = CountDownLatch(1)
        val replacementEntered = CountDownLatch(1)
        val closes = AtomicInteger()
        val executor = Executors.newFixedThreadPool(2)
        try {
            val old = executor.submit {
                assertThrows(InterruptedException::class.java) {
                    VpnBuilder.establishIfActive(active::get) {
                        entered.countDown()
                        assertTrue(release.await(5, TimeUnit.SECONDS))
                        Closeable { closes.incrementAndGet() }
                    }
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            active.set(false)
            val next = executor.submit {
                replacing.countDown()
                VpnBuilder.establishIfActive({ true }) {
                    replacementEntered.countDown()
                    assertEquals(1, closes.get())
                    Closeable {}
                }.close()
            }
            assertTrue(replacing.await(5, TimeUnit.SECONDS))
            assertFalse(replacementEntered.await(100, TimeUnit.MILLISECONDS))
            release.countDown()
            old.get(5, TimeUnit.SECONDS)
            next.get(5, TimeUnit.SECONDS)
            assertEquals(1, closes.get())
        } finally {
            release.countDown()
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        }
    }

    @Test
    fun shutdownInterruptsAWaitingWorkerWithoutWaitingForThePlatformCall() {
        val executor = Executors.newSingleThreadExecutor()
        val waiting = CountDownLatch(1)
        try {
            VpnBuilder.establishIfActive({ true }) {
                val waiter = executor.submit {
                    assertThrows(InterruptedException::class.java) {
                        waiting.countDown()
                        VpnBuilder.establishIfActive<Closeable>({ true }) {
                            throw AssertionError("Interrupted worker entered establish()")
                        }
                    }
                }
                assertTrue(waiting.await(5, TimeUnit.SECONDS))
                executor.shutdownNow()
                // As in stop(), the waiter must be able to exit before this call returns.
                waiter.get(5, TimeUnit.SECONDS)
                Closeable {}
            }.close()
        } finally {
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        }
    }
}
