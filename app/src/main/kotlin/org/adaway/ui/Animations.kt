package org.adaway.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.view.View
import android.view.View.GONE
import android.view.View.INVISIBLE
import android.view.View.VISIBLE
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/**
 * View visibility and alpha transitions.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
object Animations {
    // Immediate setters need to cancel our fade, not unrelated animations on the view.
    // The animator's listener captures the view, so the value must also be weak.
    private val fades = WeakHashMap<View, WeakReference<ObjectAnimator>>()

    @JvmStatic
    fun showView(view: View) = fadeTo(view, VISIBLE)

    @JvmStatic
    fun hideView(view: View) = fadeTo(view, INVISIBLE)

    @JvmStatic
    fun removeView(view: View) = fadeTo(view, GONE)

    private fun fadeTo(view: View, visibility: Int) {
        val animator = ObjectAnimator.ofFloat(view, View.ALPHA, if (visibility == VISIBLE) 1f else 0f)
        animator.setAutoCancel(true)
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationStart(animation: Animator) {
                if (visibility == VISIBLE) view.visibility = VISIBLE
            }

            override fun onAnimationCancel(animation: Animator) {
                if (fades[view]?.get() === animation) fades.remove(view)
            }

            override fun onAnimationEnd(animation: Animator) {
                // Android also delivers onAnimationEnd after cancellation.
                if (fades[view]?.get() !== animation) return
                fades.remove(view)
                if (visibility != VISIBLE) view.visibility = visibility
            }
        })
        fades[view] = WeakReference(animator)
        animator.start()
    }

    @JvmStatic
    fun setShown(view: View) = setImmediately(view, VISIBLE)

    @JvmStatic
    fun setHidden(view: View) = setImmediately(view, INVISIBLE)

    @JvmStatic
    fun setRemoved(view: View) = setImmediately(view, GONE)

    private fun setImmediately(view: View, visibility: Int) {
        fades.remove(view)?.get()?.cancel()
        view.visibility = visibility
        view.alpha = if (visibility == VISIBLE) 1f else 0f
    }
}
