package com.andrerinas.openheadunit.utils

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.provider.Settings as SystemSettings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.annotation.ColorRes
import androidx.annotation.IdRes
import androidx.core.content.ContextCompat
import androidx.core.view.doOnNextLayout
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.connection.ConnectionStage
import com.andrerinas.openheadunit.main.BarFitPolicy
import com.andrerinas.openheadunit.main.HomeColorPolicy
import com.andrerinas.openheadunit.main.HomePrimaryPolicy.Connection
import com.andrerinas.openheadunit.main.HomePrimaryPolicy.Decision
import com.andrerinas.openheadunit.main.HomePrimaryPolicy.Status
import com.andrerinas.openheadunit.main.HomePrimaryPolicy.TileState
import com.andrerinas.openheadunit.main.HomeSurfaceOpacityPolicy
import com.andrerinas.openheadunit.main.HomeThemePolicy.Mode
import com.andrerinas.openheadunit.main.HomeWifiStatusPolicy
import com.andrerinas.openheadunit.view.WordFitTextView

/** Paints the home screen. What it shows is decided by [com.andrerinas.openheadunit.main.HomePrimaryPolicy]. */
object HomeUiHelper {

    private const val RIPPLE_COLOR = 0x33000000
    private const val RIPPLE_COLOR_ON_DARK = 0x33FFFFFF
    private const val RIPPLE_COLOR_EXTREME = 0x1FFFFFFF
    private const val ACCENT_WASH_ALPHA = 0x29
    private const val FOCUS_RING_DP = 3
    /** A bar tile widens for its label up to this many times its own width, then the label ends in "...". */
    private const val MAX_TILE_WIDENING = 2
    private const val PROGRESS_TRACK_ALPHA = 0x40
    /** One pass of the light across the bar, then a rest while it waits past the end. */
    private const val SHINE_SWEEP_MS = 1_600L
    /** How far past the end the light travels, as a share of a pass: the rest between sweeps. */
    private const val SHINE_REST = 0.35f
    private const val SHINE_ALPHA_ON_DAY = 0xA6
    private const val SHINE_ALPHA_AT_NIGHT = 0x8C
    private const val TILE_SHINE_ALPHA = 0x59
    /** The band's width as a share of the tile it crosses. */
    private const val TILE_SHINE_BAND = 0.7f
    private const val EXTREME_APP_ICON_ALPHA = 0.75f
    private const val EXTREME_CUSTOM_COLOR_DIM = 0.8f
    // Where black text starts to contrast better than white: (L + 0.05) / 0.05 = 1.05 / (L + 0.05).
    private const val DARK_TEXT_LUMINANCE = 0.179
    private const val NEAR_BLACK = 0xFF14100C.toInt()
    /** Shown in place of the speed while the GPS has nothing current to say. */
    private const val UNKNOWN_SPEED = "--"
    private const val DUAL_HORIZONTAL_MIN_WIDTH_DP = 600

    /** The rows a right-hand drive car reads from the other end. Vertical ones are left alone. */
    private val mirroredRows = listOf(
        R.id.main_buttons_container,
        R.id.home_driver_bar,
        R.id.home_favorites,
        R.id.home_primary_header,
        R.id.home_primary_actions
    )

    val favoriteSlotIds = listOf(
        R.id.favorite_slot_1, R.id.favorite_slot_2, R.id.favorite_slot_3, R.id.favorite_slot_4
    )

    private val scaledTiles = listOf(
        R.id.android_auto_button, R.id.carplay_button, R.id.self_mode_button, R.id.settings_button, R.id.exit_button,
        R.id.sidebar_apps_button,
        // The scroll view keeps the tiles' width, so it scales with them.
        R.id.home_bar_scroll
    )

    /**
     * What [fitDriverBar] shrinks: every tile in the bar, Exit included. Exit has its label under
     * the icon like the others, so it stays readable at the smallest scale too.
     */
    private val fittedTiles = listOf(
        R.id.android_auto_button, R.id.carplay_button, R.id.self_mode_button, R.id.settings_button, R.id.exit_button,
        R.id.sidebar_apps_button,
        R.id.home_bar_scroll
    )

    fun chosenConnections(settings: Settings): Set<Connection> {
        val result = linkedSetOf<Connection>()
        if (settings.showsAndroidAuto() && (settings.showsUsb() || settings.showsWifi())) {
            result += Connection.ANDROID_AUTO
        }
        if (settings.showsCarPlay()) {
            result += Connection.CARPLAY
        }
        if (settings.showsAndroidAuto() && settings.showsSelf()) {
            result += Connection.SELF
        }
        return result
    }

    fun lastConnection(settings: Settings): Connection? = when (settings.lastConnectionType) {
        Settings.CONNECTION_TYPE_USB,
        Settings.CONNECTION_TYPE_WIFI,
        Settings.CONNECTION_TYPE_NEARBY -> Connection.ANDROID_AUTO
        Settings.CONNECTION_TYPE_CARPLAY -> Connection.CARPLAY
        else -> null
    }

    private fun tileId(connection: Connection): Int = when (connection) {
        Connection.ANDROID_AUTO -> R.id.android_auto_button
        Connection.CARPLAY -> R.id.carplay_button
        Connection.SELF -> R.id.self_mode_button
    }

    /**
     * Puts the bar and the start of every row on the driver's side, and aligns the main button with
     * it. LEFT and RIGHT on purpose: the driver's side is physical, not a reading direction.
     */
    @SuppressLint("RtlHardcoded")
    fun applyDriverSide(rootView: View, rightHandDrive: Boolean) {
        mirroredRows.mapNotNull { rootView.findViewById<LinearLayout>(it) }
            .filter { it.orientation == LinearLayout.HORIZONTAL }
            .forEach { placeChildren(it, reversed = rightHandDrive) }

        val side = if (rightHandDrive) Gravity.RIGHT else Gravity.LEFT
        rootView.findViewById<LinearLayout>(R.id.home_primary_content)?.gravity = side
        listOf(R.id.home_primary_kicker, R.id.home_primary_title, R.id.home_primary_subtitle).forEach {
            rootView.findViewById<TextView>(it)?.gravity = side
        }
        // The date and the speed read inwards, so they line up with the edge they sit against, and
        // they sit at the far end of the card, which is the other side from the driver.
        val farSide = if (rightHandDrive) Gravity.LEFT else Gravity.RIGHT
        val info = rootView.findViewById<View>(R.id.home_info)
        (info?.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
            params.gravity = Gravity.TOP or farSide
            info.layoutParams = params
        }
        rootView.findViewById<LinearLayout>(R.id.home_info)?.gravity = farSide
        // The widget row keeps the order the driver placed, so it starts from their side by
        // gravity rather than by reversing what they chose.
        rootView.findViewById<LinearLayout>(R.id.home_widgets_row)?.gravity = side or Gravity.CENTER_VERTICAL
    }

    // The XML order is the left-hand drive one, kept on the row so applying twice is harmless.
    private fun placeChildren(row: LinearLayout, reversed: Boolean) {
        @Suppress("UNCHECKED_CAST")
        val xmlOrder = row.getTag(R.id.home_xml_order) as? List<View>
            ?: (0 until row.childCount).map { row.getChildAt(it) }.also { row.setTag(R.id.home_xml_order, it) }
        row.removeAllViews()
        // A for loop, not forEach: lint reads that one as Iterable.forEach, which is API 24.
        for (child in if (reversed) xmlOrder.asReversed() else xmlOrder) row.addView(child)
    }

    /**
     * The colors of one look. Day and dark come from the same resources (values and values-night);
     * extreme dark is a theme, not a resource qualifier, so it has its own set.
     */
    class Palette(
        val mode: Mode,
        @ColorInt val panel: Int,
        @ColorInt val panelStroke: Int,
        @ColorInt val tile: Int,
        @ColorInt val tilePressed: Int,
        @ColorInt val tileStroke: Int,
        @ColorInt val slotStroke: Int,
        @ColorInt val text: Int,
        @ColorInt val textMuted: Int,
        @ColorInt val appsTile: Int,
        @ColorInt val appsTilePressed: Int,
        @ColorInt val appsIcon: Int,
        @ColorInt val androidAuto: Int,
        @ColorInt val self: Int,
        @ColorInt val carplay: Int,
        @ColorInt val warning: Int,
        @ColorInt val monochrome: Int,
        @ColorInt val countdownRing: Int,
        val surfaceOpacityPercent: Int = HomeSurfaceOpacityPolicy.DEFAULT
    ) {
        val isDark: Boolean get() = mode != Mode.DAY

        /** A button fill or border made as see-through as the panels; text and icons stay opaque. */
        fun fill(@ColorInt color: Int): Int = HomeSurfaceOpacityPolicy.apply(color, surfaceOpacityPercent)

        /** The fill a press or a focus shows below Android 5, where there is no ripple. */
        fun pressedFill(@ColorInt color: Int): Int = HomeSurfaceOpacityPolicy.pressed(color, surfaceOpacityPercent)
        val ripple: Int get() = when (mode) {
            Mode.DAY, Mode.DARK -> RIPPLE_COLOR_ON_DARK
            Mode.EXTREME_DARK -> RIPPLE_COLOR_EXTREME
        }
    }

