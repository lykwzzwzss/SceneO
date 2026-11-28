package com.omarea.common.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.UiModeManager
import android.content.Context
import android.content.ContextWrapper
import android.content.DialogInterface
import android.graphics.LightingColorFilter
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.util.Log
import android.view.*
import android.view.animation.DecelerateInterpolator
import java.util.concurrent.Executors
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import com.omarea.common.R

class DialogHelper {
    class DialogButton(public val text: String, public val onClick: Runnable? = null, public val dismiss: Boolean = true) {
    }

    class DialogWrap(private val d: AlertDialog) {
        public val context = dialog.context
        private var mCancelable = true
        public val isCancelable: Boolean
            get () {
                return mCancelable
            }

        public fun setCancelable(cancelable: Boolean): DialogWrap {
            mCancelable = cancelable
            d.setCancelable(cancelable)

            return this
        }

        public fun setOnDismissListener(onDismissListener: DialogInterface.OnDismissListener): DialogWrap {
            d.setOnDismissListener(onDismissListener)

            return this
        }

        public val dialog: AlertDialog
            get() {
                return d
            }

        public fun dismiss() {
            try {
                d.dismiss()
            } catch (ex: Exception) {
            }
        }

        public fun hide() {
            try {
                d.hide()
            } catch (ex: Exception) {
            }
        }

        public val isShowing: Boolean
            get() {
                return d.isShowing()
            }
    }

