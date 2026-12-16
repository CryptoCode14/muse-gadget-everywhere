package ai.muse.gadgeteverywhere

import android.content.Context
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.EditText

/** Shared visual kit: cards, buttons, status rows. One place so both
 *  screens stay in the same world. All dp scale with density; sp text
 *  stays readable on a 10-foot TV and a 6-inch phone alike. */
object Ui {

    fun Context.dp(n: Int): Int = (n * resources.displayMetrics.density).toInt()

    /** Brand ink with API-24-safe color lookup (getColor(int) is 23+). */
    @Suppress("DEPRECATION")
    fun Context.brand(resId: Int): Int = resources.getColor(resId)

    /** DESIGN.md radius tokens. Every background, ripple mask, and
     *  outline for a component MUST use the same token, or the focused
     *  state reads as square/clipped on TV (Phase 7 bug). */
    const val BUTTON_RADIUS_DP = 18
    const val CARD_RADIUS_DP = 18
    const val NAV_RADIUS_DP = 12

    // DESIGN.md v6 HALO hybrid tokens (body 30px@1080p=15sp, gap 24px=12dp, focus 1.06+6px ring) (Round 1 consolidation): one source for
    // spacing/type/motion so screens cannot drift apart again.
    const val SPACE_XS = 4; const val SPACE_S = 8; const val SPACE_M = 12
    const val SPACE_L = 16; const val SPACE_XL = 24; const val SPACE_XXL = 40
    const val BUTTON_MIN_HEIGHT_DP = 44
    const val ROW_GAP_DP = 12
    const val TYPE_CAPTION_SP = 13f   // TV floor, never below
    const val TYPE_BODY_SP = 15f
    const val TYPE_BUTTON_SP = 14f
    const val TYPE_SECTION_SP = 15f
    const val MOTION_FOCUS_MS = 140L
    const val MOTION_PAGE_MS = 180L
    const val FOCUS_SCALE = 1.06f

    /** Respect animator-off / reduced-motion: instant state, no scale. */
    fun motionEnabled(context: Context): Boolean = try {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    } catch (_: Exception) { true }

    /** Shared focus treatment. translationZ only — focus NEVER
     *  reorders views (Phase 8 law). */
    fun View.focusLift(scale: Float = FOCUS_SCALE) {
        setOnFocusChangeListener { view, focused ->
            val target = if (focused) scale else 1f
            if (motionEnabled(view.context)) {
                view.animate().scaleX(target).scaleY(target)
                    .setDuration(MOTION_FOCUS_MS)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .start()
            } else { view.scaleX = target; view.scaleY = target }
            view.translationZ = if (focused) view.context.dp(6).toFloat() else 0f
            view.alpha = if (view.isEnabled) 1f else 0.45f
        }
    }

    /** Page/content enter: short fade+rise, reduced-motion safe. */
    fun View.enter() {
        if (!motionEnabled(context)) { alpha = 1f; translationY = 0f; return }
        alpha = 0f; translationY = context.dp(10).toFloat()
        animate().alpha(1f).translationY(0f).setDuration(MOTION_PAGE_MS)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    /** Pill status chip: dot + label, one component everywhere. */
    fun chip(context: Context, label: String, toneRes: Int): LinearLayout =
        LinearLayout(context).apply { noClip()
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.chip)
            setPadding(context.dp(SPACE_M), context.dp(SPACE_XS),
                context.dp(SPACE_M), context.dp(SPACE_XS))
            addView(dot(context, context.brand(toneRes)))
            addView(TextView(context).apply {
                text = label; textSize = TYPE_CAPTION_SP
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(context.brand(R.color.ink))
            })
        }

