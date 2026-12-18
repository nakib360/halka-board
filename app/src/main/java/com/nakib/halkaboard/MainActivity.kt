package com.nakib.halkaboard

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import kotlin.math.min

/**
 * HalkaBoard setup / settings screen.
 *
 * Design system (production settings UI, Gboard/Linear restraint):
 *  - Colour: black page, neutral grey surfaces, hairline borders, ONE
 *    accent (amber). Green/red appear only as semantic status/danger.
 *  - Spacing: 8dp grid — 20dp page margins, 16dp card padding,
 *    28dp between sections, 12dp icon-to-text, inset hairline dividers.
 *  - Type: 22 title / 16 row title / 13 subtitle / 11 letter-spaced
 *    small-caps section headers. Medium weight for titles, regular body.
 *  - Rows: thin Lucide-style outline icon (1.75 stroke, never bold,
 *    no emoji glyphs) in a quiet rounded container, title + subtitle,
 *    control on the right. Sliders run full-width under their label
 *    with the value right-aligned on the label row.
 *  - A live keyboard preview is pinned above the scroll area so every
 *    change is visible while adjusting.
 *
 * Plain Activity, programmatic views, no libraries, no image assets.
 * All setting keys/ranges/behaviour are unchanged (see Settings.kt).
 */
class MainActivity : Activity() {

    // ---- design tokens ----
    private val pageBg = Color.parseColor("#000000")
    private val surface = Color.parseColor("#141619")
    private val surfaceAlt = Color.parseColor("#1E2127") // icon containers, tracks
    private val hairline = Color.parseColor("#24282F")
    private val textMain = Color.parseColor("#F4F5F7")
    private val textSecondary = Color.parseColor("#A3AAB5")
    private val textMuted = Color.parseColor("#767E8A")
    private val accent = Color.parseColor("#F5A623")
    private val accentInk = Color.parseColor("#1A1206")
    private val green = Color.parseColor("#3FB970")
    private val red = Color.parseColor("#E05252")

    private var density = 1f
    private fun Int.dp(): Int = (this * density).toInt()
    private fun Float.dpF(): Float = this * density