    companion object {
        // 是否禁用模糊背景
        public var disableBlurBg = false

        private fun Context.findActivity(): Activity? {
            var ctx: Context? = this
            while (ctx is ContextWrapper) {
                if (ctx is Activity) return ctx
                ctx = ctx.baseContext
            }
            return ctx as? Activity
        }

        fun animDialog(dialog: AlertDialog?): DialogWrap? {
            if (dialog != null && !dialog.isShowing) {
                val act = dialog.context.findActivity()
                if (act != null && (act.isFinishing || act.isDestroyed)) {
                    return DialogWrap(dialog)
                }
                dialog.window?.run {
                    setWindowAnimations(R.style.windowAnim)
                }
                try { dialog.show() } catch (_: WindowManager.BadTokenException) {}
            }
            return if (dialog != null) DialogWrap(dialog) else null
        }

        fun animDialog(builder: AlertDialog.Builder): DialogWrap {
            val dialog = builder.create()
            animDialog(dialog)
            return DialogWrap(dialog)
        }

        fun helpInfo(context: Context, message: String, onDismiss: Runnable? = null): DialogWrap {
            return helpInfo(context, context.getString(R.string.help_title), message, onDismiss)
        }

        fun helpInfo(context: Context, title: String, message: String, onDismiss: Runnable? = null): DialogWrap {
            val layoutInflater = LayoutInflater.from(context)
            val dialog = layoutInflater.inflate(R.layout.dialog_help_info, null)

            (dialog.findViewById(R.id.confirm_title) as TextView).run {
                if (title.isNotEmpty()) {
                    text = title
                    visibility = View.VISIBLE
                } else {
                    visibility = View.GONE
                }
            }

            (dialog.findViewById(R.id.confirm_message) as TextView).run {
                if (message.isNotEmpty()) {
                    text = message
                    visibility = View.VISIBLE
                } else {
                    visibility = View.GONE
                }
            }

            val d = customDialog(context, dialog, onDismiss == null)
            (dialog.findViewById(R.id.btn_confirm) as View).run {
                if (onDismiss != null) {
                    d.setOnDismissListener {
                        onDismiss.run()
                    }
                }
                setOnClickListener {
                    d.dismiss()
                }
            }

            return d
        }

        fun helpInfo(context: Context,
                  title: String = "",
                  message: String = "",
                  contentView: View,
                  onConfirm: Runnable? = null): DialogWrap {
            val view = getCustomDialogView(context, R.layout.dialog_help_info, title, message, contentView)

            val dialog = customDialog(context, view)
            view.findViewById<View>(R.id.btn_confirm).setOnClickListener {
                dialog.dismiss()
                onConfirm?.run()
            }

            return dialog
        }

        fun confirm(context: Context,
                    title: String = "",
                    message: String = "",
                    onConfirm: Runnable? = null,
                    onCancel: Runnable? = null): DialogWrap {
            return openContinueAlert(context, R.layout.dialog_confirm, title, message, onConfirm, onCancel)
        }

        fun warning(context: Context,
                    title: String = "",
                    message: String = "",
                    onConfirm: Runnable? = null,
                    onCancel: Runnable? = null): DialogWrap {
            return openContinueAlert(context, R.layout.dialog_warning, title, message, onConfirm, onCancel)
        }

        private fun getCustomDialogView(context: Context,
                                        layout: Int,
                                        title: String = "",
                                        message: String = "",
                                        contentView: View? = null): View {

            val view = LayoutInflater.from(context).inflate(layout, null)
            view.findViewById<TextView?>(R.id.confirm_title)?.run {
                if (title.isEmpty()) {
                    visibility = View.GONE
                } else {
                    setText(title)
                }
            }

            view.findViewById<TextView?>(R.id.confirm_message)?.run {
                if (message.isEmpty()) {
                    visibility = View.GONE
                } else {
                    setText(message)
                }
            }

            if (contentView != null) {
                view.findViewById<FrameLayout?>(R.id.confirm_custom_view)?.addView(contentView)
            }

            return view
        }

        fun confirm(context: Context,
                    title: String = "",
                    message: String = "",
                    contentView: View? = null,
                    onConfirm: Runnable? = null,
                    onCancel: Runnable? = null): DialogWrap {
            val view = getCustomDialogView(context, R.layout.dialog_confirm, title, message, contentView)

            val dialog = customDialog(context, view)
            view.findViewById<View>(R.id.btn_cancel).setOnClickListener {
                dialog.dismiss()
                onCancel?.run()
            }
            view.findViewById<View>(R.id.btn_confirm).setOnClickListener {
                dialog.dismiss()
                onConfirm?.run()
            }

            return dialog
        }

        fun confirm(context: Context,
                    title: String = "",
                    message: String = "",
                    onConfirm: DialogButton? = null,
                    onCancel: DialogButton? = null): DialogWrap {
            return confirm(context, title, message, null, onConfirm, onCancel)
        }

        fun confirm(context: Context,
                    title: String = "",
                    message: String = "",
                    contentView: View? = null,
                    onConfirm: DialogButton? = null,
                    onCancel: DialogButton? = null): DialogWrap {
            val view = getCustomDialogView(context, R.layout.dialog_confirm, title, message, contentView)

            val dialog = customDialog(context, view)

            val btnConfirm = view.findViewById<TextView?>(R.id.btn_confirm)
            if (onConfirm != null) {
                btnConfirm?.text = onConfirm.text
            }
            btnConfirm?.setOnClickListener {
                if (onConfirm != null) {
                    if (onConfirm.dismiss) {
                        dialog.dismiss()
                    }
                    onConfirm.onClick?.run()
                } else {
                    dialog.dismiss()
                }
            }


            val btnCancel = view.findViewById<TextView?>(R.id.btn_cancel)
            if (onCancel != null) {
                btnCancel?.text = onCancel.text
            }
            btnCancel.setOnClickListener {
                if (onCancel != null) {
                    if (onCancel.dismiss) {
                        dialog.dismiss()
                    }
                    onCancel.onClick?.run()
                } else {
                    dialog.dismiss()
                }
            }

            return dialog
        }

        fun confirm(context: Context, contentView: View? = null, onConfirm: DialogButton? = null, onCancel: DialogButton? = null): DialogWrap {
            return this.confirm(context, "", "", contentView, onConfirm, onCancel)
        }

        private fun getWindowBackground(context: Context, defaultColor: Int = Color.TRANSPARENT): Int {
            // val attrsArray = intArrayOf(android.R.attr.windowBackground)
            val attrsArray = intArrayOf(android.R.attr.background)
            val typedArray = context.obtainStyledAttributes(attrsArray)
            val color = typedArray.getColor(0, defaultColor)
            typedArray.recycle()
            return color
        }

        // 设置点击空白区域关闭弹窗
        private fun setOutsideTouchDismiss(view: View, dialogWrap: DialogWrap): DialogWrap {
            val dialog = dialogWrap.dialog
            val rootView = dialog.window?.decorView
            rootView?.setOnTouchListener(object : View.OnTouchListener {
                override fun onTouch(v: View?, event: MotionEvent?): Boolean {
                    if (event != null && event.action == MotionEvent.ACTION_UP) {
                        val x = event.x.toInt()
                        val y = event.y.toInt()
                        val rect = Rect()
                        view.getGlobalVisibleRect(rect)
                        if (!rect.contains(x, y)) {
                            // TODO: 从何获取呢...
                            val mCancelable = dialogWrap.isCancelable // false
                            if (mCancelable) {
                                dialogWrap.dismiss()
                            }
                        }
                        return true
                    }
                    return false
                }
            })

            return dialogWrap
        }

        private fun getStatusBarColor(context: Context): Int {
            val defaultColor = Color.WHITE
            val attrsArray = intArrayOf(android.R.attr.statusBarColor)
            val typedArray = context.obtainStyledAttributes(attrsArray)
            val color = typedArray.getColor(0, defaultColor)
            typedArray.recycle()
            return color
        }

        private fun openContinueAlert(context: Context,
                                      layout: Int,
                                      title: String = "",
                                      message: String = "",
                                      onConfirm: Runnable? = null,
                                      onCancel: Runnable? = null): DialogWrap {
            val view = getCustomDialogView(context, layout, title, message, null)

            val dialog = customDialog(context, view)
            view.findViewById<View?>(R.id.btn_cancel)?.setOnClickListener {
                dialog.dismiss()
                onCancel?.run()
            }
            view.findViewById<View?>(R.id.btn_confirm)?.setOnClickListener {
                dialog.dismiss()
                onConfirm?.run()
            }

            return dialog
        }

        fun confirmBlur(context: Activity,
                        title: String = "",
                        message: String = "",
                        onConfirm: Runnable? = null,
                        onCancel: Runnable? = null): DialogWrap {
            return openContinueAlert(context, R.layout.dialog_confirm, title, message, onConfirm, onCancel)
        }

        fun alert(context: Context,
                  title: String = "",
                  message: String = "",
                  onConfirm: Runnable? = null): DialogWrap {
            return openContinueAlert(context, R.layout.dialog_alert, title, message, onConfirm, null)
        }

        fun alert(context: Context,
                  title: String = "",
                  message: String = "",
                  contentView: View,
                  onConfirm: Runnable? = null): DialogWrap {
            val view = getCustomDialogView(context, R.layout.dialog_alert, title, message, contentView)

            val dialog = customDialog(context, view)
            view.findViewById<View>(R.id.btn_confirm).setOnClickListener {
                dialog.dismiss()
                onConfirm?.run()
            }

            return dialog
        }

        private val blurExecutor = Executors.newSingleThreadExecutor()

        fun customDialog(context: Context, view: View, cancelable: Boolean = true): DialogWrap {
            val useBlur = (
                        context is Activity &&
                        context.window.attributes.flags and WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER == 0
                    )

            val dialog = (if (useBlur) {
                AlertDialog.Builder(context, R.style.custom_alert_dialog)
            } else {
                AlertDialog.Builder(context)
            }).setView(view).setCancelable(cancelable).create()

            val hostActivity = context.findActivity()
            if (hostActivity != null) {
                if (hostActivity.isFinishing || hostActivity.isDestroyed) {
                    return DialogWrap(dialog)
                }
                if (ValueAnimator.areAnimatorsEnabled()) {
                    view.alpha = 0f
                    view.scaleX = 0.94f
                    view.scaleY = 0.94f
                    val vto = view.viewTreeObserver
                    if (vto != null && vto.isAlive) {
                        vto.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                            override fun onPreDraw(): Boolean {
                                val obs = view.viewTreeObserver
                                if (obs != null && obs.isAlive) {
                                    obs.removeOnPreDrawListener(this)
                                }
                                view.pivotX = view.width * 0.5f
                                view.pivotY = view.height * 0.5f
                                view.animate()
                                    .scaleX(1f)
                                    .scaleY(1f)
                                    .alpha(1f)
                                    .setDuration(180L)
                                    .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
                                    .withLayer()
                                    .start()
                                return true
                            }
                        })
                    } else {
                        view.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .alpha(1f)
                            .setDuration(180L)
                            .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
                            .withLayer()
                            .start()
                    }

                }
                try {
                    dialog.show()
                } catch (_: WindowManager.BadTokenException) {
                    return DialogWrap(dialog)
                }
                dialog.window?.run {
                    setWindowBlurBg(this, hostActivity)
                    decorView.run {
                        systemUiVisibility = hostActivity.window.decorView.systemUiVisibility // View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    }

                    /*
                    // 隐藏状态栏和导航栏
                    decorView.run {
                        systemUiVisibility = View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        setOnSystemUiVisibilityChangeListener {
                            var uiOptions = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or  //布局位于状态栏下方
                                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or  //全屏
                                    View.SYSTEM_UI_FLAG_FULLSCREEN or  //隐藏导航栏
                                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            uiOptions = uiOptions or 0x00001000
                            systemUiVisibility = uiOptions
                        }
                    }
                    */

                    // setWindowAnimations(R.style.windowAnim2)
                }
            } else {
                dialog.window?.run {
                    setWindowAnimations(R.style.windowAnim2)
                }
                try { dialog.show() } catch (_: WindowManager.BadTokenException) { return DialogWrap(dialog) }
                dialog.window?.run {
                    setBackgroundDrawableResource(android.R.color.transparent)
                }
            }

            return setOutsideTouchDismiss(view, DialogWrap(dialog).setCancelable(cancelable))
        }