    /** Designed empty/loading/error state: title, plain help, optional
     *  recovery action. Never a blank screen or dead end. */
    fun stateCard(context: Context, title: String, help: String,
                  actionLabel: String? = null, onAction: (() -> Unit)? = null): LinearLayout =
        card(context).apply {
            addView(TextView(context).apply {
                text = title; textSize = TYPE_SECTION_SP
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(context.brand(R.color.ink)); accessibilityHeadingCompat()
            })
            addView(bodyText(context).apply {
                text = help; setTextColor(context.brand(R.color.ink_dim))
                setPadding(0, context.dp(SPACE_XS), 0, 0)
            })
            if (actionLabel != null && onAction != null) {
                addView(primaryButton(context, actionLabel).apply {
                    setOnClickListener { onAction() }
                })
            }
        }

    /** Label + value + chevron row for consolidated settings. */
    fun choiceRow(context: Context, label: String, value: String,
                  onClick: () -> Unit): Button =
        secondaryButton(context, "$label   ·   $value   ›").apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            contentDescription = "$label, currently $value. Activate to change."
            setOnClickListener { onClick() }
        }

    /** Clip [view] (background, ripple, elevation shadow) to the exact
     *  rounded rect its drawable draws. Without this the elevation
     *  shadow and ripple use the square view bounds. */
    fun View.roundedClip(radiusDp: Int) {
        val radius = context.dp(radiusDp).toFloat()
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }
        clipToOutline = true
    }

    /** Circular mask (avatar, DESIGN.md v2): oval outline, no visible
     *  rectangular box. Ring/glow is a sibling/background drawable so
     *  clipToOutline never cuts it. */
    fun View.circularClip() {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val d = minOf(view.width, view.height)
                val x = (view.width - d) / 2; val y = (view.height - d) / 2
                outline.setOval(x, y, x + d, y + d)
            }
        }
        clipToOutline = true
    }

    /** State ring drawable: transparent fill, colored stroke. */
    fun ringDrawable(context: Context, colorRes: Int, strokeDp: Int = 4): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0x00000000)
            setStroke(context.dp(strokeDp), context.brand(colorRes))
        }

    /** Focus scale must never be clipped by an ancestor: every
     *  container we build opts out of child/padding clipping. */
    fun ViewGroup.noClip() {
        clipChildren = false
        clipToPadding = false
    }

    fun card(context: Context): LinearLayout {
        return LinearLayout(context).apply { noClip()
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.card)
            val pad = context.dp(16)
            setPadding(pad, context.dp(12), pad, context.dp(12))
        }
    }

    /** Two-tone brand title: [a] in ink, [b] in accent. */
    fun twoToneTitle(context: Context, a: String, b: String, sizeSp: Float): TextView {
        val title = SpannableString(if (b.isEmpty()) a else "$a $b")
        title.setSpan(
            ForegroundColorSpan(context.brand(R.color.ink)),
            0, a.length, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        title.setSpan(
            ForegroundColorSpan(context.brand(R.color.accent)),
            minOf(a.length + 1, title.length), title.length, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        return TextView(context).apply {
            text = title
            textSize = if (context.resources.configuration.screenWidthDp >= 840) sizeSp * 0.82f else sizeSp
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }

    fun sectionTitle(context: Context, text: String): TextView {
        return TextView(context).apply {
            this.text = text
            textSize = TYPE_SECTION_SP
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(context.brand(R.color.ink))
            setPadding(0, context.dp(SPACE_L), 0, context.dp(SPACE_S))
            accessibilityHeadingCompat()
        }
    }

    private fun buttonBase(context: Context, text: String, primary: Boolean): Button {
        return Button(context).apply {
            this.text = text
            textSize = TYPE_BUTTON_SP
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isAllCaps = false
            minHeight = context.dp(BUTTON_MIN_HEIGHT_DP)
            minimumWidth = 0
            val padH = context.dp(14)
            setPadding(padH, 0, padH, 0)
            setBackgroundResource(
                if (primary) R.drawable.btn_primary else R.drawable.btn_secondary,
            )
            setTextColor(
                context.brand(if (primary) R.color.accent_ink else R.color.ink),
            )
            // Default Button stateListAnimator animates elevation with a
            // square outline; our focus listener owns scale+elevation.
            stateListAnimator = null
            roundedClip(BUTTON_RADIUS_DP)
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(8) }
            focusLift() // translationZ only; focus never reorders (Phase 8)
        }
    }

    fun primaryButton(context: Context, text: String): Button =
        buttonBase(context, text, true)

    fun secondaryButton(context: Context, text: String): Button =
        buttonBase(context, text, false)

    fun View.accessibilityHeadingCompat() {
        if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    fun field(context: Context, label: String, multiline: Boolean = false): EditText = EditText(context).apply {
        contentDescription = label
        hint = label
        textSize = TYPE_BUTTON_SP
        setTextColor(context.brand(R.color.ink))
        setHintTextColor(context.brand(R.color.ink_dim))
        setBackgroundResource(R.drawable.btn_secondary)
        stateListAnimator = null
        roundedClip(BUTTON_RADIUS_DP)
        minHeight = context.dp(BUTTON_MIN_HEIGHT_DP)
        setPadding(context.dp(SPACE_M), context.dp(10), context.dp(SPACE_M), context.dp(10))
        isSingleLine = !multiline
        if (multiline) { minLines = 2; maxLines = 5; gravity = Gravity.TOP }
        focusLift(1.02f)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(8) }
    }

    /** Narrow windows and enlarged text stack actions instead of clipping labels. */
    fun actions(context: Context, vararg buttons: Button): LinearLayout = LinearLayout(context).apply { noClip()
        val largest = buttons.maxOfOrNull { it.paint.measureText(it.text.toString()) + context.dp(32) } ?: 0f
        val needed = largest * buttons.size + context.dp(12 * (buttons.size - 1))
        val horizontal = needed <= context.dp(context.resources.configuration.screenWidthDp - 80) &&
            context.resources.configuration.fontScale <= 1.2f
        orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        buttons.forEachIndexed { index, button ->
            button.layoutParams = LinearLayout.LayoutParams(if (horizontal) 0 else -1, -2, if (horizontal) 1f else 0f).apply {
                topMargin = context.dp(8)
                if (horizontal && index > 0) marginStart = context.dp(ROW_GAP_DP)
            }
            addView(button)
        }
        // Explicit left/right chain: dpad traversal must be
        // deterministic, never left to geometric focus search over
        // scaled views (Phase 8). Ids required for nextFocus*.
        if (horizontal) buttons.forEachIndexed { index, button ->
            if (button.id == View.NO_ID) button.id = View.generateViewId()
            if (index > 0) button.nextFocusLeftId = buttons[index - 1].id
            if (index < buttons.size - 1) button.nextFocusRightId = buttons[index + 1].id
        }
    }

    /** Small status dot (8dp circle) tinted to [color]. */
    fun dot(context: Context, color: Int): View {
        val size = context.dp(9)
        return View(context).apply {
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginEnd = context.dp(10)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
        }
    }

    /** One `label … value` row. Returns the row and the value view so
     *  callers can update the value after async work. Null [tone] hides
     *  the dot (plain info rows shouldn't strobe). */
    fun statusRow(
        context: Context,
        label: String,
        value: String,
        tone: Int? = null,
    ): Pair<LinearLayout, TextView> {
        lateinit var valueView: TextView
        val row = LinearLayout(context).apply { noClip()
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(5), 0, context.dp(5))
            if (tone != null) addView(dot(context, tone))
            addView(
                TextView(context).apply {
                    text = label
                    textSize = TYPE_CAPTION_SP
                    setTextColor(context.brand(R.color.ink_dim))
                    layoutParams = LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                    )
                },
            )
            valueView = TextView(context).apply {
                text = value
                textSize = TYPE_CAPTION_SP
                typeface = Typeface.MONOSPACE
                setTextColor(context.brand(R.color.ink))
                gravity = Gravity.END
            }
            addView(valueView)
        }
        return row to valueView
    }

    fun monoBlock(context: Context): TextView {
        return TextView(context).apply {
            typeface = Typeface.MONOSPACE
            textSize = TYPE_CAPTION_SP
            setTextColor(context.brand(R.color.ink))
            setLineSpacing(context.dp(3).toFloat(), 1f)
        }
    }

    fun bodyText(context: Context, sizeSp: Float = 15f): TextView {
        return TextView(context).apply {
            textSize = if (context.resources.configuration.screenWidthDp >= 840) sizeSp * 0.85f else sizeSp
            setTextColor(context.brand(R.color.ink))
            setLineSpacing(context.dp(4).toFloat(), 1f)
        }
    }

    /**
     * Screen frame: a scrollable, edge-safe column capped at 620dp and
     * centered — full-bleed on phones, a composed column on a 1080p TV.
     * Returns the ScrollView (for setContentView) and the content column.
     */
    fun screenFrame(context: Context): Pair<android.widget.ScrollView, LinearLayout> {
        val content = LinearLayout(context).apply { noClip()
            orientation = LinearLayout.VERTICAL
            noClip()
            // 920dp sounds narrow until a 320dpi TV turns it into 1840px.
            // 620dp ≈ 1240px on TV, full-bleed on phones either way.
            val maxW = context.dp(560)
            val screenW = context.dp(context.resources.configuration.screenWidthDp)
            val w = Math.min(screenW - context.dp(40), maxW)
            layoutParams = LinearLayout.LayoutParams(
                w, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { gravity = Gravity.CENTER_HORIZONTAL }
            setPadding(context.dp(8), context.dp(20), context.dp(8), context.dp(20))
        }
        val center = LinearLayout(context).apply { noClip()
            orientation = LinearLayout.VERTICAL
            noClip()
            gravity = Gravity.CENTER_HORIZONTAL
            // Android 15 edge-to-edge draws under the status bar; consume
            // the inset as padding on every API level instead.
            fitsSystemWindows = true
            addView(content)
        }
        val scroll = android.widget.ScrollView(context).apply {
            noClip()
            setBackgroundResource(R.drawable.bg_halo)
            addView(center)
        }
        // Short screens (pair) sit centered instead of hugging the top;
        // tall screens that scroll keep their top anchor untouched.
        scroll.viewTreeObserver.addOnGlobalLayoutListener(
            object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    scroll.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    val spare = scroll.height - center.height
                    if (spare > 0) {
                        val pad = spare / 2
                        center.setPadding(0, pad, 0, pad)
                    }
                }
            },
        )
        return scroll to content
    }

    /**
     * Open a system settings deep link that may not exist on a TV OEM
     * build (battery-exemption list, overlay page, ...). Never a silent
     * dead button: specific page -> this app's details page -> plain
     * toast saying the TV doesn't offer that page. Returns true when a
     * settings page actually opened.
     */
    fun openSettings(activity: android.app.Activity, intent: android.content.Intent): Boolean {
        val pm = activity.packageManager
        fun tryStart(candidate: android.content.Intent): Boolean {
            return try {
                if (candidate.resolveActivity(pm) == null) return false
                activity.startActivity(
                    candidate.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                true
            } catch (_: Exception) {
                false
            }
        }
        if (tryStart(intent)) return true
        val details = android.content.Intent(
            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            android.net.Uri.parse("package:" + activity.packageName),
        )
        if (tryStart(details)) {
            android.widget.Toast.makeText(
                activity, R.string.settings_page_missing_fallback,
                android.widget.Toast.LENGTH_LONG,
            ).show()
            return true
        }
        android.widget.Toast.makeText(
            activity, R.string.settings_page_missing,
            android.widget.Toast.LENGTH_LONG,
        ).show()
        return false
    }

    /** App `versionName (versionCode)` for footers. Never throws. */
    fun appVersion(context: Context): String {
        return try {
            @Suppress("DEPRECATION")
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (${info.versionCode})"
        } catch (_: Exception) {
            "?"
        }
    }
}
