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
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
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
    /** App UI language: English / Bangla toggle, persisted in settings. */
    private fun tr(en: String, bn: String): String = if (current.appBangla) bn else en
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
    private var updateDialog: AlertDialog? = null
    private var updateDownloading = false
    private var pendingUpdateVersion: String? = null
    private var awaitingInstallPermission = false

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
        buildFeaturesSection(content)
        buildUpdatesSection(content)
        buildAboutSection(content)
        content.addView(text("HalkaBoard · 1.3.0", 12f, textMuted).apply {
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
        // Update check: app-open + once-a-day alarm, throttled to
        // one network request per day inside UpdateCheck. Never on
        // the keyboard path.
        UpdateCheck.scheduleDaily(this)
        UpdateCheck.maybeRequestNotificationPermission(this)
        UpdateCheck.maybeCheck(this, onUpdate = { version ->
            showUpdatePopup(version)
        })
        refreshThemeSelection()
        refreshAccentSelection()
        refreshPreview()
    }

    override fun onResume() {
        super.onResume()
        if (::statusTitle.isInitialized) refreshStatus()
        if (awaitingInstallPermission) {
            awaitingInstallPermission = false
            val version = pendingUpdateVersion
            pendingUpdateVersion = null
            if (version != null && UpdateCheck.canInstall(this)) {
                if (updateDialog?.isShowing == true) {
                    startPopupDownload(version)
                } else {
                    UpdateCheck.startDownload(this, version)
                }
            }
        }
    }

    // ------------------------------------------------------- update popup

    /**
     * Centred "Update available" popup (always English, like
     * Single Thread). "Update now" downloads with progress inside
     * this same popup, then opens the system installer; after
     * installing, the app relaunches into itself. "Later" hides
     * it for this version for 24 h.
     */
    private fun showUpdatePopup(version: String, force: Boolean = false) {
        if (!UpdateCheck.isNewer(version, UpdateCheck.currentVersion(this))) {
            UpdateCheck.setUpdateAvailable(this, null)
            return
        }
        if (isFinishing || isDestroyed) return
        if (!current.updateCheckOn) return
        if (updateDialog?.isShowing == true || updateDownloading) return
        if (!force &&
            UpdateCheck.updateDismissedVersion(this) == version &&
            System.currentTimeMillis() -
                UpdateCheck.updateDismissedAt(this) < 24L * 60 * 60 * 1000
        ) return

        val message = TextView(this).apply {
            text = "HalkaBoard $version is available. Your app " +
                "version is low. A new version is available with " +
                "security fixes and feature improvements. Update " +
                "now to stay protected and get the latest " +
                "improvements."
            textSize = 15f
            setTextColor(textSecondary)
            setLineSpacing(0f, 1.35f)
        }
        val progress = ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            progress = 0
            visibility = View.GONE
            progressTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList =
                ColorStateList.valueOf(surfaceAlt)
            indeterminateTintList = ColorStateList.valueOf(accent)
            minimumHeight = 6.dp()
            layoutParams = LinearLayout.LayoutParams(-1, 6.dp()).apply {
                topMargin = 16.dp()
            }
        }
        val progressText = TextView(this).apply {
            textSize = 13.5f
            setTextColor(textSecondary)
            visibility = View.GONE
            setPadding(0, 8.dp(), 0, 0)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24.dp(), 8.dp(), 24.dp(), 4.dp())
            addView(message)
            addView(progress)
            addView(progressText)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Update available")
            .setView(content)
            .setCancelable(false)
            .setNegativeButton("Later") { _, _ ->
                UpdateCheck.setUpdateDismissed(this, version)
            }
            .setPositiveButton("Update now", null)
            .create()
        dialog.setOnShowListener {
            val updateBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val laterBtn = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            updateBtn.setTextColor(accent)
            laterBtn.setTextColor(textMuted)
            updateBtn.setOnClickListener {
                if (!UpdateCheck.canInstall(this)) {
                    message.text = "To update itself, HalkaBoard " +
                        "needs permission to install apps. You can " +
                        "turn this off again in Settings."
                    updateBtn.text = "Open Settings"
                    updateBtn.setOnClickListener {
                        pendingUpdateVersion = version
                        awaitingInstallPermission = true
                        try {
                            startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:$packageName")
                                )
                            )
                        } catch (_: Exception) {
                            awaitingInstallPermission = false
                            Toast.makeText(
                                this, "Could not open Settings",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    return@setOnClickListener
                }
                startPopupDownload(version)
            }
        }
        dialog.setOnDismissListener {
            if (updateDialog === dialog) updateDialog = null
        }
        dialog.window?.decorView?.tag =
            arrayOf(message, progress, progressText)
        updateDialog = dialog
        dialog.show()
    }

    /** Download inside the popup: progress bar + % in the dialog. */
    private fun startPopupDownload(version: String) {
        if (!UpdateCheck.isNewer(version, UpdateCheck.currentVersion(this))) {
            UpdateCheck.setUpdateAvailable(this, null)
            updateDialog?.dismiss()
            return
        }
        val dialog = updateDialog
        if (dialog == null || !dialog.isShowing) {
            UpdateCheck.startDownload(this, version)
            return
        }
        if (updateDownloading) return
        updateDownloading = true
        @Suppress("UNCHECKED_CAST")
        val views = dialog.window?.decorView?.tag as? Array<View>
        val message = views?.getOrNull(0) as? TextView
        val progress = views?.getOrNull(1) as? ProgressBar
        val progressText = views?.getOrNull(2) as? TextView
        val updateBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val laterBtn = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        val startedAt = System.currentTimeMillis()
        message?.text = "Downloading the update…"
        progress?.visibility = View.VISIBLE
        progress?.isIndeterminate = false
        progress?.progress = 0
        progressText?.visibility = View.VISIBLE
        progressText?.text = "Downloading… 0%"
        updateBtn.isEnabled = false
        laterBtn.isEnabled = false
        UpdateCheck.notifyProgress(this, version, -1)
        Thread {
            val file = UpdateCheck.downloadAndVerify(this, version) { pct ->
                UpdateCheck.notifyProgress(this, version, pct)
                runOnUiThread {
                    if (dialog.isShowing) {
                        progress?.isIndeterminate = false
                        progress?.progress = pct
                        progressText?.text = "Downloading… $pct%"
                    }
                }
            }
            runOnUiThread {
                updateDownloading = false
                if (!dialog.isShowing) {
                    if (file != null) {
                        UpdateCheck.setUpdateRelaunch(this, true)
                        if (!UpdateCheck.install(this, file, version)) {
                            UpdateCheck.setUpdateRelaunch(this, false)
                        }
                    }
                    return@runOnUiThread
                }
                if (file == null) {
                    message?.text = "Download failed. " +
                        "Check your connection and try again."
                    progress?.visibility = View.GONE
                    progressText?.visibility = View.GONE
                    updateBtn.text = "Try again"
                    updateBtn.isEnabled = true
                    laterBtn.isEnabled = true
                    updateBtn.setOnClickListener {
                        startPopupDownload(version)
                    }
                    UpdateCheck.notifyStatus(
                        this, "Download failed",
                        "Check your connection. Tap to try again",
                        retryVersion = version, autoCancel = false
                    )
                } else {
                    progress?.isIndeterminate = false
                    progress?.progress = 100
                    progressText?.text = "Downloading… 100%"
                    message?.text =
                        "Downloaded. Confirm the update to finish."
                    UpdateCheck.notifyProgress(
                        this, version, 100, "Opening installer…"
                    )
                    // Keep full progress visible briefly (small APK
                    // may finish instantly), then hand to installer.
                    val shownMs = System.currentTimeMillis() - startedAt
                    val waitMs = (900L - shownMs).coerceAtLeast(350L)
                    progressText?.postDelayed({
                        if (!dialog.isShowing) return@postDelayed
                        progressText.text = "Opening installer…"
                        UpdateCheck.setUpdateRelaunch(this, true)
                        val ok = UpdateCheck.install(this, file, version)
                        if (ok) {
                            dialog.dismiss()
                        } else {
                            UpdateCheck.setUpdateRelaunch(this, false)
                            message?.text = "Update failed. " +
                                "Could not start the installer."
                            updateBtn.text = "Try again"
                            updateBtn.isEnabled = true
                            laterBtn.isEnabled = true
                            updateBtn.setOnClickListener {
                                startPopupDownload(version)
                            }
                        }
                    }, waitMs)
                }
            }
        }.apply { isDaemon = true; name = "halka-popup-download" }.start()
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
        titles.addView(text(tr("Light keyboard", "হালকা কিবোর্ড"), 13f, textMuted).apply {
            setPadding(0, 2.dp(), 0, 0)
        })
        row.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        // Language toggle: EN | বাংলা segmented pill. Both segments
        // are the same fixed size (wrap-content made them uneven and
        // the Bangla baseline sat lower), text centred with font
        // padding off so EN and বাংলা share one optical centre line.
        // Selection only changes colour, never size or position.
        val langToggle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(surface, 999, hairline)
            setPadding(3.dp(), 3.dp(), 3.dp(), 3.dp())
        }
        for ((label, bangla) in listOf("EN" to false, "বাংলা" to true)) {
            val selected = current.appBangla == bangla
            langToggle.addView(text(label, 12f, if (selected) accentInk else textSecondary, medium = true).apply {
                gravity = Gravity.CENTER
                includeFontPadding = false
                if (selected) background = rounded(accent, 999)
                isClickable = true
                setOnClickListener {
                    if (current.appBangla != bangla) {
                        current = current.copy(appBangla = bangla)
                        KbSettings.save(this@MainActivity, current)
                        recreate()
                    }
                }
            }, LinearLayout.LayoutParams(56.dp(), 30.dp()))
        }
        row.addView(langToggle)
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
        labelRow.addView(sectionLabel(tr("LIVE PREVIEW", "লাইভ প্রিভিউ")),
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
        parent.addView(sectionHeader(tr("STATUS", "অবস্থা"), first = true))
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
        enableButton = actionButton(tr("1. Enable", "১. চালু করো")) {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        switchButton = actionButton(tr("2. Switch", "২. বেছে নাও")) {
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
        parent.addView(sectionHeader(tr("APPEARANCE", "চেহারা")))
        parent.addView(buildThemeGrid())

        // Accent colour
        val accentCard = groupCard(topMargin = 12)
        accentCard.addView(rowHeader(
            IconKind.DROPLET, tr("Accent colour", "অ্যাকসেন্ট রঙ"), tr("Highlight colour for special keys", "বিশেষ কী-র হাইলাইট রঙ"),
            trailing = text("", 13f, textMuted).also { accentCaption = it }
        ))
        val dots = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(16.dp(), 2.dp(), 16.dp(), 16.dp())
        }
        for (a in KbSettings.ACCENTS) {
            val dot = AccentDotView(a).apply {
                contentDescription = if (a == 0) tr("Theme accent", "থিমের অ্যাকসেন্ট") else tr("Custom accent", "নিজের অ্যাকসেন্ট")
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
            IconKind.LAYERS, tr("Background transparency", "ব্যাকগ্রাউন্ড স্বচ্ছতা"), tr("See-through keyboard background", "কিবোর্ডের পেছনটা দেখা যাবে"),
            40, 100, current.bgAlphaPct, "%"
        ) { current = current.copy(bgAlphaPct = it); persist() })
        card.addView(divider())
        card.addView(sliderBlock(
            IconKind.SQUARE, tr("Key transparency", "কী স্বচ্ছতা"), tr("See-through keys", "কী-গুলো স্বচ্ছ হবে"),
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
            accentCaption.text = if (current.accentOverride == 0) tr("Theme default", "থিমের ডিফল্ট") else tr("Custom", "নিজের")
        }
    }

    private fun buildLayoutSection(parent: LinearLayout) {
        parent.addView(sectionHeader(tr("LAYOUT", "লেআউট")))
        val card = groupCard()
        card.addView(sliderBlock(
            IconKind.HEIGHT, tr("Keyboard height", "কিবোর্ডের উচ্চতা"), tr("Taller or shorter keyboard", "কিবোর্ড লম্বা বা খাটো"),
            85, 120, current.heightPct, "%"
        ) { current = current.copy(heightPct = it); persist() })
        card.addView(divider())
        card.addView(sliderBlock(
            IconKind.TYPE, tr("Text size", "অক্ষরের আকার"), tr("Key label size", "কী-র অক্ষরের আকার"),
            80, 130, current.textPct, "%"
        ) { current = current.copy(textPct = it); persist() })
        card.addView(divider())
        card.addView(sliderBlock(
            IconKind.CORNER, tr("Corner radius", "কোণার গোলভাব"), tr("How round the keys are", "কী কতটা গোল হবে"),
            0, 20, current.cornerDp, " dp"
        ) { current = current.copy(cornerDp = it); persist() })
        card.addView(divider())
        card.addView(sliderBlock(
            IconKind.GAP, tr("Key gap", "কী-র ফাঁক"), tr("Space between keys", "কী-গুলোর মাঝের ফাঁক"),
            0, 200, current.gapPct, "%"
        ) { current = current.copy(gapPct = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.HASH, tr("Number row", "সংখ্যার সারি"), tr("1–0 on top, off by default", "উপরে ১–০, ডিফল্টে বন্ধ"), current.numberRowOn
        ) { current = current.copy(numberRowOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.HASH, tr("Auto number pad", "নাম্বার প্যাড অটো-খুলবে"),
            tr("Open number pad in number/phone fields", "সংখ্যা/ফোনের ঘরে নাম্বার প্যাড খুলবে"), current.autoNumberPadOn
        ) { current = current.copy(autoNumberPadOn = it); persist() })
        card.addView(divider())
        card.addView(buildLangSwitchBlock())
        parent.addView(card)
    }

    /**
     * Language-switch choice: EN/BN button (default) vs spacebar
     * slide. Segmented pill + a plain explanation of the selected
     * system, so the choice is transparent before it is made.
     * Persisted immediately; the pinned preview shows the bottom
     * row either way.
     */
    private fun buildLangSwitchBlock(): LinearLayout {
        val block = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        block.addView(rowHeader(
            IconKind.GLOBE, tr("Language switch", "ভাষা বদলানো"),
            tr("How to switch English ⇄ বাংলা", "English ⇄ বাংলা কীভাবে বদলাবে"),
            verticalPadding = 12
        ))
        val segmented = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(surfaceAlt, 999, hairline)
            setPadding(3.dp(), 3.dp(), 3.dp(), 3.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = 16.dp(); rightMargin = 16.dp() }
        }
        val explanation = text("", 13f, textMuted).apply {
            setLineSpacing(0f, 1.4f)
            setPadding(16.dp(), 10.dp(), 16.dp(), 14.dp())
        }
        val options = listOf(
            false to tr("EN/BN button", "EN/BN বাটন"),
            true to "Space slide"
        )
        val optionViews = mutableListOf<TextView>()
        fun refresh() {
            options.forEachIndexed { idx, (slide, _) ->
                val selected = current.langSwitchSlide == slide
                optionViews[idx].setTextColor(if (selected) accentInk else textSecondary)
                optionViews[idx].background =
                    if (selected) rounded(accent, 999) else null
            }
            explanation.text = if (current.langSwitchSlide) tr(
                "No EN/BN key — the spacebar gets wider. " +
                    "Fast slide on the spacebar switches " +
                    "English ⇄ বাংলা; hold the spacebar, then " +
                    "slide, to move the cursor.",
                "EN/BN বাটন থাকবে না — স্পেসবার বড় হবে। " +
                    "স্পেসবারে দ্রুত slide করলে English ⇄ বাংলা " +
                    "বদলাবে; স্পেসবার ধরে রেখে slide করলে " +
                    "কার্সর সরবে।"
            ) else tr(
                "EN/BN key sits on the bottom row. Sliding on " +
                    "the spacebar moves the cursor.",
                "নিচের সারিতে EN/BN বাটন থাকবে। স্পেসবারে " +
                    "সোয়াইপ করলে কার্সর সরবে।"
            )
        }
        for ((slide, label) in options) {
            val option = text(label, 14f, textSecondary, medium = true).apply {
                gravity = Gravity.CENTER
                setPadding(12.dp(), 9.dp(), 12.dp(), 9.dp())
                isClickable = true
                isFocusable = true
                contentDescription = label
                setOnClickListener {
                    if (current.langSwitchSlide != slide) {
                        current = current.copy(langSwitchSlide = slide)
                        persist(); refresh()
                    }
                }
            }
            optionViews.add(option)
            segmented.addView(option, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        block.addView(segmented)
        block.addView(explanation)
        refresh()
        return block
    }

    private fun buildTypingSection(parent: LinearLayout) {
        parent.addView(sectionHeader(tr("TYPING & FEEDBACK", "টাইপিং ও ফিডব্যাক")))
        val card = groupCard()

        lateinit var strengthBlock: View
        lateinit var strengthSeek: SeekBar
        card.addView(toggleRow(
            IconKind.VIBRATE, tr("Vibration", "ভাইব্রেশন"), tr("Vibrate on key press", "কী চাপলে ভাইব্রেশন"), current.vibrationOn
        ) { on ->
            current = current.copy(vibrationOn = on); persist()
            strengthBlock.alpha = if (on) 1f else 0.35f
            strengthSeek.isEnabled = on
        })
        card.addView(divider())
        val strength = sliderBlock(
            IconKind.ACTIVITY, tr("Vibration strength", "ভাইব্রেশনের শক্তি"), tr("How strong the buzz is", "ভাইব্রেশন কতটা জোরে হবে"),
            0, 40, current.vibrationMs, " ms"
        ) { current = current.copy(vibrationMs = it); persist() }
        strengthBlock = strength
        strengthSeek = strength.tag as SeekBar
        strengthBlock.alpha = if (current.vibrationOn) 1f else 0.35f
        strengthSeek.isEnabled = current.vibrationOn
        card.addView(strengthBlock)
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.EYE, tr("Key-press preview bubble", "কী-প্রেস প্রিভিউ বাবল"), tr("Big letter pops up on press", "চাপ দিলে বড় অক্ষর ভেসে ওঠে"), current.previewOn
        ) { current = current.copy(previewOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.SPARKLES, tr("Animations", "অ্যানিমেশন"), tr("Smooth key and mode transitions", "মসৃণ কী ও মোড বদল"), current.animationsOn
        ) { current = current.copy(animationsOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.LIST, tr("Suggestion bar", "সাজেশন বার"), tr("Word suggestions above the keys", "কী-র উপরে শব্দের সাজেশন"), current.suggestionBarOn
        ) { current = current.copy(suggestionBarOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.LIST, tr("Learn my words", "আমার শব্দ শিখবে"),
            tr("Remembers words you type for better suggestions and next-word prediction. Only on this phone, never in password fields.",
                "তুমি যেসব শব্দ লেখো মনে রেখে ভালো সাজেশন ও পরের শব্দের prediction দেবে। শুধু এই ফোনেই, পাসওয়ার্ড ফিল্ডে কখনো নয়।"),
            current.learnWordsOn
        ) { current = current.copy(learnWordsOn = it); persist() })
        card.addView(divider())
        val clearLearned = rowHeader(
            IconKind.RESET, tr("Clear learned words", "শেখা শব্দ মুছে ফেলো"),
            tr("Delete everything the keyboard learned from your typing", "টাইপিং থেকে কিবোর্ড যা শিখেছে সব মুছে ফেলো"),
            titleColor = red, iconColor = red
        )
        clearLearned.isClickable = true
        clearLearned.foreground = ripple(0)
        clearLearned.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(tr("Clear learned words?", "শেখা শব্দ মুছবে?"))
                .setMessage(tr(
                    "All learned words and predictions will be deleted from this phone.",
                    "শেখা সব শব্দ ও prediction এই ফোন থেকে মুছে যাবে।"))
                .setNegativeButton(tr("Cancel", "বাতিল"), null)
                .setPositiveButton(tr("Clear", "মুছে ফেলো")) { _, _ ->
                    RustCore.dictClearSafe()
                    getSharedPreferences(KbSettings.PREFS, MODE_PRIVATE)
                        .edit().remove("personal_dict").apply()
                }
                .show()
        }
        card.addView(clearLearned)
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.TYPE, tr("Double-space period", "ডাবল-স্পেসে দাঁড়ি/পিরিয়ড"),
            tr("Double-space for period (। in Bangla)", "দুইবার স্পেসে দাঁড়ি/পিরিয়ড"), current.doubleSpacePeriodOn
        ) { current = current.copy(doubleSpacePeriodOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.SHIFT, tr("Auto-capitalize", "অটো ক্যাপিটাল"),
            tr("Capitalize sentence starts (English)", "বাক্যের শুরুতে বড় অক্ষর (English)"), current.autoCapitalizeOn
        ) { current = current.copy(autoCapitalizeOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.LIST, tr("Toolbar", "টুলবার"),
            tr("Clipboard, theme, voice and more", "ক্লিপবোর্ড, থিম, ভয়েস ইত্যাদি"), current.toolbarOn
        ) { current = current.copy(toolbarOn = it); persist() })
        card.addView(divider())
        card.addView(toggleRow(
            IconKind.CLIPBOARD, tr("Clipboard history", "ক্লিপবোর্ড হিস্ট্রি"),
            tr(
                "Off by default. When on, saves your last 10 copied texts " +
                    "(up to 2,000 characters each) on this phone only — " +
                    "never from password fields or clips marked sensitive. " +
                    "Turning it off deletes the saved history.",
                "ডিফল্টে বন্ধ। চালু করলে শেষ ১০টি কপি করা লেখা (প্রতিটি " +
                    "সর্বোচ্চ ২,০০০ অক্ষর) শুধু এই ফোনেই সংরক্ষণ করে — " +
                    "পাসওয়ার্ড ফিল্ড বা sensitive হিসেবে চিহ্নিত কপি কখনোই নয়। " +
                    "বন্ধ করলেই সংরক্ষিত হিস্ট্রি মুছে যায়।"
            ), current.clipboardOn
        ) { on ->
            current = current.copy(clipboardOn = on); persist()
            // Disabling deletes the stored history immediately, not
            // just stops collecting new copies.
            if (!on) KbSettings.clearClipHistory(this)
        })
        card.addView(divider())
        // Auto-clear for unpinned clips (pinned never expire).
        card.addView(rowHeader(
            IconKind.CLIPBOARD, tr("Clipboard auto-clear", "ক্লিপবোর্ড অটো-মুছবে"),
            tr("Unpinned copies delete themselves after this long. Pinned copies stay.",
                "Pin করা ছাড়া বাকি কপি এই সময় পর নিজে মুছে যাবে। Pin করা থাকবে।"),
            verticalPadding = 12
        ))
        val clipSegmented = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(surfaceAlt, 999, hairline)
            setPadding(3.dp(), 3.dp(), 3.dp(), 3.dp())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = 16.dp(); rightMargin = 16.dp(); bottomMargin = 14.dp() }
        }
        val clipOptions = listOf(
            0 to tr("Never", "কখনো না"),
            1 to tr("1 hour", "১ ঘণ্টা"),
            24 to tr("24 hours", "২৪ ঘণ্টা")
        )
        val clipOptionViews = mutableListOf<TextView>()
        fun refreshClipOptions() {
            clipOptions.forEachIndexed { idx, (hours, _) ->
                val selected = current.clipAutoClearHours == hours
                clipOptionViews[idx].setTextColor(if (selected) accentInk else textSecondary)
                clipOptionViews[idx].background =
                    if (selected) rounded(accent, 999) else null
            }
        }
        for ((hours, label) in clipOptions) {
            val option = text(label, 14f, textSecondary, medium = true).apply {
                gravity = Gravity.CENTER
                setPadding(12.dp(), 9.dp(), 12.dp(), 9.dp())
                isClickable = true
                isFocusable = true
                contentDescription = label
                setOnClickListener {
                    if (current.clipAutoClearHours != hours) {
                        current = current.copy(clipAutoClearHours = hours)
                        persist(); refreshClipOptions()
                    }
                }
            }
            clipOptionViews.add(option)
            clipSegmented.addView(option, LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        refreshClipOptions()
        card.addView(clipSegmented)
        card.addView(divider())
        val clearClip = rowHeader(
            IconKind.RESET, tr("Clear clipboard history", "ক্লিপবোর্ড হিস্ট্রি মুছে ফেলো"),
            tr("Delete saved copies (pinned stay)", "সংরক্ষিত কপি মুছো (pin করা থাকবে)"),
            titleColor = red, iconColor = red
        )
        clearClip.isClickable = true
        clearClip.foreground = ripple(0)
        clearClip.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(tr("Clear clipboard history?", "ক্লিপবোর্ড হিস্ট্রি মুছবে?"))
                .setMessage(tr(
                    "All saved copies will be deleted from this phone.",
                    "সংরক্ষিত সব কপি এই ফোন থেকে মুছে যাবে।"))
                .setNegativeButton(tr("Cancel", "বাতিল"), null)
                .setPositiveButton(tr("Clear", "মুছে ফেলো")) { _, _ ->
                    KbSettings.clearClipHistory(this)
                }
                .show()
        }
        card.addView(clearClip)
        parent.addView(card)
    }

    private fun buildFeaturesSection(parent: LinearLayout) {
        parent.addView(sectionHeader(tr("FEATURES", "ফিচার")))
        val card = groupCard()
        val features = listOf(
            Triple(IconKind.GLOBE, tr("English + Bangla", "English + বাংলা"),
                tr("EN/BN button or spacebar slide — your choice in Layout",
                    "EN/BN বাটন বা space slide — লেআউটে তোমার পছন্দ")),
            Triple(IconKind.LIST, tr("Suggestion bar", "সাজেশন বার"),
                tr("Typed word in the middle, suggestions on both sides", "লেখা শব্দ মাঝখানে, সাজেশন দুই পাশে")),
            Triple(IconKind.SMILE, tr("All emoji", "সব ইমোজি"),
                tr("3,773 in 9 categories, long-press for skin tone", "৯ ক্যাটাগরিতে ৩,৭৭৩টি, লং-প্রেসে স্কিন-টোন")),
            Triple(IconKind.ENTER, tr("Smart Enter", "স্মার্ট Enter"),
                tr("Search, Send, Next, Done — changes automatically", "Search, Send, Next, Done — অটো বদলায়")),
            Triple(IconKind.EYE, tr("Key-press preview", "কী-প্রেস প্রিভিউ"),
                tr("A big letter pops up as you press", "চাপ দিলেই উপরে বড় অক্ষর ভেসে ওঠে")),
            Triple(IconKind.BACKSPACE, tr("Smooth backspace", "স্মুথ ব্যাকস্পেস"),
                tr("Hold to speed up, deletes word by word", "ধরে রাখলে গতি বাড়ে, শব্দ ধরে মোছে")),
            Triple(IconKind.HASH, tr("Number row", "সংখ্যার সারি"),
                tr("1–0 on top, long-press for ! @ # $ %", "উপরে ১–০, লং-প্রেসে ! @ # $ %")),
            Triple(IconKind.CLIPBOARD, tr("Clipboard", "ক্লিপবোর্ড"),
                tr("Optional, off by default: last 10 copies, only on this phone",
                    "ঐচ্ছিক, ডিফল্টে বন্ধ: শেষ ১০টি কপি, শুধু এই ফোনেই থাকে")),
            Triple(IconKind.CLIPBOARD, tr("Hold C / V", "C / V ধরে রাখো"),
                tr("Hold C to copy the selection, hold V to paste",
                    "C ধরে রাখলে সিলেক্ট করা লেখা কপি, V ধরে রাখলে পেস্ট")),
            Triple(IconKind.MIC, tr("Voice typing", "ভয়েস টাইপিং"),
                tr("Bangla/English via Android's speech service (may be online)",
                    "বাংলা/English — Android-এর স্পিচ সার্ভিসে (অনলাইন হতে পারে)")),
            Triple(IconKind.LIST, tr("Spacebar swipe", "স্পেসবার সোয়াইপ"),
                tr("Button mode: moves the cursor. Slide mode: switches language",
                    "বাটন মোডে কার্সর সরে, slide মোডে ভাষা বদলায়")),
            Triple(IconKind.FEATHER, tr("Lightweight design", "হালকা ডিজাইন"),
                tr("One Canvas view, fast even on 2 GB RAM", "একটাই Canvas ভিউ, 2 GB RAM-এও দ্রুত"))
        )
        features.forEachIndexed { idx, (icon, title, subtitle) ->
            if (idx > 0) card.addView(divider())
            card.addView(rowHeader(icon, title, subtitle, verticalPadding = 12))
        }
        parent.addView(card)
    }


    private fun buildUpdatesSection(parent: LinearLayout) {
        parent.addView(sectionHeader(tr("UPDATES", "আপডেট")))
        val card = groupCard()
        card.addView(toggleRow(
            IconKind.CODE, tr("Check for updates", "আপডেট যাচাই"),
            tr(
                "Once a day, ask GitHub if a newer HalkaBoard " +
                    "release exists and notify you. Nothing you " +
                    "type is ever sent. Off = no network requests.",
                "দিনে একবার GitHub-এ দেখে নতুন HalkaBoard " +
                    "release এসেছে কিনা, এলে notification দেবে। " +
                    "তুমি যা টাইপ করো তা কখনো পাঠানো হয় না। " +
                    "বন্ধ করলে কোনো network request-ই হবে না।"
            ), current.updateCheckOn
        ) { on ->
            current = current.copy(updateCheckOn = on); persist()
            UpdateCheck.scheduleDaily(this)
            if (on) {
                UpdateCheck.maybeRequestNotificationPermission(this)
                UpdateCheck.maybeCheck(this, force = true,
                    onUpdate = { v -> showUpdatePopup(v, force = true) })
            }
        })
        card.addView(divider())
        val checkNow = rowHeader(
            IconKind.RESET, tr("Check now", "এখনই যাচাই করো"),
            tr("Current version: 1.3.0", "বর্তমান version: 1.3.0"),
            trailing = ChevronView()
        )
        checkNow.isClickable = true
        checkNow.foreground = ripple(0)
        checkNow.setOnClickListener {
            android.widget.Toast.makeText(
                this, "Checking for updates…",
                android.widget.Toast.LENGTH_SHORT
            ).show()
            UpdateCheck.maybeCheck(this, force = true,
                onResult = { message ->
                    android.widget.Toast.makeText(
                        this, message, android.widget.Toast.LENGTH_LONG
                    ).show()
                },
                onUpdate = { v -> showUpdatePopup(v, force = true) })
        }
        card.addView(checkNow)
        parent.addView(card)
    }

    private fun buildAboutSection(parent: LinearLayout) {
        parent.addView(sectionHeader(tr("ABOUT", "সম্পর্কে")))
        val card = groupCard()

        // Privacy (full text kept, tidied under its row)
        val privacy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        privacy.addView(rowHeader(IconKind.SHIELD, tr("Privacy", "গোপনীয়তা"), tr("Nothing you type leaves your phone", "তুমি যা টাইপ করো তা ফোনের বাইরে যায় না"), verticalPadding = 14))
        privacy.addView(text(
            tr(
                "Nothing you type ever leaves your phone — no " +
                    "servers, no tracking. The internet permission " +
                    "is used only for the once-a-day update check " +
                    "on GitHub (Settings -> Updates; turn it off " +
                    "and the app makes no network requests). Clipboard " +
                    "history is off unless you turn it on, and then keeps " +
                    "only your last 10 copied texts on this phone. " +
                    "Voice typing is the one exception: recognition is " +
                    "done by Android's speech service, not HalkaBoard, " +
                    "and that service may process your voice online " +
                    "under its own policy. HalkaBoard never records or " +
                    "stores audio.",
                "তুমি যা টাইপ করো তা ফোনের বাইরে কোথাও যায় না — " +
                    "কোনো সার্ভার নেই, কোনো ট্র্যাকিং নেই। ইন্টারনেট " +
                    "পারমিশন শুধু দিনে একবার GitHub-এ আপডেট যাচাইয়ের " +
                    "জন্য (Settings -> আপডেট; বন্ধ করলে কোনো network " +
                    "request-ই হবে না)। ক্লিপবোর্ড হিস্ট্রি তুমি চালু না " +
                    "করলে বন্ধই থাকে; চালু করলে শেষ ১০টি কপি করা লেখা " +
                    "শুধু এই ফোনেই থাকে। একমাত্র ব্যতিক্রম ভয়েস টাইপিং: " +
                    "শনাক্তকরণ HalkaBoard করে না, Android-এর স্পিচ সার্ভিস " +
                    "করে, এবং সেই সার্ভিস নিজের নীতি অনুযায়ী তোমার কণ্ঠ " +
                    "অনলাইনে প্রসেস করতে পারে। HalkaBoard কখনো অডিও " +
                    "রেকর্ড বা সংরক্ষণ করে না।"
            ),
            13.5f, textSecondary
        ).apply {
            setLineSpacing(0f, 1.45f)
            setPadding(62.dp(), 0, 16.dp(), 16.dp())
        })
        card.addView(privacy)
        card.addView(divider())

        val github = rowHeader(
            IconKind.CODE, "GitHub", tr("Source code on GitHub", "GitHub-এ সোর্স কোড"),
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
            IconKind.RESET, tr("Reset all settings", "সব ডিফল্টে ফেরাও"), tr("Back to default theme, size and toggles", "থিম, আকার, টগল — সব আগের মতো"),
            titleColor = red, iconColor = red
        )
        reset.isClickable = true
        reset.foreground = ripple(0)
        reset.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(tr("Reset all settings?", "সব ডিফল্টে ফেরাও?"))
                .setMessage(tr("Theme, size and toggles will go back to defaults.", "থিম, আকার, টগল — সব আগের মতো হয়ে যাবে।"))
                .setNegativeButton(tr("Cancel", "বাতিল"), null)
                .setPositiveButton(tr("Reset", "রিসেট")) { _, _ ->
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
                statusTitle.text = tr("Enabled and selected", "চালু আছে, বেছে নেওয়া হয়েছে")
                statusSubtitle.text = tr("Ready to type", "টাইপ করার জন্য তৈরি")
                styleButton(enableButton, primary = false)
                styleButton(switchButton, primary = false)
            }
            enabled -> {
                statusDot.background = dot(accent)
                statusTitle.text = tr("Enabled — now switch", "চালু আছে, এবার বেছে নাও")
                statusSubtitle.text = tr("Tap step 2 to choose HalkaBoard", "২ নম্বর ধাপে HalkaBoard বেছে নাও")
                styleButton(enableButton, primary = false)
                styleButton(switchButton, primary = true)
            }
            else -> {
                statusDot.background = dot(red)
                statusTitle.text = tr("Not enabled yet", "এখনো চালু হয়নি")
                statusSubtitle.text = tr("Start at step 1", "১ নম্বর ধাপ থেকে শুরু করো")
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
        FEATHER, SHIELD, CODE, RESET, HASH, CLIPBOARD, SHIFT, MIC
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
                    val kr = if (theme.glass) 5.dp().toFloat() else 3.dp().toFloat()
                    canvas.drawRoundRect(
                        RectF(l, t, l + keyW, t + keyH), kr, kr, paint)
                    if (theme.glass && !isAccent) {
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = 1.dp().toFloat()
                        paint.color = 0x59FFFFFF
                        canvas.drawRoundRect(
                            RectF(l + 0.5f, t + 0.5f, l + keyW - 0.5f, t + keyH - 0.5f),
                            kr, kr, paint)
                        paint.color = 0xB3FFFFFF.toInt()
                        paint.strokeCap = Paint.Cap.ROUND
                        canvas.drawLine(l + kr, t + 1.dp(), l + keyW - kr, t + 1.dp(), paint)
                        paint.style = Paint.Style.FILL
                    }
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
                        KbIcon.EMOJI, KbIcon.HASH, KbIcon.MIC)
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
                    fill: Int, labelColor: Int, icon: KbIcon? = null,
                    labelScale: Float = 1f) {
                paint.style = Paint.Style.FILL
                paint.color = withAlpha(fill, s.keyAlphaPct)
                val kr = if (t.glass) maxOf(corner, 10.dp().toFloat()) else corner
                if (t.glass) {
                    paint.color = 0x38000000
                    canvas.drawRoundRect(RectF(l, top + 1.dp(), l + kw, top + keyH + 1.dp()), kr, kr, paint)
                    paint.color = withAlpha(fill, s.keyAlphaPct)
                }
                canvas.drawRoundRect(RectF(l, top, l + kw, top + keyH), kr, kr, paint)
                if (t.glass) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 1.dp().toFloat()
                    paint.color = 0x59FFFFFF
                    canvas.drawRoundRect(
                        RectF(l + 0.5f, top + 0.5f, l + kw - 0.5f, top + keyH - 0.5f), kr, kr, paint)
                    paint.color = 0xB3FFFFFF.toInt()
                    paint.strokeCap = Paint.Cap.ROUND
                    canvas.drawLine(l + kr * 0.9f, top + 1.dp(), l + kw - kr * 0.9f, top + 1.dp(), paint)
                    paint.style = Paint.Style.FILL
                }
                val cx = l + kw / 2f; val cy = top + keyH / 2f
                if (icon != null) {
                    Icons.draw(canvas, icon, cx, cy, min(18.dp().toFloat(), keyH * 0.72f), labelColor)
                } else if (label != null) {
                    textPaint.color = labelColor
                    val oldSize = textPaint.textSize
                    textPaint.textSize = oldSize * labelScale
                    canvas.drawText(label, cx,
                        cy - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint)
                    textPaint.textSize = oldSize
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

            // Bottom row mirrors the real keyboard (weights
            // scaled to a 10-unit row): ?123, [EN/BN], emoji,
            // comma, space, period, enter. Emoji/comma/period
            // match a letter key's width; spacebar label smaller.
            run {
                val top = cursorY + (keyH + gap) * (rowIdx + 3)
                val unit = (w - pad * 2 - gap * 9) / 10f
                var x = pad
                fun bottomKey(units: Float, label: String?, fill: Int,
                              labelColor: Int, icon: KbIcon? = null,
                              labelScale: Float = 1f) {
                    val kw = unit * units + gap * (units - 1)
                    key(x, top, kw, label, fill, labelColor, icon, labelScale)
                    x += kw + gap
                }
                bottomKey(1.29f, "?123", t.special, t.text)
                if (!s.langSwitchSlide)
                    bottomKey(0.95f, "EN", t.special, t.text)
                bottomKey(1f, null, t.special, t.text, KbIcon.EMOJI)
                bottomKey(1f, ",", t.key, t.text)
                bottomKey(if (s.langSwitchSlide) 4.33f else 3.38f,
                    "বাংলা", t.key, t.muted, labelScale = 0.78f)
                bottomKey(1f, ".", t.key, t.text)
                bottomKey(1.38f, null, accentColor, accentInk, KbIcon.ENTER)
            }

            canvas.restore()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.dp().toFloat()
            paint.color = hairline
            canvas.drawRoundRect(RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f), outerRad, outerRad, paint)
        }
    }
}
