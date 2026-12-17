package com.nakib.halkaboard

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Minimal settings / setup screen. Programmatic views, no libraries. */
class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24.dp(), 32.dp(), 24.dp(), 24.dp())
            setBackgroundColor(Color.parseColor("#16181D"))
        }

        root.addView(TextView(this).apply {
            text = "HalkaBoard"
            textSize = 30f
            setTextColor(Color.parseColor("#F5A623"))
            gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "হালকা কিবোর্ড — কম RAM-এর ফোনের জন্য\nA light keyboard for low-RAM phones"
            textSize = 15f
            setTextColor(Color.parseColor("#C9CED6"))
            gravity = Gravity.CENTER
            setPadding(0, 8.dp(), 0, 24.dp())
        })

        fun bigButton(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            textSize = 16f
            setPadding(0, 14.dp(), 0, 14.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 14.dp() }
            setOnClickListener { action() }
        }

        root.addView(bigButton("১. কিবোর্ড চালু করো (Enable keyboard)") {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        })
        root.addView(bigButton("২. HalkaBoard বেছে নাও (Switch keyboard)") {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        })

        root.addView(TextView(this).apply {
            text = """
                কীভাবে ব্যবহার করবে:
                1. উপরের প্রথম বাটনে গিয়ে HalkaBoard চালু করো।
                2. দ্বিতীয় বাটনে HalkaBoard বেছে নাও।
                3. EN / BN বাটনে English আর অভ্র বদলাও।
                   অভ্রতে ইংরেজি অক্ষরে লিখলেই বাংলা হবে —
                   যেমন: ami → আমি, kemon acho → কেমন আছো
                4. উপরের বারে Copy, Paste, Cut, Select All আছে।
                5. হাসিমুখের বাটনে ইমোজি, ?123 বাটনে নম্বর ও চিহ্ন।

                How to use:
                1. Enable HalkaBoard from the first button.
                2. Select HalkaBoard from the second button.
                3. EN / বাং toggles English and Bangla (Avro phonetic).
                4. Toolbar: Copy, Paste, Cut, Select All.
                5. Smiley button for emoji, ?123 for numbers & symbols.

                HalkaBoard ইন্টারনেট ব্যবহার করে না। তোমার লেখা
                ফোনের বাইরে কোথাও যায় না।
                HalkaBoard has no internet permission. Nothing you
                type ever leaves your phone.
            """.trimIndent()
            textSize = 15f
            setTextColor(Color.parseColor("#E8EBF0"))
            setLineSpacing(0f, 1.35f)
            setPadding(0, 12.dp(), 0, 0)
        })

        setContentView(ScrollView(this).apply { addView(root) })
    }
}
