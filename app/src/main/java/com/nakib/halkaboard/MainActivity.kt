package com.nakib.halkaboard

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.Gravity as ViewGravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.ScrollView
import android.widget.TextView

/**
 * HalkaBoard setup / settings screen. Dark, minimal, matching the
 * keyboard's black Lucide aesthetic. Plain Activity, programmatic
 * views, no libraries, no image assets.
 */
class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var statusDot: View

    private val bg = Color.parseColor("#0E0F12")
    private val card = Color.parseColor("#1A1C21")
    private val cardStroke = Color.parseColor("#262A31")
    private val textMain = Color.parseColor("#F2F4F7")
    private val textMuted = Color.parseColor("#9AA3AF")
    private val accent = Color.parseColor("#F5A623")
    private val green = Color.parseColor("#3FB970")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        fun Int.dp() = (this * dp).toInt()

        fun rounded(fill: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius.dp().toFloat()
            setColor(fill)
            if (stroke != null) setStroke(1.dp(), stroke)
        }

        fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, 1.35f)
        }

        fun cardView(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(card, 18, cardStroke)
            setPadding(18.dp(), 16.dp(), 18.dp(), 16.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = 14.dp() }
        }

        fun sectionTitle(s: String) = text(s, 13f, accent, bold = true).apply {
            letterSpacing = 0.08f
            setPadding(0, 0, 0, 10.dp())
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp(), 36.dp(), 20.dp(), 28.dp())
            setBackgroundColor(bg)
        }

        // ---- header ----
        root.addView(text("HalkaBoard", 32f, textMain, bold = true).apply {
            gravity = Gravity.CENTER
        })
        root.addView(text("হালকা কিবোর্ড", 17f, accent).apply {
            gravity = Gravity.CENTER
            setPadding(0, 2.dp(), 0, 6.dp())
        })
        root.addView(text(
            "2 GB RAM-এর ফোনের জন্য হালকা কিবোর্ড — English + অভ্র বাংলা\n" +
                "A feather-light keyboard for low-RAM phones",
            14f, textMuted
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 22.dp())
        })

        // ---- status card ----
        val statusCard = cardView()
        statusCard.addView(sectionTitle("অবস্থা  ·  STATUS"))
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(10.dp(), 10.dp()).apply {
                rightMargin = 10.dp()
            }
        }
        statusText = text("", 15f, textMain)
        statusRow.addView(statusDot)
        statusRow.addView(statusText)
        statusCard.addView(statusRow)
        root.addView(statusCard)

        // ---- action buttons ----
        fun actionButton(label: String, primary: Boolean, action: () -> Unit) =
            TextView(this).apply {
                text = label
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(if (primary) Color.parseColor("#1A1206") else textMain)
                background = if (primary) rounded(accent, 14)
                    else rounded(card, 14, cardStroke)
                setPadding(0, 16.dp(), 0, 16.dp())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 12.dp() }
                isClickable = true
                isFocusable = true
                setOnClickListener { action() }
            }

        root.addView(actionButton("১. কিবোর্ড চালু করো  ·  Enable keyboard", true) {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        })
        root.addView(actionButton("২. HalkaBoard বেছে নাও  ·  Switch keyboard", false) {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        })


        // ---- settings (themes, size, transparency, toggles) ----
        var current = KbSettings.load(this)
        var refreshPreview: () -> Unit = {}
        fun persist() { KbSettings.save(this, current); refreshPreview() }

        val settingsCard = cardView()
        settingsCard.addView(sectionTitle("থিম  ·  THEME"))
        val themeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val themeViews = mutableListOf<LinearLayout>()
        fun refreshThemeSelection() {
            themeViews.forEachIndexed { i, v ->
                v.background = rounded(card, 14,
                    if (i == current.themeIndex) accent else cardStroke)
            }
        }
        for (i in KbSettings.THEME_NAMES.indices) {
            val t = KbTheme.load(i)
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(10.dp(), 10.dp(), 10.dp(), 8.dp())
                layoutParams = LinearLayout.LayoutParams(86.dp(),
                    LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = 10.dp() }
                isClickable = true
                setOnClickListener {
                    current = current.copy(themeIndex = i); persist(); refreshThemeSelection()
                }
            }
            // mini keyboard mock: bg + 3 keys + accent key
            val mock = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = rounded(t.bg, 8, cardStroke)
                setPadding(5.dp(), 8.dp(), 5.dp(), 8.dp())
                gravity = Gravity.CENTER
            }
            for (k in 0 until 4) {
                mock.addView(View(this).apply {
                    background = rounded(if (k == 3) t.accent else t.key, 4)
                    layoutParams = LinearLayout.LayoutParams(13.dp(), 16.dp()).apply {
                        if (k > 0) leftMargin = 3.dp()
                    }
                })
            }
            item.addView(mock)
            item.addView(text(KbSettings.THEME_NAMES[i], 11f, textMain).apply {
                gravity = Gravity.CENTER
                setPadding(0, 6.dp(), 0, 0)
            })
            themeViews.add(item)
            themeRow.addView(item)
        }
        settingsCard.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(themeRow)
        })
        refreshThemeSelection()

        // live preview mock row
        settingsCard.addView(text("প্রিভিউ · Preview", 12f, textMuted).apply {
            setPadding(0, 14.dp(), 0, 6.dp())
        })
        val previewRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(8.dp(), 10.dp(), 8.dp(), 10.dp())
        }
        val previewKeys = (0 until 5).map {
            TextView(this).apply {
                gravity = Gravity.CENTER
                setTextColor(textMain)
                layoutParams = LinearLayout.LayoutParams(0, 44.dp(), 1f).apply {
                    leftMargin = 3.dp(); rightMargin = 3.dp()
                }
            }.also { previewRow.addView(it) }
        }
        settingsCard.addView(previewRow)

        fun slider(label: String, min: Int, max: Int, value: Int, suffix: String,
                   onChange: (Int) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 8.dp(), 0, 0)
            }
            val valueText = text("$value$suffix", 13f, accent, bold = true).apply {
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(56.dp(),
                    LinearLayout.LayoutParams.WRAP_CONTENT)
            }
            row.addView(text(label, 14f, textMain).apply {
                layoutParams = LinearLayout.LayoutParams(118.dp(),
                    LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            row.addView(SeekBar(this).apply {
                this.max = max - min
                progress = value - min
                layoutParams = LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        val v = p + min
                        valueText.text = "$v$suffix"
                        if (fromUser) onChange(v)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            })
            row.addView(valueText)
            settingsCard.addView(row)
        }

        slider("কিবোর্ডের উচ্চতা", 85, 120, current.heightPct, "%") {
            current = current.copy(heightPct = it); persist() }
        slider("অক্ষরের আকার", 80, 130, current.textPct, "%") {
            current = current.copy(textPct = it); persist() }
        slider("ব্যাকগ্রাউন্ড স্বচ্ছতা", 40, 100, current.bgAlphaPct, "%") {
            current = current.copy(bgAlphaPct = it); persist() }
        slider("কী স্বচ্ছতা", 40, 100, current.keyAlphaPct, "%") {
            current = current.copy(keyAlphaPct = it); persist() }
        slider("কোণার গোলভাব", 0, 20, current.cornerDp, "dp") {
            current = current.copy(cornerDp = it); persist() }
        slider("কী-র ফাঁক", 0, 200, current.gapPct, "%") {
            current = current.copy(gapPct = it); persist() }
        slider("ভাইব্রেশন", 0, 40, current.vibrationMs, "ms") {
            current = current.copy(vibrationMs = it); persist() }

        fun toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 6.dp(), 0, 6.dp())
            }
            row.addView(text(label, 14f, textMain).apply {
                layoutParams = LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(Switch(this).apply {
                isChecked = checked
                setOnCheckedChangeListener { _, v -> onChange(v) }
            })
            settingsCard.addView(row)
        }
        toggle("ভাইব্রেশন চালু", current.vibrationOn) {
            current = current.copy(vibrationOn = it); persist() }
        toggle("কী-প্রেস প্রিভিউ বাবল", current.previewOn) {
            current = current.copy(previewOn = it); persist() }
        toggle("অ্যানিমেশন", current.animationsOn) {
            current = current.copy(animationsOn = it); persist() }
        toggle("সাজেশন বার", current.suggestionBarOn) {
            current = current.copy(suggestionBarOn = it); persist() }

        settingsCard.addView(text("অ্যাকসেন্ট রঙ · Accent", 12f, textMuted).apply {
            setPadding(0, 12.dp(), 0, 6.dp())
        })
        val accentRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (a in KbSettings.ACCENTS) {
            accentRow.addView(View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (a == 0) cardStroke else a)
                    if (a == current.accentOverride) setStroke(2.dp(), textMain)
                }
                layoutParams = LinearLayout.LayoutParams(34.dp(), 34.dp()).apply {
                    rightMargin = 10.dp()
                }
                isClickable = true
                setOnClickListener { current = current.copy(accentOverride = a); persist() }
            })
        }
        settingsCard.addView(accentRow)

        settingsCard.addView(text("সব ডিফল্টে ফেরাও · Reset to defaults", 14f,
            Color.parseColor("#E05252"), bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, 16.dp(), 0, 4.dp())
            isClickable = true
            setOnClickListener {
                KbSettings.reset(this@MainActivity)
                recreate()
            }
        })
        root.addView(settingsCard)


        refreshPreview = {
            val t = KbTheme.load(current.themeIndex)
            previewRow.background = rounded(withAlpha(t.bg, current.bgAlphaPct), 12, cardStroke)
            val labels = arrayOf("q", "w", "e", "অ", "⏎")
            previewKeys.forEachIndexed { i, v ->
                v.text = labels[i]
                v.textSize = 16f * current.textPct / 100f
                v.setTextColor(t.text)
                v.background = rounded(
                    withAlpha(if (i == 4) {
                        if (current.accentOverride != 0) current.accentOverride else t.accent
                    } else t.key, current.keyAlphaPct),
                    current.cornerDp)
                v.layoutParams = LinearLayout.LayoutParams(0,
                    (44 * current.heightPct / 100).dp(), 1f).apply {
                    leftMargin = (3 * current.gapPct / 100).dp()
                    rightMargin = (3 * current.gapPct / 100).dp()
                }
            }
        }
        refreshPreview()

        // ---- features ----
        val features = cardView()
        features.addView(sectionTitle("ফিচার  ·  FEATURES"))
        val featureLines = listOf(
            "English + অভ্র বাংলা — EN / BN বাটনে বদলাও, স্পেসবারে মোড দেখা যায়",
            "সাজেশন বার — লেখা শব্দ মাঝখানে, সাজেশন দুই পাশে",
            "সব ইমোজি — ৯ ক্যাটাগরিতে ৩,৭৭৩টি, লং-প্রেসে স্কিন-টোন",
            "স্মার্ট Enter — সার্চে Search, মেসেজে Send, ফর্মে Next/Done",
            "কী-প্রেস প্রিভিউ — চাপ দিলেই উপরে বড় অক্ষর ভেসে ওঠে",
            "স্মুথ ব্যাকস্পেস — ধরে রাখলে গতি বাড়ে, শব্দ ধরে মোছে",
            "হালকা ডিজাইন — একটাই Canvas ভিউ, 2 GB RAM-এও দ্রুত ওঠে"
        )
        for (line in featureLines) {
            features.addView(text("·  $line", 14.5f, textMain).apply {
                setPadding(0, 3.dp(), 0, 3.dp())
            })
        }
        root.addView(features)

        // ---- Avro tips ----
        val tips = cardView()
        tips.addView(sectionTitle("অভ্র টিপস  ·  AVRO TIPS"))
        tips.addView(text(
            "ইংরেজি অক্ষরে লিখলেই বাংলা হবে:\n" +
                "ami → আমি   ·   kemon acho → কেমন আছো   ·   bangla → বাংলা\n" +
                "bondhu → বন্ধু   ·   bishwo → বিশ্ব   ·   dhonnobad → ধন্যবাদ\n\n" +
                "ক্যাপিটাল অক্ষরের আলাদা অর্থ আছে (Shift ধরে লিখো):\n" +
                "T → ট   Th → ঠ   D → ড   Dh → ঢ   N → ণ\n" +
                "S → শ   Sh → ষ   R → ড়   I → ঈ   U → ঊ   O → ও\n\n" +
                "আরও:  ng → ং   ·   : → ঃ   ·   ^ → ঁ   ·   . → ।\n" +
                "সংখ্যা লিখলে বাংলা সংখ্যা হবে: 123 → ১২৩",
            14.5f, textMain
        ))
        root.addView(tips)

        // ---- privacy ----
        val privacy = cardView()
        privacy.addView(sectionTitle("গোপনীয়তা  ·  PRIVACY"))
        privacy.addView(text(
            "HalkaBoard-এর ইন্টারনেট পারমিশনই নেই। তুমি যা টাইপ করো " +
                "তা ফোনের বাইরে কোথাও যায় না — কোনো সার্ভার নেই, " +
                "কোনো ট্র্যাকিং নেই।\n\n" +
                "No internet permission, no servers, no tracking. " +
                "Nothing you type ever leaves your phone.",
            14.5f, textMain
        ))
        root.addView(privacy)

        // ---- about ----
        root.addView(text("HalkaBoard 0.5.0 · Rust core + Kotlin", 13f, textMuted).apply {
            gravity = Gravity.CENTER
            setPadding(0, 6.dp(), 0, 4.dp())
        })
        root.addView(text("github.com/nakib360/halka-board", 13f, accent).apply {
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(0, 4.dp(), 0, 4.dp())
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://github.com/nakib360/halka-board")))
            }
        })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(bg)
            addView(root)
        })
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        val enabled = imm?.enabledInputMethodList?.any { it.packageName == packageName } == true
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val selected = current?.startsWith(packageName) == true
        val dp = resources.displayMetrics.density
        fun dot(color: Int) = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setSize((10 * dp).toInt(), (10 * dp).toInt())
        }
        when {
            selected -> {
                statusDot.background = dot(green)
                statusText.text = "HalkaBoard চালু আছে এবং বেছে নেওয়া হয়েছে ✓\nEnabled and selected — ready to type"
            }
            enabled -> {
                statusDot.background = dot(accent)
                statusText.text = "চালু আছে, এবার বেছে নাও (২ নম্বর বাটন)\nEnabled — now switch to HalkaBoard"
            }
            else -> {
                statusDot.background = dot(Color.parseColor("#E05252"))
                statusText.text = "এখনো চালু হয়নি (১ নম্বর বাটন)\nNot enabled yet — tap the first button"
            }
        }
    }
}