    /** @param surfaceOpacityPercent applied to the fills only, see [HomeSurfaceOpacityPolicy]. */
    fun palette(context: Context, mode: Mode, surfaceOpacityPercent: Int = HomeSurfaceOpacityPolicy.DEFAULT): Palette {
        val extreme = mode == Mode.EXTREME_DARK
        fun color(@ColorRes normal: Int, @ColorRes extremeDark: Int) =
            ContextCompat.getColor(context, if (extreme) extremeDark else normal)
        fun surface(@ColorRes normal: Int, @ColorRes extremeDark: Int) =
            HomeSurfaceOpacityPolicy.apply(color(normal, extremeDark), surfaceOpacityPercent)
        return Palette(
            mode = mode,
            panel = surface(R.color.home_panel, R.color.home_extreme_panel),
            panelStroke = surface(R.color.home_panel_stroke, R.color.home_extreme_panel_stroke),
            tile = surface(R.color.home_tile, R.color.home_extreme_tile),
            tilePressed = HomeSurfaceOpacityPolicy.pressed(
                color(R.color.home_tile_pressed, R.color.home_extreme_tile_pressed), surfaceOpacityPercent
            ),
            tileStroke = surface(R.color.home_tile_stroke, R.color.home_extreme_tile_stroke),
            slotStroke = surface(R.color.home_slot_stroke, R.color.home_extreme_slot_stroke),
            text = color(R.color.home_text, R.color.home_extreme_text),
            textMuted = color(R.color.home_text_muted, R.color.home_extreme_text_muted),
            appsTile = surface(R.color.home_apps_tile, R.color.home_extreme_apps_tile),
            appsTilePressed = HomeSurfaceOpacityPolicy.pressed(
                color(R.color.home_apps_tile_pressed, R.color.home_extreme_apps_tile_pressed), surfaceOpacityPercent
            ),
            appsIcon = color(R.color.home_apps_icon, R.color.home_extreme_apps_icon),
            androidAuto = color(R.color.home_android_auto, R.color.home_extreme_android_auto),
            self = color(R.color.home_self, R.color.home_extreme_self),
            carplay = color(R.color.home_carplay, R.color.home_extreme_carplay),
            warning = color(R.color.home_usb, R.color.home_extreme_usb),
            monochrome = color(R.color.home_monochrome, R.color.home_extreme_monochrome),
            countdownRing = color(R.color.home_countdown_ring, R.color.home_extreme_countdown_ring),
            surfaceOpacityPercent = surfaceOpacityPercent
        )
    }

