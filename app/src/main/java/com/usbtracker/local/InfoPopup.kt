package com.usbtracker.local

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

/** Small, reusable on-demand help affordance for the minimal UI. */
internal object InfoPopup {
    fun icon(activity: Activity, message: String): TextView = TextView(activity).apply {
        text = "i"
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(Color.rgb(90, 220, 205))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.rgb(18, 34, 49))
            setStroke(dp(activity, 1), Color.rgb(48, 83, 101))
        }
        contentDescription = "More information"
        tooltipText = "More information"
        isClickable = true
        isFocusable = true
        setOnClickListener { show(activity, this, message) }
    }

    private fun show(activity: Activity, anchor: View, message: String) {
        if (activity.isFinishing || activity.isDestroyed || message.isBlank()) return

        val overlay = FrameLayout(activity).apply {
            setBackgroundColor(Color.argb(172, 2, 8, 15))
            isClickable = true
            isFocusable = true
        }

        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 18), dp(activity, 16), dp(activity, 18), dp(activity, 18))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(22, 36, 53), Color.rgb(13, 23, 37))).apply {
                cornerRadius = dp(activity, 20).toFloat()
                setStroke(dp(activity, 1), Color.rgb(53, 77, 99))
            }
            elevation = dp(activity, 18).toFloat()
            isClickable = true
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(activity).apply {
            text = "INFO"
            textSize = 10f
            letterSpacing = 0.08f
            setTextColor(Color.rgb(90, 220, 205))
            setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val close = TextView(activity).apply {
            text = "×"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(194, 211, 226))
            contentDescription = "Close information"
            isClickable = true
            isFocusable = true
            setPadding(dp(activity, 8), 0, dp(activity, 2), 0)
        }
        header.addView(close, LinearLayout.LayoutParams(dp(activity, 34), dp(activity, 34)))
        panel.addView(header)

        val body = TextView(activity).apply {
            text = message.trim()
            textSize = 14f
            setTextColor(Color.rgb(218, 230, 241))
            setLineSpacing(dp(activity, 2).toFloat(), 1f)
            includeFontPadding = true
        }
        panel.addView(body, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(activity, 10) })

        val width = minOf(dp(activity, 340), activity.resources.displayMetrics.widthPixels - dp(activity, 36))
        overlay.addView(panel, FrameLayout.LayoutParams(
            width.coerceAtLeast(dp(activity, 240)),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ).apply {
            leftMargin = dp(activity, 18)
            rightMargin = dp(activity, 18)
        })

        val popup = PopupWindow(
            overlay,
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            true
        ).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            isFocusable = true
        }
        overlay.setOnClickListener { popup.dismiss() }
        panel.setOnClickListener { /* Consume taps inside the floating panel. */ }
        close.setOnClickListener { popup.dismiss() }
        popup.showAtLocation(anchor.rootView, Gravity.CENTER, 0, 0)
    }

    private fun dp(activity: Activity, value: Int): Int =
        (value * activity.resources.displayMetrics.density).toInt()
}
