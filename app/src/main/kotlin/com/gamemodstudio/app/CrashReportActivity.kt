package com.gamemodstudio.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Pure Android View crash-viewer activity running in `:crash` process so any
 * startup/runtime exception shows a copyable stack trace instead of exiting silently.
 */
class CrashReportActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val trace = intent.getStringExtra(EXTRA_STACK_TRACE) ?: "Không có thông tin lỗi."

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0E14"))
            setPadding(40, 80, 40, 40)
        }

        val title = TextView(this).apply {
            text = "GameModStudio gặp lỗi khởi chạy"
            setTextColor(Color.parseColor("#F43F5E"))
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
        }

        val copyBtn = Button(this).apply {
            text = "Copy lỗi để gửi sửa"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("GameModStudio Crash", trace))
                Toast.makeText(this@CrashReportActivity, "Đã copy chi tiết lỗi", Toast.LENGTH_SHORT).show()
            }
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val body = TextView(this).apply {
            text = trace
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 12f
            typeface = Typeface.MONOSPACE
        }
        scroll.addView(body)

        root.addView(title)
        root.addView(copyBtn)
        root.addView(scroll)
        setContentView(root)
    }

    companion object {
        const val EXTRA_STACK_TRACE = "stack_trace"
    }
}