        private fun isNightMode(context: Context): Boolean {
            val nightMode = AppCompatDelegate.getDefaultNightMode()
            if (nightMode == AppCompatDelegate.MODE_NIGHT_YES) {
                return true
            } else if (
                    nightMode == AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM ||
                    nightMode == AppCompatDelegate.MODE_NIGHT_UNSPECIFIED
            ) {
                val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
                return uiModeManager.nightMode == UiModeManager.MODE_NIGHT_YES
            } else {
                return false
            }
        }

        fun setWindowBlurBg(window: Window, activity: Activity) {
            val wallpaperMode = activity.window.attributes.flags and
                WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER != 0
            val backgroundColor = runCatching { getWindowBackground(activity) }.getOrDefault(Color.TRANSPARENT)
            val solidColor = when {
                backgroundColor != Color.TRANSPARENT -> backgroundColor
                window.isFloating -> Color.TRANSPARENT
                wallpaperMode || isNightMode(activity) -> Color.rgb(18, 18, 18)
                else -> Color.rgb(245, 245, 245)
            }
            val originalDim = window.attributes.dimAmount
            if (disableBlurBg || wallpaperMode) {
                window.setBackgroundDrawable(ColorDrawable(solidColor))
                if (solidColor == Color.TRANSPARENT && window.isFloating) window.setDimAmount(0.9f)
                return
            }

            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

            val dialogDecor = window.decorView
            dialogDecor.postOnAnimation {
                dialogDecor.postOnAnimation capture@{
                    if (!dialogDecor.isAttachedToWindow || activity.isDestroyed || activity.isFinishing) return@capture
                    val snapshot = FastBlurUtility.captureDialogBackdrop(activity.window.decorView) ?: return@capture
                    blurExecutor.execute {
                        val blurred = runCatching { FastBlurUtility.blurDialogBackdrop(snapshot) }.getOrNull()
                        if (blurred !== snapshot) snapshot.recycle()
                        if (blurred != null) activity.runOnUiThread {
                            if (dialogDecor.isAttachedToWindow && !activity.isDestroyed && !activity.isFinishing) {
                                val drawable = BitmapDrawable(activity.resources, blurred)
                                drawable.gravity = Gravity.FILL
                                drawable.setFilterBitmap(true)
                                drawable.colorFilter = LightingColorFilter(0xFFF2F2F2.toInt(), 0)
                                window.setDimAmount(originalDim)
                                if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                                    val transition = android.graphics.drawable.TransitionDrawable(
                                        arrayOf(ColorDrawable(Color.TRANSPARENT), drawable)
                                    )
                                    transition.isCrossFadeEnabled = true
                                    window.setBackgroundDrawable(transition)
                                    transition.startTransition(140)
                                } else {
                                    window.setBackgroundDrawable(drawable)
                                }
                            } else {
                                blurred.recycle()
                            }
                        }
                    }
                }
            }
        }
    }
}
