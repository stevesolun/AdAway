package org.adaway.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class AnimationsInstrumentedTest {
    @Test
    fun laterVisibilityRequestsWinEvenAfterEarlierFadesWouldHaveEnded() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ended = CountDownLatch(1)
        lateinit var views: List<View>
        instrumentation.runOnMainSync {
            views = List(6) { View(instrumentation.targetContext) }
            Animations.hideView(views[0])
            Animations.setShown(views[0])
            Animations.removeView(views[1])
            Animations.setHidden(views[1])
            Animations.setHidden(views[2])
            Animations.showView(views[2])
            assertEquals(View.VISIBLE, views[2].visibility)
            Animations.setRemoved(views[2])
            Animations.removeView(views[3])
            Animations.showView(views[3])
            Animations.hideView(views[4])
            Animations.removeView(views[5])

            // A later animation on the same frame clock accounts for the device's duration scale.
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration += 100L
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = ended.countDown()
                })
                start()
            }
        }
        assertTrue("Animation clock did not finish", ended.await(10, TimeUnit.SECONDS))
        instrumentation.runOnMainSync {
            val expected = listOf(View.VISIBLE, View.INVISIBLE, View.GONE, View.VISIBLE, View.INVISIBLE, View.GONE)
            for ((index, view) in views.withIndex()) {
                assertEquals("visibility of view $index", expected[index], view.visibility)
                assertEquals("alpha of view $index", if (expected[index] == View.VISIBLE) 1f else 0f, view.alpha, 0f)
            }
        }
    }
}