    private lateinit var current: KbSettings
    private lateinit var previewView: PreviewView
    private lateinit var previewThemeName: TextView
    private lateinit var statusDot: View
    private lateinit var statusTitle: TextView
    private lateinit var statusSubtitle: TextView
    private lateinit var enableButton: TextView
    private lateinit var switchButton: TextView
    private val themeCells = mutableListOf<LinearLayout>()
    private val themeChecks = mutableListOf<View>()
    private val accentDots = mutableListOf<AccentDotView>()
    private lateinit var accentCaption: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        density = resources.displayMetrics.density
        current = KbSettings.load(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pageBg)
        }
        root.addView(buildHeader())
        root.addView(buildPinnedPreview())
        root.addView(View(this).apply {
            setBackgroundColor(hairline)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1.dp()
            )
        })

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp(), 8.dp(), 20.dp(), 32.dp())
        }
        buildStatusSection(content)
        buildAppearanceSection(content)
        buildLayoutSection(content)
        buildTypingSection(content)
        buildAvroSection(content)
        buildFeaturesSection(content)
        buildAboutSection(content)
        content.addView(text("HalkaBoard · হালকা কিবোর্ড", 12f, textMuted).apply {
            gravity = Gravity.CENTER
            setPadding(0, 28.dp(), 0, 0)
        })

        root.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(content)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        })
        setContentView(root)
        refreshThemeSelection()
        refreshAccentSelection()
        refreshPreview()
    }

    override fun onResume() {
        super.onResume()
        if (::statusTitle.isInitialized) refreshStatus()
    }

    private fun persist() {
        KbSettings.save(this, current)
        refreshPreview()
    }

    private fun refreshPreview() {
        if (::previewView.isInitialized) previewView.invalidate()
        if (::previewThemeName.isInitialized) {
            previewThemeName.text = KbSettings.THEME_NAMES[
                current.themeIndex.coerceIn(0, KbSettings.THEME_NAMES.lastIndex)]
        }
    }

    // =====================================================================
    // Header + pinned live preview
    // =====================================================================

    private fun buildHeader(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(20.dp(), 18.dp(), 20.dp(), 14.dp())
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(text("HalkaBoard", 22f, textMain, medium = true))
        titles.addView(text("হালকা কিবোর্ড · English + অভ্র বাংলা", 13f, textMuted).apply {
            setPadding(0, 2.dp(), 0, 0)
        })
        row.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(text("1.0.0", 12f, textSecondary, medium = true).apply {
            background = rounded(surface, 999, hairline)
            setPadding(10.dp(), 4.dp(), 10.dp(), 4.dp())
        })
        return row
    }

    private fun buildPinnedPreview(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(surface, 16, hairline)
            setPadding(12.dp(), 12.dp(), 12.dp(), 12.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = 20.dp(); rightMargin = 20.dp(); bottomMargin = 16.dp() }
        }
        val labelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(4.dp(), 0, 4.dp(), 10.dp())
        }
        labelRow.addView(sectionLabel("LIVE PREVIEW"),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        previewThemeName = text("", 12f, textSecondary, medium = true)
        labelRow.addView(previewThemeName)
        card.addView(labelRow)
        previewView = PreviewView()
        card.addView(previewView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 148.dp()
        ))
        return card
    }

    // =====================================================================
    // Sections
    // =====================================================================

    private fun buildStatusSection(parent: LinearLayout) {
        parent.addView(sectionHeader("STATUS", first = true))
        val card = groupCard()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp(), 14.dp(), 16.dp(), 14.dp())
        }
        statusDot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(9.dp(), 9.dp()).apply {
                leftMargin = 4.dp(); rightMargin = 14.dp()
            }
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusTitle = text("", 16f, textMain, medium = true)
        statusSubtitle = text("", 13f, textMuted).apply { setPadding(0, 2.dp(), 0, 0) }
        texts.addView(statusTitle)
        texts.addView(statusSubtitle)
        row.addView(statusDot)
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(row)
        card.addView(divider(inset = 16))

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(16.dp(), 14.dp(), 16.dp(), 16.dp())
        }
        enableButton = actionButton("১. চালু করো") {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        switchButton = actionButton("২. বেছে নাও") {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
        buttons.addView(enableButton, LinearLayout.LayoutParams(0, 44.dp(), 1f).apply {
            rightMargin = 6.dp()
        })
        buttons.addView(switchButton, LinearLayout.LayoutParams(0, 44.dp(), 1f).apply {
            leftMargin = 6.dp()
        })
        card.addView(buttons)
        parent.addView(card)
    }

    private fun buildAppearanceSection(parent: LinearLayout) {
        parent.addView(sectionHeader("APPEARANCE"))
        parent.addView(buildThemeGrid())

        // Accent colour
        val accentCard = groupCard(topMargin = 12)
        accentCard.addView(rowHeader(
            IconKind.DROPLET, "অ্যাকসেন্ট রঙ", "Accent colour",
            trailing = text("", 13f, textMuted).also { accentCaption = it }
        ))
        val dots = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(16.dp(), 2.dp(), 16.dp(), 16.dp())
        }
        for (a in KbSettings.ACCENTS) {
            val dot = AccentDotView(a).apply {
                contentDescription = if (a == 0) "Theme accent" else "Custom accent"
                isClickable = true
                setOnClickListener {
                    current = current.copy(accentOverride = a)
                    persist(); refreshAccentSelection()
                }
            }
            accentDots.add(dot)
            dots.addView(dot, LinearLayout.LayoutParams(0, 40.dp(), 1f))
        }
        accentCard.addView(dots)
        parent.addView(accentCard)

        // Transparency
        val card = groupCard(topMargin = 12)
        card.addView(sliderBlock(
            IconKind.LAYERS, "ব্যাকগ্রাউন্ড স্বচ্ছতা", "Background transparency",
            40, 100, current.bgAlphaPct, "%"
        ) { current = current.copy(bgAlphaPct = it); persist() })
        card.addView(divider())
        card.addView(sliderBlock(
            IconKind.SQUARE, "কী স্বচ্ছতা", "Key transparency",
            40, 100, current.keyAlphaPct, "%"
        ) { current = current.copy(keyAlphaPct = it); persist() })
        parent.addView(card)
    }

    private fun buildThemeGrid(): View {
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val names = KbSettings.THEME_NAMES
        var i = 0
        while (i < names.size) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (col in 0 until 3) {
                if (i >= names.size) {
                    row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply {
                        if (col > 0) leftMargin = 8.dp()
                    })
                } else {
                    val index = i
                    val cell = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(8.dp(), 8.dp(), 8.dp(), 10.dp())
                        isClickable = true
                        contentDescription = names[index]
                        setOnClickListener {
                            current = current.copy(themeIndex = index)
                            persist(); refreshThemeSelection(); refreshAccentSelection()
                        }
                    }
                    val frame = FrameLayout(this)
                    frame.addView(ThemeMockView(KbTheme.load(index)),
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT, 52.dp()))
                    val check = CheckBadge().apply { visibility = View.GONE }
                    frame.addView(check, FrameLayout.LayoutParams(18.dp(), 18.dp()).apply {
                        gravity = Gravity.TOP or Gravity.END
                    })
                    cell.addView(frame)
                    cell.addView(text(names[index], 12f, textSecondary, medium = true).apply {
                        gravity = Gravity.CENTER
                        setPadding(0, 8.dp(), 0, 0)
                        maxLines = 1
                    })
                    themeCells.add(cell)
                    themeChecks.add(check)
                    row.addView(cell, LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (col > 0) leftMargin = 8.dp()
                    })
                }
                i++
            }
            if (grid.childCount > 0) {
                (row.layoutParams as? LinearLayout.LayoutParams)?.topMargin = 8.dp()
                row.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 8.dp() }
            }
            grid.addView(row)
        }
        return grid
    }

    private fun refreshThemeSelection() {
        themeCells.forEachIndexed { i, cell ->
            val selected = i == current.themeIndex
            cell.background = if (selected) rounded(surface, 14, accent, strokeDp = 2)
                              else rounded(surface, 14, hairline)
            cell.foreground = ripple(14)
            themeChecks[i].visibility = if (selected) View.VISIBLE else View.GONE
        }
    }

    private fun refreshAccentSelection() {
        accentDots.forEach { it.invalidate() }
        if (::accentCaption.isInitialized) {
            accentCaption.text = if (current.accentOverride == 0) "Theme default" else "Custom"
        }
    }

    private fun buildLayoutSection(parent: LinearLayout) {
        parent.addView(sectionHeader("LAYOUT"))
        val card = groupCard()
        card.addView(sliderBlock(
            IconKind.HEIGHT, "কিবোর্ডের উচ্চতা", "Keyboard height",
            85, 120, current.heightPct, "%"
        ) { current = current.copy(heightPct = it); persist() })
        card.addView(divider())
        card.addView(sliderBlock(
            IconKind.TYPE, "অক্ষরের আকার", "Text size",
            80, 130, current.textPct, "%"
        ) { current = current.copy(textPct = it); persist() })
        card.addView(divider())
        card.addView(sliderBlock(
            IconKind.CORNER, "কোণার গোলভাব", "Corner radius",
            0, 20, current.cornerDp, " dp"
        ) { current = current.copy(cornerDp = it); persist() })
        card.addView(divider())
        card.addView(sliderBlock(
            IconKind.GAP, "কী-র ফাঁক", "Key gap",
            0, 200, current.gapPct, "%"
        ) { current = current.copy(gapPct = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.HASH, "সংখ্যার সারি", "Number row (1–0 on top, off by default)", current.numberRowOn
        ) { current = current.copy(numberRowOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.HASH, "নাম্বার প্যাড অটো-খুলবে",
            "Open number pad in number/phone fields", current.autoNumberPadOn
        ) { current = current.copy(autoNumberPadOn = it); persist() })
        parent.addView(card)
    }

    private fun buildTypingSection(parent: LinearLayout) {
        parent.addView(sectionHeader("TYPING & FEEDBACK"))
        val card = groupCard()

        lateinit var strengthBlock: View
        lateinit var strengthSeek: SeekBar
        card.addView(toggleRow(
            IconKind.VIBRATE, "ভাইব্রেশন", "Vibration on key press", current.vibrationOn
        ) { on ->
            current = current.copy(vibrationOn = on); persist()
            strengthBlock.alpha = if (on) 1f else 0.35f
            strengthSeek.isEnabled = on
        })
        card.addView(divider())
        val strength = sliderBlock(
            IconKind.ACTIVITY, "ভাইব্রেশনের শক্তি", "Vibration strength",
            0, 40, current.vibrationMs, " ms"
        ) { current = current.copy(vibrationMs = it); persist() }
        strengthBlock = strength
        strengthSeek = strength.tag as SeekBar
        strengthBlock.alpha = if (current.vibrationOn) 1f else 0.35f
        strengthSeek.isEnabled = current.vibrationOn
        card.addView(strengthBlock)
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.EYE, "কী-প্রেস প্রিভিউ বাবল", "Key-press preview bubble", current.previewOn
        ) { current = current.copy(previewOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.SPARKLES, "অ্যানিমেশন", "Animations", current.animationsOn
        ) { current = current.copy(animationsOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.LIST, "সাজেশন বার", "Suggestion bar", current.suggestionBarOn
        ) { current = current.copy(suggestionBarOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.TYPE, "ডাবল-স্পেসে দাঁড়ি/পিরিয়ড",
            "Double-space for period (। in Bangla)", current.doubleSpacePeriodOn
        ) { current = current.copy(doubleSpacePeriodOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.SHIFT, "অটো ক্যাপিটাল",
            "Auto-capitalize sentences (English)", current.autoCapitalizeOn
        ) { current = current.copy(autoCapitalizeOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.LIST, "টুলবার",
            "Toolbar (clipboard, theme, voice…)", current.toolbarOn
        ) { current = current.copy(toolbarOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.CLIPBOARD, "ক্লিপবোর্ড হিস্ট্রি",
            "Clipboard history (this phone only)", current.clipboardOn
        ) { current = current.copy(clipboardOn = it); persist() })
        parent.addView(card)
    }

    private fun buildAvroSection(parent: LinearLayout) {
        parent.addView(sectionHeader("AVRO TIPS"))
        val card = groupCard()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp(), 16.dp(), 16.dp(), 16.dp())
        }
        body.addView(text("ইংরেজি অক্ষরে লিখলেই বাংলা হবে", 16f, textMain, medium = true))
        body.addView(text("Type Bangla with English letters", 13f, textMuted).apply {
            setPadding(0, 2.dp(), 0, 14.dp())
        })

        val examples = listOf(
            "ami" to "আমি", "bangla" to "বাংলা",
            "kemon acho" to "কেমন আছো", "bondhu" to "বন্ধু",
            "bishwo" to "বিশ্ব", "dhonnobad" to "ধন্যবাদ"
        )
        var i = 0
        while (i < examples.size) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (col in 0 until 2) {
                val (en, bn) = examples[i]
                // stacked chip: typed English over the Bangla result,
                // so long pairs (kemon acho → কেমন আছো) never overflow
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = rounded(surfaceAlt, 10)
                    setPadding(12.dp(), 10.dp(), 12.dp(), 10.dp())
                }
                cell.addView(text(en, 12f, textMuted).apply {
                    typeface = Typeface.MONOSPACE
                })
                cell.addView(text(bn, 15f, textMain, medium = true).apply {
                    setPadding(0, 3.dp(), 0, 0)
                })
                row.addView(cell, LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (col > 0) leftMargin = 8.dp()
                })
                i++
            }
            if (body.childCount > 2) {
                row.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 8.dp() }
            }
            body.addView(row)
        }

        body.addView(text("CAPITAL LETTERS · SHIFT ধরে লিখো", 11f, textMuted, medium = true).apply {
            letterSpacing = 0.08f
            setPadding(0, 18.dp(), 0, 8.dp())
        })
        body.addView(text(
            "T → ট    Th → ঠ    D → ড    Dh → ঢ\n" +
                "N → ণ    S → শ    Sh → ষ    R → ড়\n" +
                "I → ঈ    U → ঊ    O → ও",
            14f, textMain
        ).apply { setLineSpacing(0f, 1.5f) })

        body.addView(text("MORE", 11f, textMuted, medium = true).apply {
            letterSpacing = 0.08f
            setPadding(0, 16.dp(), 0, 8.dp())
        })
        body.addView(text(
            "ng → ং    : → ঃ    ^ → ঁ    . → ।\n" +
                "সংখ্যা লিখলে বাংলা সংখ্যা হবে:  123 → ১২৩",
            14f, textMain
        ).apply { setLineSpacing(0f, 1.5f) })

        card.addView(body)
        parent.addView(card)
    }

    private fun buildFeaturesSection(parent: LinearLayout) {
        parent.addView(sectionHeader("FEATURES"))
        val card = groupCard()
        val features = listOf(
            Triple(IconKind.GLOBE, "English + অভ্র বাংলা",
                "EN / BN বাটনে বদলাও, স্পেসবারে মোড"),
            Triple(IconKind.LIST, "সাজেশন বার",
                "লেখা শব্দ মাঝখানে, সাজেশন দুই পাশে"),
            Triple(IconKind.SMILE, "সব ইমোজি",
                "৯ ক্যাটাগরিতে ৩,৭৭৩টি, লং-প্রেসে স্কিন-টোন"),
            Triple(IconKind.ENTER, "স্মার্ট Enter",
                "Search, Send, Next, Done — অটো বদলায়"),
            Triple(IconKind.EYE, "কী-প্রেস প্রিভিউ",
                "চাপ দিলেই উপরে বড় অক্ষর ভেসে ওঠে"),
            Triple(IconKind.BACKSPACE, "স্মুথ ব্যাকস্পেস",
                "ধরে রাখলে গতি বাড়ে, শব্দ ধরে মোছে"),
            Triple(IconKind.HASH, "সংখ্যার সারি",
                "উপরে ১–০, লং-প্রেসে ! @ # $ %"),
            Triple(IconKind.CLIPBOARD, "ক্লিপবোর্ড",
                "শেষ ১০টি কপি, শুধু এই ফোনেই থাকে"),
            Triple(IconKind.MIC, "ভয়েস টাইপিং",
                "বাংলা/English — সিস্টেম ভয়েস ইনপুট"),
            Triple(IconKind.LIST, "স্পেসবার সোয়াইপ",
                "স্পেসবারে সোয়াইপ করলে কার্সর সরে"),
            Triple(IconKind.FEATHER, "হালকা ডিজাইন",
                "একটাই Canvas ভিউ, 2 GB RAM-এও দ্রুত")
        )
        features.forEachIndexed { idx, (icon, title, subtitle) ->
            if (idx > 0) card.addView(divider())
            card.addView(rowHeader(icon, title, subtitle, verticalPadding = 12))
        }
        parent.addView(card)
    }

    private fun buildAboutSection(parent: LinearLayout) {
        parent.addView(sectionHeader("ABOUT"))
        val card = groupCard()

        // Privacy (full text kept, tidied under its row)
        val privacy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        privacy.addView(rowHeader(IconKind.SHIELD, "গোপনীয়তা", "Privacy", verticalPadding = 14))
        privacy.addView(text(
            "HalkaBoard-এর ইন্টারনেট পারমিশনই নেই। তুমি যা টাইপ করো " +
                "তা ফোনের বাইরে কোথাও যায় না — কোনো সার্ভার নেই, " +
                "কোনো ট্র্যাকিং নেই।\n\n" +
                "No internet permission, no servers, no tracking. " +
                "Nothing you type ever leaves your phone.",
            13.5f, textSecondary
        ).apply {
            setLineSpacing(0f, 1.45f)
            setPadding(62.dp(), 0, 16.dp(), 16.dp())
        })
        card.addView(privacy)
        card.addView(divider())

        card.addView(rowHeader(
            IconKind.INFO, "সংস্করণ", "Version · Rust core + Kotlin",
            trailing = text("1.0.0", 14f, textSecondary, medium = true)
        ))
        card.addView(divider())

        val github = rowHeader(
            IconKind.CODE, "GitHub", "github.com/nakib360/halka-board",
            trailing = ChevronView()
        )
        github.isClickable = true
        github.foreground = ripple(0)
        github.setOnClickListener {
            startActivity(Intent(Intent.ACTION_VIEW,
                Uri.parse("https://github.com/nakib360/halka-board")))
        }
        card.addView(github)
        card.addView(divider())

        val reset = rowHeader(
            IconKind.RESET, "সব ডিফল্টে ফেরাও", "Reset all settings to defaults",
            titleColor = red, iconColor = red
        )
        reset.isClickable = true
        reset.foreground = ripple(0)
        reset.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("সব ডিফল্টে ফেরাও?")
                .setMessage("Reset all settings to defaults? থিম, আকার, টগল — সব আগের মতো হয়ে যাবে।")
                .setNegativeButton("বাতিল · Cancel", null)
                .setPositiveButton("রিসেট · Reset") { _, _ ->
                    KbSettings.reset(this)
                    recreate()
                }
                .show()
        }
        card.addView(reset)
        parent.addView(card)
    }

    // =====================================================================
    // Status
    // =====================================================================

    private fun refreshStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        val enabled = imm?.enabledInputMethodList?.any { it.packageName == packageName } == true
        val currentIme = Settings.Secure.getString(
            contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val selected = currentIme?.startsWith(packageName) == true

        fun dot(color: Int) = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        when {
            selected -> {
                statusDot.background = dot(green)
                statusTitle.text = "চালু আছে, বেছে নেওয়া হয়েছে"
                statusSubtitle.text = "Enabled and selected — ready"
                styleButton(enableButton, primary = false)
                styleButton(switchButton, primary = false)
            }
            enabled -> {
                statusDot.background = dot(accent)
                statusTitle.text = "চালু আছে, এবার বেছে নাও"
                statusSubtitle.text = "Enabled — now switch (step 2)"
                styleButton(enableButton, primary = false)
                styleButton(switchButton, primary = true)
            }
            else -> {
                statusDot.background = dot(red)
                statusTitle.text = "এখনো চালু হয়নি"
                statusSubtitle.text = "Not enabled yet — start at step 1"
                styleButton(enableButton, primary = true)
                styleButton(switchButton, primary = false)
            }
        }
    }

    private fun styleButton(button: TextView, primary: Boolean) {
        button.setTextColor(if (primary) accentInk else textMain)
        button.background = if (primary) rounded(accent, 12)
                            else rounded(surfaceAlt, 12, hairline)
        button.foreground = ripple(12)
    }

    // =====================================================================
    // Building blocks
    // =====================================================================

    private fun text(s: String, size: Float, color: Int, medium: Boolean = false) =
        TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            typeface = if (medium) Typeface.create("sans-serif-medium", Typeface.NORMAL)
                       else Typeface.create("sans-serif", Typeface.NORMAL)
            includeFontPadding = false
        }

    private fun rounded(fill: Int, radiusDp: Int, stroke: Int? = null, strokeDp: Int = 1) =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = if (radiusDp >= 999) 999f else radiusDp.dp().toFloat()
            setColor(fill)
            if (stroke != null) setStroke(strokeDp.dp(), stroke)
        }

    private fun ripple(radiusDp: Int): RippleDrawable {
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusDp.dp().toFloat()
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(Color.parseColor("#2AFFFFFF")), null, mask)
    }

    private fun sectionLabel(s: String) = text(s, 11f, textMuted, medium = true).apply {
        letterSpacing = 0.12f
    }

    private fun sectionHeader(s: String, first: Boolean = false) =
        sectionLabel(s).apply {
            setPadding(4.dp(), if (first) 16.dp() else 28.dp(), 4.dp(), 10.dp())
        }

    private fun groupCard(topMargin: Int = 0): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(surface, 16, hairline)
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { this.topMargin = topMargin.dp() }
    }

    /** Hairline divider inset to align with row text (past the icon). */
    private fun divider(inset: Int = 62): View = View(this).apply {
        setBackgroundColor(hairline)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 1.dp()
        ).apply { leftMargin = inset.dp() }
    }

    /**
     * Aligned row head: icon container, title + subtitle, optional
     * trailing control (switch / value / chevron).
     */
    private fun rowHeader(
        icon: IconKind, title: String, subtitle: String,
        trailing: View? = null, verticalPadding: Int = 14,
        titleColor: Int = textMain, iconColor: Int = Color.parseColor("#C9CED6")
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dp(), verticalPadding.dp(), 16.dp(), verticalPadding.dp())
        }
        val iconBox = FrameLayout(this).apply {
            background = rounded(surfaceAlt, 10)
            layoutParams = LinearLayout.LayoutParams(34.dp(), 34.dp()).apply {
                rightMargin = 12.dp()
            }
        }
        iconBox.addView(IconView(icon, iconColor), FrameLayout.LayoutParams(19.dp(), 19.dp()).apply {
            gravity = Gravity.CENTER
        })
        row.addView(iconBox)
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(title, 16f, titleColor, medium = true))
        texts.addView(text(subtitle, 13f, textMuted).apply { setPadding(0, 2.dp(), 0, 0) })
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (trailing != null) {
            trailing.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = 12.dp() }
            row.addView(trailing)
        }
        return row
    }

    private fun actionButton(label: String, action: () -> Unit): TextView =
        text(label, 15f, textMain, medium = true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }

    /** Label row (icon/title/subtitle + right-aligned value) over a full-width slider. */
    private fun sliderBlock(
        icon: IconKind, title: String, subtitle: String,
        min: Int, max: Int, value: Int, suffix: String,
        onChange: (Int) -> Unit
    ): LinearLayout {
        val block = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val valueText = text("$value$suffix", 13f, textSecondary, medium = true).apply {
            gravity = Gravity.END
            minWidth = 52.dp()
        }
        block.addView(rowHeader(icon, title, subtitle, trailing = valueText, verticalPadding = 12))
        val seek = SeekBar(this).apply {
            this.max = max - min
            progress = value - min
            splitTrack = false
            minHeight = 4.dp(); maxHeight = 4.dp()
            progressTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(surfaceAlt)
            thumb = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setSize(20.dp(), 20.dp())
                setColor(Color.WHITE)
                setStroke(1.dp(), Color.parseColor("#D0D5DD"))
            }
            setPadding(16.dp(), 0, 16.dp(), 12.dp())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = p + min
                    valueText.text = "$v$suffix"
                    if (fromUser) onChange(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        block.addView(seek, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        block.tag = seek
        return block
    }

    private fun toggleRow(
        icon: IconKind, title: String, subtitle: String, checked: Boolean,
        onChange: (Boolean) -> Unit
    ): LinearLayout {
        val sw = Switch(this).apply {
            isChecked = checked
            showText = false
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.WHITE, Color.parseColor("#9AA3AF"))
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(accent, surfaceAlt)
            )
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }
        return rowHeader(icon, title, subtitle, trailing = sw).apply {
            isClickable = true
            foreground = ripple(0)
            setOnClickListener { sw.isChecked = !sw.isChecked }
        }
    }

    // =====================================================================
    // Custom views
    // =====================================================================

    private enum class IconKind {
        DROPLET, LAYERS, SQUARE, HEIGHT, TYPE, CORNER, GAP, VIBRATE,
        ACTIVITY, EYE, SPARKLES, LIST, GLOBE, SMILE, ENTER, BACKSPACE,
        FEATHER, SHIELD, INFO, CODE, RESET, HASH, CLIPBOARD, SHIFT, MIC
    }

    /**
     * Thin Lucide-style outline icon drawn on a 24-unit grid with a
     * 1.75-unit round-cap stroke — same weight/language as Icons.kt,
     * never filled, never bold.
     */
    private inner class IconView(private val kind: IconKind, private val color: Int) : View(this@MainActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            this.color = this@IconView.color
        }

        override fun onDraw(canvas: Canvas) {
            val s = min(width, height) / 24f
            paint.strokeWidth = 1.75f * s
            canvas.save()
            canvas.translate((width - 24f * s) / 2f, (height - 24f * s) / 2f)
            canvas.scale(s, s)
            fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
                canvas.drawLine(x1, y1, x2, y2, paint)
            fun circle(cx: Float, cy: Float, r: Float) = canvas.drawCircle(cx, cy, r, paint)
            fun rect(l: Float, t: Float, r: Float, b: Float, rad: Float = 2f) =
                canvas.drawRoundRect(RectF(l, t, r, b), rad, rad, paint)
            fun arc(l: Float, t: Float, r: Float, b: Float, start: Float, sweep: Float) =
                canvas.drawArc(RectF(l, t, r, b), start, sweep, false, paint)

            when (kind) {
                IconKind.DROPLET -> { // lucide:droplet
                    val p = android.graphics.Path().apply {
                        moveTo(12f, 3f)
                        cubicTo(12f, 3f, 6f, 10f, 6f, 14f)
                        arcTo(RectF(6f, 8f, 18f, 20f), 180f, -180f, false)
                        cubicTo(18f, 10f, 12f, 3f, 12f, 3f)
                    }
                    canvas.drawPath(p, paint)
                }
                IconKind.LAYERS -> { // lucide:layers
                    val p = android.graphics.Path().apply {
                        moveTo(12f, 3f); lineTo(21f, 8f); lineTo(12f, 13f); lineTo(3f, 8f); close()
                    }
                    canvas.drawPath(p, paint)
                    line(3f, 13f, 12f, 18f); line(12f, 18f, 21f, 13f)
                    line(3f, 18f, 12f, 23f); line(12f, 23f, 21f, 18f)
                }
                IconKind.SQUARE -> rect(4f, 4f, 20f, 20f, 3f)
                IconKind.HEIGHT -> { // move-vertical
                    line(12f, 3f, 12f, 21f)
                    line(7f, 8f, 12f, 3f); line(17f, 8f, 12f, 3f)
                    line(7f, 16f, 12f, 21f); line(17f, 16f, 12f, 21f)
                }
                IconKind.TYPE -> { // lucide:type
                    line(5f, 6f, 5f, 4f); line(19f, 6f, 19f, 4f)
                    line(3f, 4f, 21f, 4f); line(12f, 4f, 12f, 20f)
                    line(8f, 20f, 16f, 20f)
                }
                IconKind.CORNER -> { // square-dashed / rounded corner
                    arc(5f, 5f, 19f, 19f, 180f, 90f)
                    line(12f, 5f, 20f, 5f); line(20f, 5f, 20f, 20f); line(5f, 20f, 20f, 20f)
                    line(5f, 12f, 5f, 20f)
                }
                IconKind.GAP -> { // columns
                    rect(3f, 5f, 9f, 19f); rect(15f, 5f, 21f, 19f)
                    line(12f, 9f, 12f, 15f)
                }
                IconKind.VIBRATE -> { // lucide:vibrate
                    rect(8f, 3f, 16f, 21f, 2f)
                    line(4f, 8f, 4f, 16f); line(20f, 8f, 20f, 16f)
                }
                IconKind.ACTIVITY -> { // lucide:activity
                    val p = android.graphics.Path().apply {
                        moveTo(3f, 12f); lineTo(8f, 12f); lineTo(11f, 5f)
                        lineTo(14f, 19f); lineTo(16f, 12f); lineTo(21f, 12f)
                    }
                    canvas.drawPath(p, paint)
                }
                IconKind.EYE -> { // lucide:eye
                    val p = android.graphics.Path().apply {
                        moveTo(2f, 12f)
                        cubicTo(5f, 5.5f, 8.5f, 4f, 12f, 4f)
                        cubicTo(15.5f, 4f, 19f, 5.5f, 22f, 12f)
                        cubicTo(19f, 18.5f, 15.5f, 20f, 12f, 20f)
                        cubicTo(8.5f, 20f, 5f, 18.5f, 2f, 12f)
                    }
                    canvas.drawPath(p, paint)
                    circle(12f, 12f, 3f)
                }
                IconKind.SPARKLES -> { // lucide:sparkles (main star + dot)
                    val p = android.graphics.Path().apply {
                        moveTo(11f, 4f)
                        cubicTo(11.8f, 8.5f, 13.5f, 10.2f, 18f, 11f)
                        cubicTo(13.5f, 11.8f, 11.8f, 13.5f, 11f, 18f)
                        cubicTo(10.2f, 13.5f, 8.5f, 11.8f, 4f, 11f)
                        cubicTo(8.5f, 10.2f, 10.2f, 8.5f, 11f, 4f)
                    }
                    canvas.drawPath(p, paint)
                    line(19f, 15f, 19f, 19f); line(17f, 17f, 21f, 17f)
                }
                IconKind.LIST -> { // lucide:list
                    line(9f, 6f, 20f, 6f); line(9f, 12f, 20f, 12f); line(9f, 18f, 20f, 18f)
                    circle(4.5f, 6f, 0.6f); circle(4.5f, 12f, 0.6f); circle(4.5f, 18f, 0.6f)
                }
                IconKind.HASH -> Icons.draw(canvas, KbIcon.HASH, 12f, 12f, 24f, color)
                IconKind.CLIPBOARD -> Icons.draw(canvas, KbIcon.CLIPBOARD, 12f, 12f, 24f, color)
                IconKind.SHIFT -> Icons.draw(canvas, KbIcon.SHIFT, 12f, 12f, 24f, color)
                IconKind.MIC -> Icons.draw(canvas, KbIcon.MIC, 12f, 12f, 24f, color)
                IconKind.GLOBE -> Icons.draw(canvas, KbIcon.GLOBE, 12f, 12f, 24f, color)
                IconKind.SMILE -> Icons.draw(canvas, KbIcon.EMOJI, 12f, 12f, 24f, color)
                IconKind.ENTER -> Icons.draw(canvas, KbIcon.ENTER, 12f, 12f, 24f, color)
                IconKind.BACKSPACE -> Icons.draw(canvas, KbIcon.BACKSPACE, 12f, 12f, 24f, color)
                IconKind.FEATHER -> { // lucide:feather
                    val p = android.graphics.Path().apply {
                        moveTo(20f, 4f)
                        cubicTo(14f, 4f, 6f, 8f, 5f, 16f)
                        lineTo(4f, 20f); lineTo(8f, 19f)
                        cubicTo(16f, 18f, 20f, 10f, 20f, 4f)
                        moveTo(16f, 8f); lineTo(5f, 19f)
                    }
                    canvas.drawPath(p, paint)
                }
                IconKind.SHIELD -> { // lucide:shield-check
                    val p = android.graphics.Path().apply {
                        moveTo(12f, 3f); lineTo(19f, 5.5f); lineTo(19f, 11f)
                        cubicTo(19f, 16f, 16f, 19.5f, 12f, 21f)
                        cubicTo(8f, 19.5f, 5f, 16f, 5f, 11f)
                        lineTo(5f, 5.5f); close()
                    }
                    canvas.drawPath(p, paint)
                    line(9f, 11.5f, 11.2f, 13.7f); line(11.2f, 13.7f, 15f, 9.5f)
                }
                IconKind.INFO -> { // lucide:info
                    circle(12f, 12f, 9.5f)
                    line(12f, 11f, 12f, 16f); circle(12f, 7.8f, 0.6f)
                }
                IconKind.CODE -> { // lucide:code
                    line(8f, 7f, 3f, 12f); line(3f, 12f, 8f, 17f)
                    line(16f, 7f, 21f, 12f); line(21f, 12f, 16f, 17f)
                }
                IconKind.RESET -> { // lucide:rotate-ccw
                    arc(3f, 3f, 21f, 21f, 180f, -270f)
                    line(12f, 3f, 5.3f, 5.7f); line(5.3f, 5.7f, 3f, 8f)
                    line(3f, 3f, 3f, 8f); line(3f, 8f, 8f, 8f)
                }
            }
            canvas.restore()
        }
    }

    private inner class ChevronView : View(this@MainActivity) {
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(18.dp(), 18.dp())
        override fun onDraw(canvas: Canvas) {
            Icons.draw(canvas, KbIcon.NEXT, width / 2f, height / 2f,
                18.dp().toFloat(), textMuted)
        }
    }

    /** Accent ring + check badge for the selected theme card. */
    private inner class CheckBadge : View(this@MainActivity) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
        override fun onDraw(canvas: Canvas) {
            canvas.drawCircle(width / 2f, height / 2f, width / 2f, fill)
            Icons.draw(canvas, KbIcon.DONE, width / 2f, height / 2f,
                width * 0.72f, accentInk)
        }
    }

    /** Accent colour dot; the first (0) is "theme default". */
    private inner class AccentDotView(private val value: Int) : View(this@MainActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f; val cy = height / 2f
            val r = 15.dp().toFloat()
            val selected = value == current.accentOverride
            if (value == 0) {
                paint.style = Paint.Style.FILL
                paint.color = surfaceAlt
                canvas.drawCircle(cx, cy, r, paint)
                // centre dot shows the current theme's own accent
                paint.color = KbTheme.load(current.themeIndex).accent
                canvas.drawCircle(cx, cy, 6.dp().toFloat(), paint)
            } else {
                paint.style = Paint.Style.FILL
                paint.color = value
                canvas.drawCircle(cx, cy, r, paint)
                if (selected) {
                    Icons.draw(canvas, KbIcon.DONE, cx, cy, 18.dp().toFloat(), accentInk)
                }
            }
            if (selected) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.dp().toFloat()
                paint.color = textMain
                canvas.drawCircle(cx, cy, r + 3.dp(), paint)
            }
        }
    }

    /** Mini keyboard mock for a theme card: bg, key rows, accent key. */
    private inner class ThemeMockView(private val theme: KbTheme) : View(this@MainActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val rad = 8.dp().toFloat()
            paint.style = Paint.Style.FILL
            paint.color = theme.bg
            canvas.drawRoundRect(RectF(0f, 0f, w, h), rad, rad, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.dp().toFloat()
            paint.color = hairline
            canvas.drawRoundRect(RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f), rad, rad, paint)

            val pad = 6.dp().toFloat()
            val gap = 3.dp().toFloat()
            val cols = 4
            val keyW = (w - pad * 2 - gap * (cols - 1)) / cols
            val keyH = (h - pad * 2 - gap) / 2f
            paint.style = Paint.Style.FILL
            for (row in 0 until 2) {
                for (col in 0 until cols) {
                    val isAccent = row == 1 && col == cols - 1
                    val isSpecial = row == 1 && col == 0
                    paint.color = when {
                        isAccent -> theme.accent
                        isSpecial -> theme.special
                        else -> theme.key
                    }
                    val l = pad + col * (keyW + gap)
                    val t = pad + row * (keyH + gap)
                    canvas.drawRoundRect(
                        RectF(l, t, l + keyW, t + keyH), 3.dp().toFloat(), 3.dp().toFloat(), paint)
                }
            }
        }
    }

    /**
     * Live preview: a faithful mini keyboard reflecting theme, accent,
     * height, text size, transparency (over a checkerboard so alpha is
     * visible), corner radius, key gap and the suggestion bar toggle.
     */
    private inner class PreviewView : View(this@MainActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }

        override fun onDraw(canvas: Canvas) {
            val s = current
            val t = KbTheme.load(s.themeIndex)
            val accentColor = if (s.accentOverride != 0) s.accentOverride else t.accent
            val w = width.toFloat(); val h = height.toFloat()
            val outerRad = 12.dp().toFloat()

            // checkerboard behind, so background transparency reads clearly
            canvas.save()
            val clip = android.graphics.Path().apply {
                addRoundRect(RectF(0f, 0f, w, h), outerRad, outerRad, android.graphics.Path.Direction.CW)
            }
            canvas.clipPath(clip)
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#1A1C20")
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.color = Color.parseColor("#22252B")
            val cell = 12.dp().toFloat()
            var row = 0
            var y = 0f
            while (y < h) {
                var x = if (row % 2 == 0) 0f else cell
                while (x < w) {
                    canvas.drawRect(x, y, x + cell, y + cell, paint)
                    x += cell * 2
                }
                y += cell; row++
            }

            // keyboard body, anchored to the bottom, scaled by height %
            val kbH = min(h, 132.dp().toFloat() * s.heightPct / 100f *
                if (s.numberRowOn) 1.15f else 1f)
            val kbTop = h - kbH
            paint.color = withAlpha(t.bg, s.bgAlphaPct)
            canvas.drawRect(0f, kbTop, w, h, paint)

            val pad = 6.dp().toFloat()
            val gap = (3f * s.gapPct / 100f).dpF().coerceAtLeast(0.5f)
            val corner = s.cornerDp.dp().toFloat()
            var cursorY = kbTop + pad

            if (s.suggestionBarOn || s.toolbarOn) {
                val barH = kbH * 0.16f
                textPaint.textSize = 12.dp().toFloat() * s.textPct / 100f
                val cy = cursorY + barH / 2f -
                    (textPaint.descent() + textPaint.ascent()) / 2f
                if (s.suggestionBarOn) {
                    textPaint.color = t.muted
                    canvas.drawText("আমি", w * 0.22f, cy, textPaint)
                    textPaint.color = t.text
                    textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    canvas.drawText("কেমন", w * 0.5f, cy, textPaint)
                    textPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                    textPaint.color = t.muted
                    canvas.drawText("আছো", w * 0.78f, cy, textPaint)
                } else {
                    // toolbar-only bar: mini toolbar icons
                    val icons = listOf(KbIcon.CLIPBOARD, KbIcon.SETTINGS, KbIcon.THEME,
                        KbIcon.EMOJI, KbIcon.MIC, KbIcon.HASH)
                    icons.forEachIndexed { i, icon ->
                        val ix = w * (i + 0.5f) / icons.size
                        val iy = cursorY + barH / 2f
                        val isz = min(16.dp().toFloat(), barH * 0.7f)
                        if (icon == KbIcon.HASH) Icons.drawNumberPad(canvas, ix, iy, isz, t.muted)
                        else Icons.draw(canvas, icon, ix, iy, isz, t.muted)
                    }
                }
                cursorY += barH
            }

            val rowsArea = h - pad - cursorY
            val rowCount = if (s.numberRowOn) 5 else 4
            val keyH = (rowsArea - gap * (rowCount - 1)) / rowCount
            textPaint.textSize = 14.dp().toFloat() * s.textPct / 100f

            fun key(l: Float, top: Float, kw: Float, label: String?,
                    fill: Int, labelColor: Int, icon: KbIcon? = null) {
                paint.style = Paint.Style.FILL
                paint.color = withAlpha(fill, s.keyAlphaPct)
                canvas.drawRoundRect(RectF(l, top, l + kw, top + keyH), corner, corner, paint)
                val cx = l + kw / 2f; val cy = top + keyH / 2f
                if (icon != null) {
                    Icons.draw(canvas, icon, cx, cy, min(18.dp().toFloat(), keyH * 0.72f), labelColor)
                } else if (label != null) {
                    textPaint.color = labelColor
                    canvas.drawText(label, cx,
                        cy - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint)
                }
            }

            fun letterRow(labels: String, top: Float, insetCols: Float = 0f) {
                val cols = 10f
                val kw = (w - pad * 2 - gap * (cols - 1)) / cols
                val startX = pad + insetCols * (kw + gap)
                labels.forEachIndexed { idx, ch ->
                    key(startX + idx * (kw + gap), top, kw, ch.toString(), t.key, t.text)
                }
            }

            var rowIdx = 0
            if (s.numberRowOn) {
                letterRow("1234567890", cursorY)
                rowIdx = 1
            }
            letterRow("qwertyuiop", cursorY + (keyH + gap) * rowIdx)
            letterRow("asdfghjkl", cursorY + (keyH + gap) * (rowIdx + 1), insetCols = 0.5f)

            // third row: shift, zxcvbnm, backspace
            run {
                val top = cursorY + (keyH + gap) * (rowIdx + 2)
                val unit = (w - pad * 2 - gap * 9) / 10f
                key(pad, top, unit * 1.5f + gap * 0.5f, null, t.special, t.text, KbIcon.SHIFT)
                "zxcvbnm".forEachIndexed { idx, ch ->
                    key(pad + (unit + gap) * 1.5f + idx * (unit + gap), top, unit,
                        ch.toString(), t.key, t.text)
                }
                key(w - pad - (unit * 1.5f + gap * 0.5f), top, unit * 1.5f + gap * 0.5f,
                    null, t.special, t.text, KbIcon.BACKSPACE)
            }

            // bottom row: EN, globe, space (অভ্র), comma, enter (accent)
            run {
                val top = cursorY + (keyH + gap) * (rowIdx + 3)
                val unit = (w - pad * 2 - gap * 9) / 10f
                var x = pad
                fun bottomKey(units: Float, label: String?, fill: Int,
                              labelColor: Int, icon: KbIcon? = null) {
                    val kw = unit * units + gap * (units - 1)
                    key(x, top, kw, label, fill, labelColor, icon)
                    x += kw + gap
                }
                bottomKey(1.5f, "EN", t.special, t.text)
                bottomKey(1f, null, t.special, t.text, KbIcon.GLOBE)
                bottomKey(4.5f, "অভ্র", t.key, t.muted)
                bottomKey(1f, ",", t.special, t.text)
                bottomKey(2f, null, accentColor, accentInk, KbIcon.ENTER)
            }

            canvas.restore()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.dp().toFloat()
            paint.color = hairline
            canvas.drawRoundRect(RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f), outerRad, outerRad, paint)
        }
    }
}
