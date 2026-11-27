package com.omarea.common.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import com.omarea.common.R
import java.lang.ref.WeakReference

/**
 * Unified Scene-styled overlay toast across all modules, with system Toast fallback in background.
 */
object AppToast {
    private val handler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var initialized = false
    private var lastToast: Toast? = null
    private var currentActivityRef: WeakReference<Activity>? = null
    private var overlayToastRef: WeakReference<View>? = null
    private var hideOverlayRunnable: Runnable? = null

    @JvmStatic
    fun init(app: Application) {
        appContext = app.applicationContext
        if (initialized) return
        initialized = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                currentActivityRef = WeakReference(activity)
            }

            override fun onActivityPaused(activity: Activity) {
                if (currentActivityRef?.get() === activity) {
                    removeOverlayToastNow()
                    currentActivityRef = null
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    private fun resolveActiveActivity(context: Context?): Activity? {
        if (context is Activity && !context.isFinishing && !context.isDestroyed) {
            return context
        }
        val resumed = currentActivityRef?.get() ?: return null
        if (resumed.isFinishing || resumed.isDestroyed) return null
        return resumed
    }

    private fun showOverlayToast(context: Context?, message: CharSequence, duration: Int): Boolean {
        val activity = resolveActiveActivity(context) ?: return false
        val decor = activity.window?.decorView as? ViewGroup ?: return false

        removeOverlayToastNow()

        val toastView = LayoutInflater.from(activity).inflate(R.layout.layout_scene_toast, decor, false)
        toastView.findViewById<TextView>(R.id.toast_message).text = message
        toastView.alpha = 0f
        toastView.translationY = 18f
        decor.addView(toastView)
        overlayToastRef = WeakReference(toastView)

        toastView.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(180)
            .start()

        val delay = if (duration == Toast.LENGTH_LONG) 3200L else 1800L
        val runnable = Runnable {
            toastView.animate()
                .alpha(0f)
                .translationY(12f)
                .setDuration(160)
                .withEndAction {
                    (toastView.parent as? ViewGroup)?.removeView(toastView)
                    if (overlayToastRef?.get() === toastView) {
                        overlayToastRef = null
                    }
                }
                .start()
        }
        hideOverlayRunnable = runnable
        handler.postDelayed(runnable, delay)
        return true
    }

    private fun removeOverlayToastNow() {
        hideOverlayRunnable?.let { handler.removeCallbacks(it) }
        hideOverlayRunnable = null
        overlayToastRef?.get()?.let { old ->
            old.animate().cancel()
            (old.parent as? ViewGroup)?.removeView(old)
        }
        overlayToastRef = null
    }

    @JvmStatic
    @JvmOverloads
    fun show(context: Context?, message: CharSequence?, duration: Int = Toast.LENGTH_SHORT) {
        if (message.isNullOrEmpty()) return
        val fallbackCtx = context?.applicationContext ?: appContext
        handler.post {
            if (!showOverlayToast(context, message, duration) && fallbackCtx != null) {
                lastToast?.cancel()
                lastToast = Toast.makeText(fallbackCtx, message, duration).apply { show() }
            }
        }
    }

    @JvmStatic
    @JvmOverloads
    fun show(context: Context?, resId: Int, duration: Int = Toast.LENGTH_SHORT) {
        val ctx = context ?: appContext ?: return
        val msg = try {
            ctx.getString(resId)
        } catch (_: Exception) {
            return
        }
        show(context, msg, duration)
    }
}