    /** Paints what does not change with the connection state: the bar panel, Exit, All and the countdown ring. */
    fun applyTheme(context: Context, rootView: View, palette: Palette) {
        val resources = context.resources
        val panelRadius = resources.getDimension(R.dimen.home_panel_radius)
        val strokePx = dp(context, 1)
        rootView.findViewById<View>(R.id.home_driver_bar)?.background =
            shape(palette.panel, panelRadius, palette.panelStroke, strokePx)
        rootView.findViewById<ViewGroup>(R.id.exit_button)?.let {
            paintTile(it, tileBackground(context, palette), palette.textMuted, palette.textMuted)
        }
        rootView.findViewById<ViewGroup>(R.id.sidebar_apps_button)?.let {
            paintTile(it, tileBackground(context, palette), palette.text, palette.text)
        }
        rootView.findViewById<ViewGroup>(R.id.apps_button)?.let {
            val radius = resources.getDimension(R.dimen.home_tile_radius)
            val background = pressable(
                palette.ripple,
                { shape(palette.appsTile, radius, palette.tileStroke, strokePx) },
                { shape(palette.appsTilePressed, radius, palette.tileStroke, strokePx) }
            )
            paintTile(it, background, palette.appsIcon, palette.text)
        }
        rootView.findViewById<TextView>(R.id.home_countdown)?.apply {
            setTextColor(palette.text)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                // Before Android 5 a GradientDrawable with no fill paints it black.
                setColor(Color.TRANSPARENT)
                setStroke(dp(context, 6), palette.countdownRing)
            }
        }
        favoriteSlotIds.mapNotNull { rootView.findViewById<ViewGroup>(it) }.forEach {
            paintFavoriteSlot(context, it, it.getTag(R.id.home_favorite_filled) == true, palette)
        }
    }

    /** A filled slot is a tile with the app's own icon; a free one is a dashed outline with a "+". */
    fun paintFavoriteSlot(context: Context, slot: ViewGroup, filled: Boolean, palette: Palette) {
        paintSlot(context, slot, R.id.favorite_icon, R.id.favorite_label, filled, palette)
    }

    /** The "+" that adds a widget: the dashes an empty favorite slot already uses. */
    fun paintWidgetAddTile(context: Context, tile: ViewGroup, palette: Palette) {
        paintSlot(context, tile, R.id.widget_add_icon, R.id.widget_add_label, filled = false, palette)
    }

    /**
     * A widget sits on the same tile surface as everything around it, so the row reads as one.
     * It takes focus too, so a D-pad reaches the long press that removes it.
     */
    fun paintWidgetSlot(context: Context, slot: View, palette: Palette) {
        val radius = context.resources.getDimension(R.dimen.home_tile_radius)
        slot.background = shape(palette.tile, radius, palette.tileStroke, dp(context, 1))
        slot.isFocusable = true
        (slot as? FrameLayout)?.let { applyFocusRing(context, it, radius, palette) }
    }

    /**
     * The ring a D-pad or a rotary knob shows around a focused card or widget, and nothing
     * otherwise. A FrameLayout's foreground, so it works from API 16 and leaves the background,
     * which carries the colors, alone.
     */
    @SuppressLint("NewApi")
    private fun applyFocusRing(context: Context, frame: FrameLayout, radiusPx: Float, palette: Palette) {
        frame.foreground = StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_focused),
                shape(Color.TRANSPARENT, radiusPx, palette.text, dp(context, FOCUS_RING_DP))
            )
            addState(intArrayOf(), rounded(Color.TRANSPARENT, radiusPx))
        }
    }

    private fun paintSlot(
        context: Context,
        slot: ViewGroup,
        @IdRes iconId: Int,
        @IdRes labelId: Int,
        filled: Boolean,
        palette: Palette
    ) {
        slot.setTag(R.id.home_favorite_filled, filled)
        val icon = slot.findViewById<ImageView>(iconId)
        val label = slot.findViewById<TextView>(labelId)
        if (filled) {
            slot.background = tileBackground(context, palette)
            icon?.clearColorFilter()
            // App icons keep their colors; extreme dark only turns them down.
            icon?.alpha = if (palette.mode == Mode.EXTREME_DARK) EXTREME_APP_ICON_ALPHA else 1f
            label?.setTextColor(palette.text)
        } else {
            val radius = context.resources.getDimension(R.dimen.home_tile_radius)
            val dash = dp(context, 8).toFloat()
            val gap = dp(context, 6).toFloat()
            slot.background = pressable(
                palette.ripple,
                { shape(palette.panel, radius, palette.slotStroke, dp(context, 2), dash, gap) },
                { shape(palette.tilePressed, radius, palette.slotStroke, dp(context, 2), dash, gap) }
            )
            icon?.setColorFilter(palette.textMuted, PorterDuff.Mode.SRC_IN)
            icon?.alpha = 1f
            label?.setTextColor(palette.textMuted)
        }
    }

    /**
     * [tiles] says which platform is running or on its way. That tile wears the platform's
     * color and says so in place of its name, which the icon still gives.
     */
    fun applyBar(
        context: Context,
        rootView: View,
        settings: Settings,
        barConnections: List<Connection>,
        palette: Palette,
        tiles: Map<Connection, TileState> = emptyMap()
    ) {
        Connection.values().forEach { connection ->
            val tile = rootView.findViewById<ViewGroup>(tileId(connection)) ?: return@forEach
            tile.visibility = if (connection in barConnections) View.VISIBLE else View.GONE
            val label = (0 until tile.childCount).map { tile.getChildAt(it) }.filterIsInstance<TextView>().firstOrNull()
            // The name from the XML, kept so a tile that stops connecting gets it back.
            val name = (label?.getTag(R.id.home_tile_name) as? CharSequence)
                ?: label?.text?.also { label.setTag(R.id.home_tile_name, it) }
            val state = tiles[connection] ?: TileState.IDLE
            val status = when (state) {
                TileState.ACTIVE -> context.getString(R.string.connected)
                TileState.CONNECTING -> context.getString(R.string.stage_connecting)
                TileState.IDLE -> null
            }
            label?.text = status ?: name
            tile.contentDescription = if (status != null && name != null) "$name, $status" else null
            val radius = context.resources.getDimension(R.dimen.home_tile_radius)
            val color = connectionColor(settings, connection, palette)
            when (state) {
                TileState.ACTIVE -> {
                    val onColor = readableOn(color)
                    paintTile(tile, pressable(color, radius, palette), onColor, onColor)
                }
                TileState.CONNECTING -> {
                    val strokePx = dp(context, 2)
                    val frame = pressable(
                        palette.ripple,
                        { shape(palette.tile, radius, palette.fill(color), strokePx) },
                        { shape(palette.tilePressed, radius, palette.fill(color), strokePx) }
                    )
                    // The same light as the progress bar, across the whole tile, icon and label included.
                    val shine = startTileShine(tile, withAlpha(color, TILE_SHINE_ALPHA), radius)
                    paintTile(tile, if (shine != null) LayerDrawable(arrayOf(frame, shine)) else frame, palette.text, palette.text)
                }
                TileState.IDLE -> paintTile(tile, tileBackground(context, palette), palette.text, palette.text)
            }
            if (state != TileState.CONNECTING) stopTileShine(tile)
        }

        // Color on the bar means a connection, so Settings stays neutral.
        val settingsTile = rootView.findViewById<ViewGroup>(R.id.settings_button) ?: return
        paintTile(settingsTile, tileBackground(context, palette), palette.text, palette.text)
    }

    private fun tileBackground(context: Context, palette: Palette): Drawable {
        val radius = context.resources.getDimension(R.dimen.home_tile_radius)
        val strokePx = dp(context, 1)
        return pressable(
            palette.ripple,
            { shape(palette.tile, radius, palette.tileStroke, strokePx) },
            { shape(palette.tilePressed, radius, palette.tileStroke, strokePx) }
        )
    }

    private fun paintTile(tile: ViewGroup, background: Drawable, @ColorInt iconColor: Int, @ColorInt textColor: Int) {
        tile.background = background
        for (i in 0 until tile.childCount) {
            when (val child = tile.getChildAt(i)) {
                is ImageView -> child.setColorFilter(iconColor, PorterDuff.Mode.SRC_IN)
                is TextView -> child.setTextColor(textColor)
            }
        }
    }

    /** Scales the bar tiles and the favorites row by the user's home button scale. */
    fun applyButtonScale(rootView: View, scalePercent: Int) {
        val validScale = if (scalePercent in 60..120) scalePercent else 100
        val factor = validScale / 100.0f
        (scaledTiles + R.id.home_favorites).mapNotNull { rootView.findViewById<View>(it) }.forEach { scale(it, factor) }
        val contentFactor = minOf(factor, 1f)
        (rootView.findViewById<View>(R.id.home_favorites) as? ViewGroup)?.let { row ->
            (0 until row.childCount).mapNotNull { row.getChildAt(it) as? ViewGroup }.forEach { scaleTileContent(it, contentFactor) }
        }
        // This overwrites the fit, so [fitDriverBar] has to run again on top of it.
        rootView.setTag(R.id.home_bar_fit, null)
    }

    /**
     * Shrinks the bar tiles when the screen is too short for them at their current size, which is
     * what keeps the pinned Exit tile on screen.
     */
    fun fitDriverBar(rootView: View, scalePercent: Int) {
        val bar = rootView.findViewById<LinearLayout>(R.id.home_driver_bar) ?: return
        if (bar.orientation != LinearLayout.VERTICAL) return
        val scroll = rootView.findViewById<View>(R.id.home_bar_scroll) ?: return
        val tiles = rootView.findViewById<ViewGroup>(R.id.home_bar_tiles) ?: return

        val visible = (0 until tiles.childCount).map { tiles.getChildAt(it) }
            .filter { it.visibility == View.VISIBLE }
        val gapPx = rootView.resources.getDimensionPixelSize(R.dimen.home_gap)
        val exit = rootView.findViewById<View>(R.id.exit_button)?.takeIf { it.visibility == View.VISIBLE }
            ?: rootView.findViewById<View>(R.id.sidebar_apps_button)?.takeIf { it.visibility == View.VISIBLE }
        val available = scroll.height - tiles.paddingTop - tiles.paddingBottom +
            (exit?.let { it.height + gapPx } ?: 0)
        val fixedPx = gapPx * (visible.size - 1) + (if (exit != null) gapPx else 0)
        val basePx = visible.sumOf { baseHeight(it) } + (exit?.let { baseHeight(it) } ?: 0)
        val tileScale = BarFitPolicy.tileScale(available, basePx, fixedPx, scalePercent)

        if (rootView.getTag(R.id.home_bar_fit) == tileScale) return
        rootView.setTag(R.id.home_bar_fit, tileScale)
        fittedTiles.mapNotNull { rootView.findViewById<View>(it) }.forEach { view ->
            scale(view, tileScale)
            (view as? ViewGroup)?.let { scaleTileContent(it, tileScale) }
        }
        widenForWholeWords(rootView, visible + listOfNotNull(exit))
    }

    private fun widenForWholeWords(rootView: View, visible: List<View>) {
        val scroll = rootView.findViewById<View>(R.id.home_bar_scroll) ?: return
        val tilePx = scroll.layoutParams?.width ?: return
        if (tilePx <= 0) return
        val context = rootView.context
        val states = listOf(context.getString(R.string.connected), context.getString(R.string.stage_connecting))
        val maxPx = tilePx * MAX_TILE_WIDENING
        val width = visible.maxOfOrNull { tile ->
            val label = (tile as? ViewGroup)?.let { group ->
                (0 until group.childCount).map { group.getChildAt(it) }.filterIsInstance<WordFitTextView>().firstOrNull()
            } ?: return@maxOfOrNull tilePx
            val name = label.getTag(R.id.home_tile_name) as? CharSequence ?: label.text
            val connection = tile.id != R.id.settings_button && tile.id != R.id.exit_button && tile.id != R.id.sidebar_apps_button
            val texts = if (connection) listOf(name) + states else listOf(name)
            label.tileWidthForWholeWords(texts, tilePx, maxPx)
        } ?: tilePx
        if (width <= tilePx) return
        AppLog.i("HomeUiHelper: widening the bar's tiles from ${tilePx}px to ${width}px so their labels keep whole words")
        fittedTiles.mapNotNull { rootView.findViewById<View>(it) }.forEach { setWidth(it, width) }
    }

    private fun setWidth(view: View, width: Int) {
        val params = view.layoutParams ?: return
        if (params.width == width) return
        params.width = width
        view.layoutParams = params
    }

    /** The icon and the label shrink with their tile, so a shrunk tile still spells its name. */
    private fun scaleTileContent(tile: ViewGroup, factor: Float) {
        for (i in 0 until tile.childCount) {
            when (val child = tile.getChildAt(i)) {
                is ImageView -> scale(child, factor)
                is TextView -> {
                    val base = child.getTag(R.id.home_base_text_size) as? Float
                        ?: ((child as? WordFitTextView)?.layoutTextSize ?: child.textSize)
                            .also { child.setTag(R.id.home_base_text_size, it) }
                    child.setTextSize(TypedValue.COMPLEX_UNIT_PX, base * factor)
                }
            }
        }
    }

    private fun baseHeight(view: View): Int = baseSize(view)[1].coerceAtLeast(0)

    private fun baseSize(view: View): IntArray =
        (view.getTag(R.id.home_base_size) as? IntArray) ?: run {
            val params = view.layoutParams
            intArrayOf(params?.width ?: 0, params?.height ?: 0).also { view.setTag(R.id.home_base_size, it) }
        }

    private fun scale(view: View, factor: Float) {
        val params = view.layoutParams ?: return
        val base = baseSize(view)
        if (base[0] > 0) params.width = (base[0] * factor).toInt()
        if (base[1] > 0) params.height = (base[1] * factor).toInt()
        view.layoutParams = params
    }

    fun applyPrimaryCard(
        context: Context,
        rootView: View,
        settings: Settings,
        decision: Decision,
        phoneName: String?,
        secondsLeft: Int,
        palette: Palette,
        /** The WiFi Direct group, shown under the step while a connection comes up. */
        networkLine: String? = null,
        /** Active or connecting peer name (e.g. "OnePlus 12R" or "iPhone"). */
        deviceName: String? = phoneName,
        /** Active session transport hint (e.g. "Over USB" or "Wireless") when known. */
        activeTransportHint: String? = null,
    ) {
        val card = rootView.findViewById<View>(R.id.home_primary_card) ?: return
        (card as? FrameLayout)?.let {
            applyFocusRing(context, it, context.resources.getDimension(R.dimen.home_panel_radius), palette)
        }
        val reconnecting = decision.status == Status.RECONNECTING
        val connecting = decision.status == Status.CONNECTING
        val active = decision.status == Status.ACTIVE_SESSION
        val dualIdle = decision.showDualPlatformActions
        val stage = decision.stage

        val kicker = rootView.findViewById<TextView>(R.id.home_primary_kicker)
        val title = rootView.findViewById<TextView>(R.id.home_primary_title)
        val subtitle = rootView.findViewById<TextView>(R.id.home_primary_subtitle)
        val action = rootView.findViewById<TextView>(R.id.home_primary_action)
        val secondaryAction = rootView.findViewById<TextView>(R.id.home_primary_secondary_action)
        val cancel = rootView.findViewById<TextView>(R.id.home_primary_cancel)
        val actionsRow = rootView.findViewById<LinearLayout>(R.id.home_primary_actions)
        val icon = rootView.findViewById<ImageView>(R.id.home_primary_icon)

        val resolvedDeviceName = deviceName?.trim()?.takeIf { it.isNotEmpty() }
            ?: phoneName?.trim()?.takeIf { it.isNotEmpty() }
        val platformLabel = platformName(context, decision.primary)

        val kickerText: String
        val titleText: String
        val subtitleText: String?
        val primaryLabel: String?
        val primaryIcon: Int
        val secondaryLabel: String?
        val secondaryIcon: Int
        val showCancel: Boolean

        when {
            active -> {
                kickerText = context.getString(R.string.connected)
                titleText = resolvedDeviceName?.let {
                    context.getString(R.string.home_title_active_device_platform, it, platformLabel)
                } ?: platformLabel
                subtitleText = activeTransportHint ?: context.getString(R.string.home_subtitle_session_active)
                primaryLabel = context.getString(R.string.home_action_return)
                primaryIcon = iconRes(decision.primary)
                secondaryLabel = context.getString(R.string.home_action_disconnect)
                secondaryIcon = R.drawable.ic_close_white
                showCancel = false
            }
            connecting -> {
                kickerText = platformLabel
                titleText = resolvedDeviceName?.let {
                    context.getString(R.string.home_title_connecting_device_platform, it, platformLabel)
                } ?: context.getString(R.string.home_title_connecting_platform, platformLabel)
                subtitleText = stage?.let { context.getString(it.label) }
                    ?: if (decision.primary == Connection.CARPLAY) {
                        context.getString(R.string.home_subtitle_carplay_listening)
                    } else null
                primaryLabel = null
                primaryIcon = iconRes(decision.primary)
                secondaryLabel = null
                secondaryIcon = 0
                showCancel = true
            }
            reconnecting -> {
                kickerText = context.getString(R.string.home_kicker_last_connection)
                titleText = resolvedDeviceName?.let {
                    context.getString(R.string.home_title_connecting_device_platform, it, platformLabel)
                } ?: context.getString(R.string.home_title_reconnecting)
                subtitleText = platformLabel
                primaryLabel = context.getString(R.string.home_action_connect_now)
                primaryIcon = R.drawable.ic_link_white
                secondaryLabel = null
                secondaryIcon = 0
                showCancel = true
            }
            dualIdle -> {
                kickerText = context.getString(R.string.home_kicker_ready)
                titleText = if (decision.status == Status.PHONE_DETECTED) {
                    resolvedDeviceName?.let { context.getString(R.string.home_title_phone_detected, it) }
                        ?: context.getString(R.string.home_title_phone_detected_generic)
                } else {
                    context.getString(R.string.home_title_choose_platform)
                }
                subtitleText = when (decision.status) {
                    Status.SEARCHING -> context.getString(R.string.home_subtitle_searching)
                    else -> context.getString(R.string.home_subtitle_usb_or_wireless_ready)
                }
                primaryLabel = context.getString(R.string.home_action_connect_android_auto)
                primaryIcon = R.drawable.ic_launch_white
                secondaryLabel = context.getString(R.string.home_action_connect_carplay)
                secondaryIcon = R.drawable.ic_sym_carplay
                showCancel = decision.status == Status.SEARCHING
            }
            else -> {
                kickerText = platformLabel
                titleText = when {
                    decision.status == Status.SEARCHING -> context.getString(R.string.home_title_searching)
                    decision.status == Status.PHONE_DETECTED -> resolvedDeviceName?.let {
                        context.getString(R.string.home_title_phone_detected, it)
                    } ?: context.getString(R.string.home_title_phone_detected_generic)
                    decision.primary == Connection.CARPLAY -> context.getString(R.string.home_title_carplay_ready)
                    decision.primary == Connection.SELF -> context.getString(R.string.home_title_self_ready)
                    else -> context.getString(R.string.home_title_choose_platform)
                }
                subtitleText = when {
                    decision.status == Status.SEARCHING -> context.getString(R.string.home_subtitle_searching)
                    stage != null -> context.getString(stage.label)
                    decision.primary == Connection.CARPLAY && decision.status == Status.WAITING ->
                        context.getString(R.string.home_subtitle_carplay_listening)
                    decision.primary == Connection.SELF -> context.getString(R.string.home_subtitle_self)
                    else -> context.getString(R.string.home_subtitle_usb_or_wireless_ready)
                }
                primaryLabel = context.getString(actionRes(decision))
                primaryIcon = actionIconRes(decision)
                secondaryLabel = null
                secondaryIcon = 0
                showCancel = stage != null
            }
        }

        kicker?.text = kickerText
        title?.text = titleText
        subtitle?.apply {
            text = subtitleText.orEmpty()
            visibility = if (subtitleText.isNullOrEmpty()) View.GONE else View.VISIBLE
        }

        val contentWidth = contentWidthOf(rootView)
        fun formatButton(
            btn: TextView?,
            label: String?,
            iconResId: Int,
            fitTagId: Int,
            @ColorInt textColor: Int,
        ) {
            if (btn == null) return
            if (label == null) {
                btn.visibility = View.GONE
                return
            }
            btn.visibility = View.VISIBLE
            btn.contentDescription = label
            val iconFittedOff = btn.getTag(fitTagId) == contentWidth
            if (!iconFittedOff) btn.setTag(fitTagId, null)
            btn.setTextColor(textColor)
            btn.text = if (iconFittedOff || iconResId == 0) {
                label
            } else {
                withLeadingIcon(context, iconResId, label, textColor)
            }
        }

        layoutActionsRow(context, actionsRow, action, secondaryAction, hasTwoButtons = secondaryLabel != null)
        cancel?.visibility = if (showCancel) View.VISIBLE else View.GONE
        icon?.setImageResource(if (dualIdle) R.drawable.ic_directions_car else iconRes(decision.primary))

        rootView.findViewById<TextView>(R.id.home_countdown)?.apply {
            visibility = if (reconnecting) View.VISIBLE else View.GONE
            text = secondsLeft.toString()
        }
        val detail = rootView.findViewById<TextView>(R.id.home_primary_detail)
        detail?.text = networkLine
        detail?.visibility = if (stage != null && !networkLine.isNullOrEmpty()) View.VISIBLE else View.GONE
        val progress = rootView.findViewById<View>(R.id.home_primary_progress)
        progress?.visibility = if (connecting && stage != null) View.VISIBLE else View.GONE
        if (connecting && stage != null) {
            setProgress(rootView, stage.rank, ConnectionStage.STARTING_PROJECTION.rank)
            startProgressShine(rootView)
        } else {
            stopProgressShine(rootView)
        }

        val color = connectionColor(settings, decision.primary, palette)
        paintProgress(context, rootView, color, palette)
        val resources = context.resources
        val panelRadius = resources.getDimension(R.dimen.home_panel_radius)
        val tileRadius = resources.getDimension(R.dimen.home_tile_radius)
        val ctaRadius = resources.getDimension(R.dimen.home_cta_height) / 2f
        val cancelRadius = resources.getDimension(R.dimen.home_secondary_cta_height) / 2f
        val iconTile = rootView.findViewById<View>(R.id.home_primary_icon_tile)
        val strokePx = dp(context, 1)

        if (dualIdle) {
            // Neutral card with distinct Android Auto + Apple CarPlay CTA buttons.
            card.background = shape(palette.panel, panelRadius, palette.panelStroke, strokePx)
            iconTile?.background = rounded(palette.tile, tileRadius)
            icon?.setColorFilter(palette.text, PorterDuff.Mode.SRC_IN)
            kicker?.setTextColor(palette.textMuted)
            title?.setTextColor(palette.text)
            subtitle?.setTextColor(palette.textMuted)
            detail?.setTextColor(palette.textMuted)

            val aaColor = connectionColor(settings, Connection.ANDROID_AUTO, palette)
            val cpColor = connectionColor(settings, Connection.CARPLAY, palette)
            val aaTextColor = paintCtaButton(context, action, aaColor, ctaRadius, palette)
            val cpTextColor = paintCtaButton(context, secondaryAction, cpColor, ctaRadius, palette)
            formatButton(action, primaryLabel, primaryIcon, R.id.home_action_icon_fit, aaTextColor)
            formatButton(secondaryAction, secondaryLabel, secondaryIcon, R.id.home_secondary_action_icon_fit, cpTextColor)
            cancel?.apply {
                background = pressable(
                    palette.ripple,
                    { shape(palette.tile, cancelRadius, palette.tileStroke, strokePx) },
                    { shape(palette.tilePressed, cancelRadius, palette.tileStroke, strokePx) }
                )
                setTextColor(palette.text)
            }
            return
        }

        if (!palette.isDark) {
            // Day: the whole card wears the platform's color, as see-through as the panels.
            val shade = ColorUtils.darkenColor(color, 0.78f)
            card.background = rounded(palette.fill(color), panelRadius)
            iconTile?.background = rounded(palette.fill(shade), tileRadius)
            icon?.clearColorFilter()
            listOf(kicker, title, subtitle, detail).forEach { it?.setTextColor(Color.WHITE) }
            val primaryTextColor = ColorUtils.darkenColor(color, 0.66f)
            action?.background = pressable(blend(Color.WHITE, color, ACTION_TINT), ctaRadius, palette)
            formatButton(action, primaryLabel, primaryIcon, R.id.home_action_icon_fit, primaryTextColor)
            secondaryAction?.background = pressable(shade, ctaRadius, palette)
            formatButton(secondaryAction, secondaryLabel, secondaryIcon, R.id.home_secondary_action_icon_fit, Color.WHITE)
            cancel?.apply {
                background = pressable(shade, cancelRadius, palette)
                setTextColor(Color.WHITE)
            }
            return
        }

        // Night: a neutral card so the screen does not glow; accent stays on kicker, icon, and primary CTA.
        card.background = shape(palette.panel, panelRadius, palette.panelStroke, strokePx)
        iconTile?.background = rounded(withAlpha(color, ACCENT_WASH_ALPHA), tileRadius)
        icon?.setColorFilter(color, PorterDuff.Mode.SRC_IN)
        kicker?.setTextColor(color)
        title?.setTextColor(palette.text)
        subtitle?.setTextColor(palette.textMuted)
        detail?.setTextColor(palette.textMuted)
        val primaryTextColor = paintCtaButton(context, action, color, ctaRadius, palette)
        formatButton(action, primaryLabel, primaryIcon, R.id.home_action_icon_fit, primaryTextColor)
        secondaryAction?.background = pressable(
            palette.ripple,
            { shape(palette.tile, ctaRadius, palette.tileStroke, strokePx) },
            { shape(palette.tilePressed, ctaRadius, palette.tileStroke, strokePx) }
        )
        formatButton(secondaryAction, secondaryLabel, secondaryIcon, R.id.home_secondary_action_icon_fit, palette.text)
        cancel?.apply {
            background = pressable(
                palette.ripple,
                { shape(palette.tile, cancelRadius, palette.tileStroke, strokePx) },
                { shape(palette.tilePressed, cancelRadius, palette.tileStroke, strokePx) }
            )
            setTextColor(palette.text)
        }
    }

    @ColorInt
    private fun paintCtaButton(
        context: Context,
        button: TextView?,
        @ColorInt color: Int,
        radius: Float,
        palette: Palette,
    ): Int {
        if (palette.mode == Mode.EXTREME_DARK) {
            button?.background = pressable(
                palette.ripple,
                { shape(Color.TRANSPARENT, radius, palette.fill(color), dp(context, 2)) },
                { shape(palette.tilePressed, radius, palette.fill(color), dp(context, 2)) },
                mask = { rounded(Color.WHITE, radius) }
            )
            return color
        }
        button?.background = pressable(color, radius, palette)
        return readableOn(color)
    }

    private fun layoutActionsRow(
        context: Context,
        actionsRow: LinearLayout?,
        primary: TextView?,
        secondary: TextView?,
        hasTwoButtons: Boolean,
    ) {
        if (actionsRow == null || primary == null) return
        val res = context.resources
        val ctaHeight = res.getDimensionPixelSize(R.dimen.home_cta_height)
        val minSingle = res.getDimensionPixelSize(R.dimen.home_cta_min_width)
        val singlePadH = dp(context, 24)
        val dualPadH = dp(context, 16)
        val baseCtaTextPx = res.getDimension(R.dimen.home_cta_text)
        val rowParams = actionsRow.layoutParams
        if (!hasTwoButtons) {
            actionsRow.orientation = LinearLayout.HORIZONTAL
            if (rowParams != null && rowParams.width != ViewGroup.LayoutParams.WRAP_CONTENT) {
                rowParams.width = ViewGroup.LayoutParams.WRAP_CONTENT
                actionsRow.layoutParams = rowParams
            }
            primary.minWidth = minSingle
            primary.setPadding(singlePadH, 0, singlePadH, 0)
            primary.setTextSize(TypedValue.COMPLEX_UNIT_PX, baseCtaTextPx)
            (primary.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                if (lp.width != ViewGroup.LayoutParams.WRAP_CONTENT || lp.height != ctaHeight || lp.weight != 1f || lp.gravity != Gravity.CENTER_VERTICAL) {
                    lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                    lp.height = ctaHeight
                    lp.weight = 1f
                    lp.gravity = Gravity.CENTER_VERTICAL
                    primary.layoutParams = lp
                }
            }
            return
        }
        val stackVertically =
            res.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT ||
                res.configuration.screenWidthDp < DUAL_HORIZONTAL_MIN_WIDTH_DP
        actionsRow.orientation = if (stackVertically) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (rowParams != null && rowParams.width != ViewGroup.LayoutParams.MATCH_PARENT) {
            rowParams.width = ViewGroup.LayoutParams.MATCH_PARENT
            actionsRow.layoutParams = rowParams
        }
        val dualTextPx = if (stackVertically) baseCtaTextPx else baseCtaTextPx * 0.85f
        listOfNotNull(primary, secondary).forEach { btn ->
            btn.minWidth = 0
            btn.setPadding(dualPadH, 0, dualPadH, 0)
            btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, dualTextPx)
            (btn.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                val targetW = if (stackVertically) ViewGroup.LayoutParams.MATCH_PARENT else 0
                val targetWeight = if (stackVertically) 0f else 1f
                val targetGravity = if (stackVertically) Gravity.NO_GRAVITY else Gravity.CENTER_VERTICAL
                if (lp.width != targetW || lp.height != ctaHeight || lp.weight != targetWeight || lp.gravity != targetGravity) {
                    lp.width = targetW
                    lp.height = ctaHeight
                    lp.weight = targetWeight
                    lp.gravity = targetGravity
                    btn.layoutParams = lp
                }
            }
        }
    }

    /**
     * The card while the main button waits for the unit to join the phone's hotspot: the
     * subtitle says so, and Cancel stands where the main button was, since pressing that again
     * would only ask for the same thing. Runs after [applyPrimaryCard].
     */
    fun applyHotspotWait(context: Context, rootView: View, waiting: Boolean) {
        if (!waiting) return
        rootView.findViewById<TextView>(R.id.home_primary_subtitle)?.apply {
            text = context.getString(R.string.home_hotspot_waiting)
            visibility = View.VISIBLE
        }
        rootView.findViewById<View>(R.id.home_primary_action)?.visibility = View.GONE
        rootView.findViewById<View>(R.id.home_primary_secondary_action)?.visibility = View.GONE
        rootView.findViewById<View>(R.id.home_primary_cancel)?.visibility = View.VISIBLE
    }

    /**
     * The WiFi line beside the main card's icon, for Headunit Server on the phone's hotspot.
     */
    fun applyWifiStatus(
        context: Context,
        rootView: View,
        settings: Settings,
        decision: Decision,
        palette: Palette,
        line: HomeWifiStatusPolicy.Line,
        scanning: Boolean,
    ) {
        val status = rootView.findViewById<View>(R.id.home_wifi_status) ?: return
        val icon = rootView.findViewById<ImageView>(R.id.home_primary_icon)
        val shown = line.kind != HomeWifiStatusPolicy.Kind.HIDDEN
        status.visibility = if (shown) View.VISIBLE else View.GONE
        icon?.let { spinScanIcon(context, it, scanning && line.needsAttention) }
        if (!shown) return

        val name = rootView.findViewById<TextView>(R.id.home_wifi_name)
        val warning = rootView.findViewById<View>(R.id.home_wifi_warning)
        val band = rootView.findViewById<TextView>(R.id.home_wifi_band)
        val bars = rootView.findViewById<ImageView>(R.id.home_wifi_bars)
        val meta = rootView.findViewById<TextView>(R.id.home_wifi_meta)
        val connected = line.kind == HomeWifiStatusPolicy.Kind.CONNECTED
        val contentWidth = contentWidthOf(rootView)

        name?.text = when (line.kind) {
            HomeWifiStatusPolicy.Kind.OFF -> context.getString(R.string.home_wifi_off)
            HomeWifiStatusPolicy.Kind.NOT_CONNECTED -> context.getString(R.string.home_wifi_not_connected)
            else -> line.ssid ?: context.getString(R.string.home_wifi_connected_unnamed)
        }
        warning?.visibility = if (line.needsAttention) View.VISIBLE else View.GONE
        val bandText = when (line.band) {
            HomeWifiStatusPolicy.Band.GHZ_2_4 -> context.getString(R.string.home_wifi_band_24)
            HomeWifiStatusPolicy.Band.GHZ_5 -> context.getString(R.string.home_wifi_band_5)
            HomeWifiStatusPolicy.Band.GHZ_6 -> context.getString(R.string.home_wifi_band_6)
            null -> null
        }
        band?.text = bandText
        band?.visibility = if (connected && bandText != null) View.VISIBLE else View.GONE
        bars?.setImageResource(WIFI_BARS[line.bars])
        val barsFittedOff = meta?.getTag(R.id.home_wifi_meta_fit) == contentWidth &&
            bars?.getTag(R.id.home_wifi_meta_fit) == true
        if (!barsFittedOff) bars?.setTag(R.id.home_wifi_meta_fit, null)
        bars?.visibility = if (connected && line.signalPercent != null && !barsFittedOff) View.VISIBLE else View.GONE
        meta?.text = when {
            !connected && scanning -> context.getString(R.string.home_wifi_scanning)
            line.kind == HomeWifiStatusPolicy.Kind.OFF -> context.getString(R.string.home_wifi_off_hint)
            line.kind == HomeWifiStatusPolicy.Kind.NOT_CONNECTED -> context.getString(R.string.home_wifi_hotspot_hint)
            else -> line.signalPercent?.let { context.getString(R.string.home_wifi_signal, it) } ?: ""
        }
        meta?.setTag(R.id.home_wifi_meta, !connected)
        if (!connected && !scanning) icon?.setImageResource(R.drawable.ic_wifi_off_white)
        status.contentDescription = context.getString(
            R.string.home_wifi_status_description,
            listOfNotNull(name?.text, bandText, meta?.text?.takeIf { it.isNotEmpty() }).joinToString(", ")
        )

        val res = context.resources
        rootView.findViewById<View>(R.id.home_primary_header_spacer)?.let { spacer ->
            if (spacer.getTag(R.id.home_wifi_meta_fit) != contentWidth) {
                spacer.setTag(R.id.home_wifi_meta_fit, null)
                spacer.visibility = View.VISIBLE
            }
        }
        if (name?.getTag(R.id.home_wifi_name) != contentWidth) {
            name?.setTag(R.id.home_wifi_name, null)
            name?.setTextSize(TypedValue.COMPLEX_UNIT_PX, res.getDimension(R.dimen.home_wifi_name_text))
            name?.maxLines = 1
        }
        if (meta?.getTag(R.id.home_wifi_meta_fit) != contentWidth) {
            meta?.setTag(R.id.home_wifi_meta_fit, null)
            meta?.maxLines = 1
        }

        val color = connectionColor(settings, decision.primary, palette)
        val radius = context.resources.getDimension(R.dimen.home_cta_height) / 2f
        val textColor: Int
        val mutedColor: Int
        if (!palette.isDark && !decision.showDualPlatformActions) {
            textColor = Color.WHITE
            mutedColor = withAlpha(Color.WHITE, 0xCC)
            band?.setTextColor(Color.WHITE)
            band?.background = rounded(withAlpha(Color.WHITE, 0x24), radius)
        } else {
            textColor = palette.text
            mutedColor = palette.textMuted
            band?.setTextColor(palette.text)
            band?.background = rounded(withAlpha(color, BAND_WASH_ALPHA_DARK), radius)
        }
        name?.setTextColor(textColor)
        meta?.setTextColor(mutedColor)
        bars?.setColorFilter(mutedColor, PorterDuff.Mode.SRC_IN)
    }

    private fun spinScanIcon(context: Context, icon: ImageView, scanning: Boolean) {
        val running = icon.getTag(R.id.home_wifi_scan_spin) as? ValueAnimator
        if (!scanning) {
            running?.cancel()
            icon.setTag(R.id.home_wifi_scan_spin, null)
            icon.rotation = 0f
            return
        }
        icon.setImageResource(R.drawable.ic_wifi_scanning_white)
        if (running != null || !animationsEnabled(context)) return
        val spin = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = SCAN_SPIN_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { icon.rotation = it.animatedValue as Float }
        }
        icon.setTag(R.id.home_wifi_scan_spin, spin)
        spin.start()
    }

    fun fitCardWidth(context: Context, rootView: View): Boolean {
        val res = context.resources
        val width = contentWidthOf(rootView)
        listOf(
            R.id.home_primary_action to R.id.home_action_icon_fit,
            R.id.home_primary_secondary_action to R.id.home_secondary_action_icon_fit,
        ).forEach { (btnId, fitId) ->
            val btn = rootView.findViewById<TextView>(btnId)
            if (btn?.visibility == View.VISIBLE && btn.layout != null &&
                btn.getTag(fitId) != width &&
                btn.text != btn.contentDescription && btn.contentDescription != null &&
                (0 until btn.layout.lineCount).any { btn.layout.getEllipsisCount(it) > 0 }
            ) {
                btn.text = btn.contentDescription
                btn.setTag(fitId, width)
                return true
            }
        }
        val name = rootView.findViewById<TextView>(R.id.home_wifi_name)
        val smaller = res.getDimension(R.dimen.home_card_subtitle)
        if (rootView.findViewById<View>(R.id.home_wifi_status)?.visibility != View.VISIBLE) return false
        val nameCut = name?.visibility == View.VISIBLE && name.layout != null &&
            (0 until name.layout.lineCount).any { name.layout.getEllipsisCount(it) > 0 }
        val meta = rootView.findViewById<TextView>(R.id.home_wifi_meta)
        val bars = rootView.findViewById<View>(R.id.home_wifi_bars)
        val metaCut = meta?.visibility == View.VISIBLE && meta.layout != null && meta.text.isNotEmpty() &&
            (meta.width == 0 || (0 until meta.layout.lineCount).any { meta.layout.getEllipsisCount(it) > 0 })
        val spacer = rootView.findViewById<View>(R.id.home_primary_header_spacer)
        if ((nameCut || metaCut) && spacer?.visibility == View.VISIBLE) {
            spacer.visibility = View.GONE
            spacer.setTag(R.id.home_wifi_meta_fit, width)
            return true
        }
        if (nameCut && name!!.textSize > smaller) {
            name.setTextSize(TypedValue.COMPLEX_UNIT_PX, smaller)
            name.setTag(R.id.home_wifi_name, width)
            return true
        }
        if (nameCut && name!!.maxLines < 2) {
            name.maxLines = 2
            name.setTag(R.id.home_wifi_name, width)
            return true
        }
        if (metaCut && bars?.visibility == View.VISIBLE) {
            bars.visibility = View.GONE
            bars.setTag(R.id.home_wifi_meta_fit, true)
            meta!!.setTag(R.id.home_wifi_meta_fit, width)
            return true
        }
        if (metaCut && meta!!.maxLines < 3 && meta.getTag(R.id.home_wifi_meta) == true) {
            meta.maxLines += 1
            meta.setTag(R.id.home_wifi_meta_fit, width)
            return true
        }
        return false
    }

    private fun contentWidthOf(rootView: View): Int =
        (rootView.findViewById<View>(R.id.home_primary_actions)?.parent as? View)?.width ?: 0

    private const val SCAN_SPIN_MS = 900L
    private const val ACTION_TINT = 0.07f
    private const val BAND_WASH_ALPHA_DARK = 0x59

    internal fun platformName(context: Context, connection: Connection): String = when (connection) {
        Connection.ANDROID_AUTO -> context.getString(R.string.projection_platform_android_auto)
        Connection.CARPLAY -> context.getString(R.string.category_carplay)
        Connection.SELF -> context.getString(R.string.self_mode)
    }

    /** What the main button leads with: the link for a connect, the arrow back to a session. */
    internal fun actionIconRes(decision: Decision, usbAsWireless: Boolean = false): Int = when (decision.status) {
        Status.ACTIVE_SESSION -> R.drawable.ic_launch_white
        Status.SEARCHING -> R.drawable.ic_refresh_white
        Status.RECONNECTING -> R.drawable.ic_link_white
        else -> when (decision.primary) {
            Connection.ANDROID_AUTO -> R.drawable.ic_launch_white
            Connection.CARPLAY -> R.drawable.ic_sym_carplay
            Connection.SELF -> R.drawable.ic_directions_car
        }
    }

    private fun withLeadingIcon(context: Context, iconRes: Int, label: String, @ColorInt color: Int): CharSequence {
        val icon = androidx.appcompat.content.res.AppCompatResources.getDrawable(context, iconRes)?.mutate()
            ?: return label
        val size = context.resources.getDimensionPixelSize(R.dimen.home_cta_icon)
        icon.setBounds(0, 0, size, size)
        androidx.core.graphics.drawable.DrawableCompat.setTint(icon, color)
        val gap = context.resources.getDimensionPixelSize(R.dimen.home_wifi_meta_gap)
        return android.text.SpannableStringBuilder("\uFFFC").apply {
            setSpan(LeadingIconSpan(icon, gap), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(label)
        }
    }

    private class LeadingIconSpan(private val icon: Drawable, private val gap: Int) : android.text.style.ReplacementSpan() {
        override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            fm?.let { paint.getFontMetricsInt(it) }
            return icon.bounds.width() + gap
        }

        override fun draw(
            canvas: Canvas, text: CharSequence?, start: Int, end: Int,
            x: Float, top: Int, y: Int, bottom: Int, paint: Paint
        ) {
            val fm = paint.fontMetricsInt
            val centerY = y + (fm.ascent + fm.descent) / 2f
            canvas.save()
            canvas.translate(x, centerY - icon.bounds.height() / 2f)
            icon.draw(canvas)
            canvas.restore()
        }
    }

    private fun blend(@ColorInt from: Int, @ColorInt to: Int, amount: Float): Int {
        fun ch(shift: Int): Int {
            val a = (from shr shift) and 0xFF
            val b = (to shr shift) and 0xFF
            return (a + (b - a) * amount).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private val WIFI_BARS = intArrayOf(
        R.drawable.ic_wifi_bars_0, R.drawable.ic_wifi_bars_1, R.drawable.ic_wifi_bars_2,
        R.drawable.ic_wifi_bars_3, R.drawable.ic_wifi_bars_4,
    )

    fun applyFavoritesVisibility(rootView: View, isLauncherActive: Boolean, showFavorites: Boolean) {
        val widgetsVisible = rootView.findViewById<View>(R.id.home_widgets_scroll)?.visibility == View.VISIBLE
        val favoritesVisible = isLauncherActive && showFavorites
        rootView.findViewById<View>(R.id.home_favorites_area)?.visibility =
            if (isLauncherActive && (showFavorites || widgetsVisible)) View.VISIBLE else View.GONE
        rootView.findViewById<View>(R.id.home_favorites)?.visibility =
            if (favoritesVisible) View.VISIBLE else View.GONE
        rootView.findViewById<View>(R.id.apps_button)?.visibility = View.GONE
        rootView.findViewById<View>(R.id.home_primary_icon_tile)?.visibility =
            if (isLauncherActive) View.GONE else View.VISIBLE
        favoriteSlotIds.forEach {
            rootView.findViewById<View>(it)?.visibility = if (favoritesVisible) View.VISIBLE else View.GONE
        }
    }

    fun applyInfoBlock(
        rootView: View,
        settings: Settings,
        palette: Palette,
        clock: String,
        date: String,
        speed: String,
        countdownVisible: Boolean
    ) {
        val block = rootView.findViewById<View>(R.id.home_info) ?: return
        val showClock = settings.showHomeClock && !countdownVisible
        val showSpeed = settings.showHomeSpeed && !countdownVisible
        val visible = showClock || showSpeed
        block.visibility = if (visible) View.VISIBLE else View.GONE
        rootView.findViewById<TextView>(R.id.home_info_clock)?.apply {
            visibility = if (showClock) View.VISIBLE else View.GONE
            text = clock
            setTextColor(palette.text)
        }
        rootView.findViewById<TextView>(R.id.home_info_date)?.apply {
            visibility = if (showClock) View.VISIBLE else View.GONE
            text = date
            setTextColor(palette.textMuted)
        }
        rootView.findViewById<View>(R.id.home_info_speed_row)?.visibility =
            if (showSpeed) View.VISIBLE else View.GONE
        rootView.findViewById<TextView>(R.id.home_info_speed)?.apply {
            text = speed
            setTextColor(palette.text)
        }
        rootView.findViewById<TextView>(R.id.home_info_speed_unit)?.setTextColor(palette.textMuted)
        constrainInfoTexts(rootView, block, visible)
    }

    private fun constrainInfoTexts(rootView: View, block: View, visible: Boolean) {
        val card = rootView.findViewById<View>(R.id.home_primary_card) ?: return
        val texts = listOf(
            R.id.home_primary_kicker, R.id.home_primary_title, R.id.home_primary_subtitle
        ).mapNotNull { rootView.findViewById<TextView>(it) }
        val content = rootView.findViewById<View>(R.id.home_primary_content)
        if (content != null && content.visibility != View.VISIBLE) {
            texts.forEach { it.maxWidth = Int.MAX_VALUE }
            return
        }
        if (!visible) {
            texts.forEach { it.maxWidth = Int.MAX_VALUE }
            return
        }
        if (card.width <= 0) {
            card.doOnNextLayout {
                if (card.width > 0) constrainInfoTexts(rootView, block, block.visibility == View.VISIBLE)
            }
            return
        }
        block.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val resources = card.resources
        val padding = resources.getDimensionPixelSize(R.dimen.home_card_padding_h)
        val gap = resources.getDimensionPixelSize(R.dimen.home_gap)
        val room = card.width - padding * 2 - block.measuredWidth - gap
        if (room < resources.getDimensionPixelSize(R.dimen.home_info_min_text)) {
            AppLog.i("HomeUiHelper: no width left for the title beside the date on this screen")
            block.visibility = View.GONE
            texts.forEach { it.maxWidth = Int.MAX_VALUE }
            return
        }
        texts.forEach { it.maxWidth = room }
    }

    /** The speed readout: what the GPS last said, or a placeholder when it has nothing. */
    fun speedText(kmh: Int?): String = kmh?.toString() ?: UNKNOWN_SPEED

    fun connectionColor(settings: Settings, connection: Connection, palette: Palette): Int {
        val customColor = customColor(settings, connection)
        return when (HomeColorPolicy.source(customColor, palette.mode, settings.autoMonochromeButtonsAtNight)) {
            HomeColorPolicy.Source.MONOCHROME -> palette.monochrome
            HomeColorPolicy.Source.CUSTOM_DIMMED -> ColorUtils.darkenColor(customColor, EXTREME_CUSTOM_COLOR_DIM)
            HomeColorPolicy.Source.CUSTOM -> customColor
            HomeColorPolicy.Source.DEFAULT -> defaultConnectionColor(connection, palette)
        }
    }

    private fun customColor(settings: Settings, connection: Connection): Int = when (connection) {
        Connection.ANDROID_AUTO -> settings.customWifiButtonColor.takeIf { it != 0 } ?: settings.customUsbButtonColor
        Connection.CARPLAY -> 0
        Connection.SELF -> settings.customSelfModeButtonColor
    }

    fun defaultConnectionColor(connection: Connection, palette: Palette): Int = when (connection) {
        Connection.ANDROID_AUTO -> palette.androidAuto
        Connection.CARPLAY -> palette.carplay
        Connection.SELF -> palette.self
    }

    internal fun kickerRes(decision: Decision, usbAsWireless: Boolean = false): Int = when (decision.status) {
        Status.ACTIVE_SESSION -> R.string.connected
        Status.RECONNECTING -> R.string.home_kicker_last_connection
        else -> when (decision.primary) {
            Connection.ANDROID_AUTO -> R.string.projection_platform_android_auto
            Connection.CARPLAY -> R.string.category_carplay
            Connection.SELF -> R.string.self_mode
        }
    }

    internal fun title(context: Context, decision: Decision, phoneName: String?, usbAsWireless: Boolean = false): String = when (decision.status) {
        Status.ACTIVE_SESSION -> phoneName?.let {
            context.getString(R.string.home_title_active_device_platform, it, platformName(context, decision.primary))
        } ?: platformName(context, decision.primary)
        Status.RECONNECTING -> context.getString(R.string.home_title_reconnecting)
        Status.CONNECTING -> phoneName?.let {
            context.getString(R.string.home_title_connecting_device_platform, it, platformName(context, decision.primary))
        } ?: context.getString(R.string.home_title_connecting_platform, platformName(context, decision.primary))
        Status.SEARCHING -> context.getString(R.string.home_title_searching)
        Status.PHONE_DETECTED -> phoneName?.let { context.getString(R.string.home_title_phone_detected, it) }
            ?: context.getString(R.string.home_title_phone_detected_generic)
        Status.WAITING, Status.READY -> when (decision.primary) {
            Connection.ANDROID_AUTO -> context.getString(R.string.home_title_choose_platform)
            Connection.CARPLAY -> context.getString(R.string.home_title_carplay_ready)
            Connection.SELF -> context.getString(R.string.home_title_self_ready)
        }
    }

    private fun setProgress(rootView: View, done: Int, total: Int) {
        val fill = rootView.findViewById<View>(R.id.home_primary_progress_fill) ?: return
        val rest = rootView.findViewById<View>(R.id.home_primary_progress_rest) ?: return
        val doneWeight = done.coerceIn(1, total).toFloat()
        (fill.layoutParams as? LinearLayout.LayoutParams)?.let { it.weight = doneWeight; fill.layoutParams = it }
        (rest.layoutParams as? LinearLayout.LayoutParams)?.let { it.weight = total - doneWeight; rest.layoutParams = it }
    }

    private fun paintProgress(context: Context, rootView: View, @ColorInt color: Int, palette: Palette) {
        val track = rootView.findViewById<View>(R.id.home_primary_progress) ?: return
        val fill = rootView.findViewById<View>(R.id.home_primary_progress_fill) ?: return
        val radius = dp(context, 3).toFloat()
        val fillColor = if (palette.isDark) color else Color.WHITE
        track.background = rounded(withAlpha(fillColor, PROGRESS_TRACK_ALPHA), radius)
        fill.background = rounded(fillColor, radius)
        val shine = if (palette.isDark) withAlpha(Color.WHITE, SHINE_ALPHA_AT_NIGHT) else withAlpha(color, SHINE_ALPHA_ON_DAY)
        rootView.findViewById<View>(R.id.home_primary_progress_shine)?.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(Color.TRANSPARENT, shine, Color.TRANSPARENT)
        )
    }

    private fun startProgressShine(rootView: View) {
        val fill = rootView.findViewById<View>(R.id.home_primary_progress_fill) ?: return
        val shine = rootView.findViewById<View>(R.id.home_primary_progress_shine) ?: return
        if (shine.getTag(R.id.home_progress_shine) != null) return
        if (!animationsEnabled(rootView.context)) {
            shine.visibility = View.GONE
            return
        }
        shine.visibility = View.VISIBLE
        val animator = ValueAnimator.ofFloat(0f, 1f + SHINE_REST).apply {
            duration = (SHINE_SWEEP_MS * (1f + SHINE_REST)).toLong()
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                val travelled = (it.animatedValue as Float).coerceAtMost(1f)
                shine.translationX = -shine.width + travelled * (fill.width + shine.width)
            }
        }
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) = stopProgressShine(rootView)
        }
        shine.setTag(R.id.home_progress_shine, animator)
        shine.setTag(R.id.home_progress_shine_detach, detach)
        shine.addOnAttachStateChangeListener(detach)
        shine.translationX = -shine.layoutParams.width.toFloat()
        animator.start()
    }

    private fun startTileShine(tile: View, @ColorInt color: Int, radius: Float): Drawable? {
        (tile.getTag(R.id.home_tile_shine) as? TileShine)?.let { running ->
            running.color = color
            return running
        }
        if (!animationsEnabled(tile.context)) return null
        val shine = TileShine(color, radius)
        val animator = ValueAnimator.ofFloat(0f, 1f + SHINE_REST).apply {
            duration = (SHINE_SWEEP_MS * (1f + SHINE_REST)).toLong()
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { shine.travelled = (it.animatedValue as Float).coerceAtMost(1f) }
        }
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) = stopTileShine(tile)
        }
        shine.animator = animator
        tile.setTag(R.id.home_tile_shine, shine)
        tile.setTag(R.id.home_tile_shine_detach, detach)
        tile.addOnAttachStateChangeListener(detach)
        animator.start()
        return shine
    }

    private fun stopTileShine(tile: View) {
        (tile.getTag(R.id.home_tile_shine) as? TileShine)?.animator?.cancel()
        (tile.getTag(R.id.home_tile_shine_detach) as? View.OnAttachStateChangeListener)?.let {
            tile.removeOnAttachStateChangeListener(it)
        }
        tile.setTag(R.id.home_tile_shine, null)
        tile.setTag(R.id.home_tile_shine_detach, null)
    }

    private class TileShine(@ColorInt color: Int, private val radius: Float) : Drawable() {
        var animator: ValueAnimator? = null
        var color: Int = color
            set(value) {
                if (field == value) return
                field = value
                buildShader(bounds)
                invalidateSelf()
            }
        var travelled = 0f
            set(value) {
                field = value
                invalidateSelf()
            }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val slide = Matrix()
        private val shape = RectF()
        private var band = 0f

        override fun onBoundsChange(bounds: Rect) = buildShader(bounds)

        private fun buildShader(bounds: Rect) {
            if (bounds.isEmpty) return
            band = bounds.width() * TILE_SHINE_BAND
            paint.shader = LinearGradient(
                0f, 0f, band, bounds.height() * 0.35f,
                intArrayOf(Color.TRANSPARENT, color, Color.TRANSPARENT), null, Shader.TileMode.CLAMP
            )
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.isEmpty || paint.shader == null) return
            slide.setTranslate(b.left - band + travelled * (b.width() + band), b.top.toFloat())
            paint.shader.setLocalMatrix(slide)
            shape.set(b)
            canvas.drawRoundRect(shape, radius, radius, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    fun stopShines(rootView: View) {
        stopProgressShine(rootView)
        Connection.values().forEach { connection ->
            rootView.findViewById<View>(tileId(connection))?.let { stopTileShine(it) }
        }
    }

    fun stopProgressShine(rootView: View) {
        val shine = rootView.findViewById<View>(R.id.home_primary_progress_shine) ?: return
        (shine.getTag(R.id.home_progress_shine) as? ValueAnimator)?.cancel()
        (shine.getTag(R.id.home_progress_shine_detach) as? View.OnAttachStateChangeListener)?.let {
            shine.removeOnAttachStateChangeListener(it)
        }
        shine.setTag(R.id.home_progress_shine, null)
        shine.setTag(R.id.home_progress_shine_detach, null)
        shine.translationX = -shine.layoutParams.width.toFloat()
    }

    private fun animationsEnabled(context: Context): Boolean {
        val resolver = context.contentResolver
        val scale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            SystemSettings.Global.getFloat(resolver, SystemSettings.Global.ANIMATOR_DURATION_SCALE, 1f)
        } else {
            @Suppress("DEPRECATION")
            SystemSettings.System.getFloat(resolver, SystemSettings.System.ANIMATOR_DURATION_SCALE, 1f)
        }
        return scale > 0f
    }

    internal fun subtitleRes(decision: Decision, usbAsWireless: Boolean = false): Int? = when {
        decision.status == Status.SEARCHING -> R.string.home_subtitle_searching
        decision.primary == Connection.ANDROID_AUTO -> R.string.home_subtitle_usb_or_wireless_ready
        decision.primary == Connection.CARPLAY -> R.string.home_subtitle_usb_or_wireless_ready
        else -> R.string.home_subtitle_self
    }

    internal fun actionRes(decision: Decision, usbAsWireless: Boolean = false): Int = when (decision.status) {
        Status.ACTIVE_SESSION -> R.string.home_action_return
        Status.RECONNECTING -> R.string.home_action_connect_now
        Status.SEARCHING -> R.string.home_action_search_again
        else -> when (decision.primary) {
            Connection.ANDROID_AUTO -> R.string.home_action_connect_android_auto
            Connection.CARPLAY -> R.string.home_action_connect_carplay
            Connection.SELF -> R.string.home_action_start_self_mode
        }
    }

    private fun iconRes(connection: Connection): Int = when (connection) {
        Connection.ANDROID_AUTO -> R.drawable.ic_launch_white
        Connection.CARPLAY -> R.drawable.ic_sym_carplay
        Connection.SELF -> R.drawable.ic_directions_car
    }

    private fun rounded(color: Int, radiusPx: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusPx
    }

    private fun shape(
        color: Int,
        radiusPx: Float,
        strokeColor: Int = Color.TRANSPARENT,
        strokePx: Int = 0,
        dashPx: Float = 0f,
        gapPx: Float = 0f
    ) = rounded(color, radiusPx).apply {
        if (strokePx > 0 && Color.alpha(strokeColor) != 0) setStroke(strokePx, strokeColor, dashPx, gapPx)
    }

    private fun pressable(color: Int, radiusPx: Float, palette: Palette): Drawable = pressable(
        RIPPLE_COLOR,
        { rounded(palette.fill(color), radiusPx) },
        { rounded(palette.pressedFill(ColorUtils.darkenColor(color, 0.85f)), radiusPx) }
    )

    private fun pressable(
        ripple: Int,
        normal: () -> Drawable,
        pressed: () -> Drawable,
        mask: (() -> Drawable)? = null
    ): Drawable {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            val clip = mask?.invoke() ?: (normal() as? GradientDrawable)?.apply { setColor(Color.WHITE) }
            return RippleDrawable(ColorStateList.valueOf(ripple), normal(), clip)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed())
            addState(intArrayOf(android.R.attr.state_focused), pressed())
            addState(intArrayOf(), normal())
        }
    }

    private fun withAlpha(color: Int, alpha: Int) = (color and 0x00FFFFFF) or (alpha shl 24)

    /** Near-black or white, whichever reads better on [background]. */
    fun readableOn(background: Int): Int {
        val luminance = androidx.core.graphics.ColorUtils.calculateLuminance(background)
        return if (luminance > DARK_TEXT_LUMINANCE) NEAR_BLACK else Color.WHITE
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()
}
