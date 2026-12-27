package com.deniscerri.ytdl.util

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.MetricAffectingSpan
import androidx.core.content.res.ResourcesCompat
import android.util.TypedValue
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.text.HtmlCompat
import androidx.core.text.parseAsHtml
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.MainActivity
import com.deniscerri.ytdl.R
import com.google.android.material.color.DynamicColors
import kotlin.math.roundToInt


object ThemeUtil {

    const val ACCENT_MODERN = "modern"
    const val ACCENT_MODERN_RED = "modern_red"
    const val ACCENT_CLASSIC = "ytindr"

    /** YTindir: the Modern look's other accents: the style put over it (nothing else changes) */
    private val modernAccents = mapOf(
        ACCENT_MODERN_RED to R.style.YTindir_Modern_Red,
        "modern_blue" to R.style.YTindir_Modern_Blue,
        "modern_purple" to R.style.YTindir_Modern_Purple,
        "modern_yellow" to R.style.YTindir_Modern_Yellow,
        "modern_orange" to R.style.YTindir_Modern_Orange,
        "modern_pink" to R.style.YTindir_Modern_Pink,
        "modern_turquoise" to R.style.YTindir_Modern_Turquoise,
    )

    /** YTindir: true with the Modern look (the default) */
    fun isModern(context: Context): Boolean {
        val accent = PreferenceManager.getDefaultSharedPreferences(context).getString("theme_accent", ACCENT_MODERN)
        return accent != ACCENT_CLASSIC && !(accent == "Default" && DynamicColors.isDynamicColorAvailable())
    }

    private val activities = mutableListOf<Activity>()

    fun init(app: Application) {
        app.registerActivityLifecycleCallbacks(object: Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(p0: Activity, p1: Bundle?) {
                activities.add(p0)
            }

            override fun onActivityStarted(p0: Activity) {

            }

            override fun onActivityResumed(p0: Activity) {

            }

            override fun onActivityPaused(p0: Activity) {

            }

            override fun onActivityStopped(p0: Activity) {

            }

            override fun onActivitySaveInstanceState(p0: Activity, p1: Bundle) {

            }

            override fun onActivityDestroyed(p0: Activity) {
                activities.remove(p0)
            }
        })

    }

    sealed class AppIcon(
        @StringRes val nameResource: Int,
        @DrawableRes val iconResource: Int,
        val activityAlias: String
    ) {
        object Default : AppIcon(R.string.auto, R.mipmap.ic_launcher, "Default")
        object Light : AppIcon(R.string.light, R.mipmap.ic_launcher_light, "LightIcon")
        object Dark : AppIcon(R.string.dark, R.mipmap.ic_launcher_dark, "DarkIcon")
        object Blue : AppIcon(R.string.blue, R.mipmap.ic_launcher_blue, "BlueIcon")
        object Green : AppIcon(R.string.green, R.mipmap.ic_launcher_green, "GreenIcon")
    }

    val availableIcons = listOf(
        AppIcon.Default,
        AppIcon.Light,
        AppIcon.Dark,
        AppIcon.Blue,
        AppIcon.Green,
    )

    /**
     * YTindir: a WebView started in the background (the YouTube token on Home, a site's images) puts the app's
     * resources back on the phone's light/dark mode; with the app set to Dark on a light phone the next screens
     * then come out half light (a light search bar, the light theme's colours). This puts the app's own mode
     * back on every open screen. Main thread only.
     */
    fun restoreNightModeEverywhere() {
        activities.toList().forEach { FloatingNavUtil.restoreNightMode(it) }
    }

    /** [restoreNightModeEverywhere] now and again a little later, while a WebView is still loading */
    fun restoreNightModeSoon() {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        handler.post { restoreNightModeEverywhere() }
        handler.postDelayed({ restoreNightModeEverywhere() }, 400)
        handler.postDelayed({ restoreNightModeEverywhere() }, 1500)
    }

    fun recreateMain() {
        activities.firstOrNull { it.javaClass == MainActivity::class.java }?.recreate()
    }

    fun recreateAllActivities() {
        activities.forEach {
            it.recreate()
        }
    }

    fun updateThemes() {
        activities.forEach {
            updateTheme(it)
            it.recreate()
        }
    }

    fun updateTheme(activity: Activity) {
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(activity)

        //update accent
        // YTindir: Modern (the default: the glass card's neutral colours), Classic (the green tinted YTindir
        // tone) and Material You. Old accent values fall back to Modern.
        val accent = sharedPreferences.getString("theme_accent", ACCENT_MODERN)
        if (accent == "Default" && DynamicColors.isDynamicColorAvailable()) {
            DynamicColors.applyToActivityIfAvailable(activity)
            activity.setTheme(R.style.BaseTheme)
            // YTindir: keep the cards and dialogs only a shade off the background
            activity.theme.applyStyle(R.style.YTindir_DynamicSurfaces, true)
        } else {
            activity.setTheme(R.style.Theme_YTindir)
            if (accent != ACCENT_CLASSIC) activity.theme.applyStyle(R.style.YTindir_Modern, true)
            modernAccents[accent]?.let { activity.theme.applyStyle(it, true) }
        }

        //high contrast theme
        if (sharedPreferences.getBoolean("high_contrast",false)) {
            activity.theme.applyStyle(R.style.Pure, true)
        }

        val theme = sharedPreferences.getString("ytdlnis_theme", "System")!!
        applyNightModeSetting(activity)


        val iconMode = sharedPreferences.getString("ytdlnis_icon", "Default")!!
        updateAppIcon(activity,theme, iconMode)
    }

    /**
     * YTindir: the app's Light / Dark / System setting as AppCompat's default night mode. It must be set before
     * a screen is attached to its context (BaseActivity.attachBaseContext, App.onCreate): AppCompat then gives
     * the screen its own configuration with that mode, which the phone's configuration can't replace. Set only
     * in onCreate (after the screen was attached), the mode was written into the shared resources instead, and
     * the phone's own light mode came back into them later (back from the background, from Terminal, from
     * Settings): a Dark app with a white search bar and white cards.
     */
    fun applyNightModeSetting(context: Context) {
        val mode = when (PreferenceManager.getDefaultSharedPreferences(context).getString("ytdlnis_theme", "System")) {
            "Light" -> AppCompatDelegate.MODE_NIGHT_NO
            "Dark" -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        if (AppCompatDelegate.getDefaultNightMode() != mode) AppCompatDelegate.setDefaultNightMode(mode)
    }

    fun getThemeColor(context: Context, colorCode: Int): Int {
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        val value = TypedValue()
        context.theme.resolveAttribute(colorCode, value, true)
        return value.data

    }

    /**
     * YTindir: the logo, "YTindir" drawn by [LogoSpan]: the icon's mark (when [withMark]: not next to the app icon
     * itself), "YT" in the accent and "indir" in the text colour
     */
    fun getStyledAppName(context: Context, withMark: Boolean = true): Spanned {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val accent = prefs.getString("theme_accent", ACCENT_MODERN)
        val night = isDarkTheme(context)
        // one colour, the accent (the glow is the same colour)
        val color = when {
            accent == "Default" && DynamicColors.isDynamicColorAvailable() ->
                getThemeColor(context, androidx.appcompat.R.attr.colorPrimary)
            // the brand colours in both themes (the glow only in the dark one)
            modernAccents.containsKey(accent) -> getThemeColor(context, R.attr.ytindirAccent)
            else -> 0xFF00E686.toInt()
        }
        val (start, end) = color to color
        val regular = runCatching { ResourcesCompat.getFont(context, R.font.oswald_regular) }.getOrNull()
        val text = SpannableStringBuilder("YTindir")
        text.setSpan(LogoSpan(getDisplayTypeface(context), regular, start, end, glow = night, withMark = withMark),
            0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return text
    }

    /**
     * YTindir: true in the dark theme, read from the screen's theme: the resources can be put back on the
     * phone's own light/dark mode for a moment by a WebView (see FloatingNavUtil.restoreNightMode)
     */
    fun isDarkTheme(context: Context): Boolean {
        val value = TypedValue()
        return if (context.theme.resolveAttribute(androidx.appcompat.R.attr.isLightTheme, value, true)) value.data == 0
        else (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    /**
     * YTindir: the empty width on each side of the logo of [getStyledAppName] at [textSize] px (0 without the glow,
     * in the light theme): pull the logo back by it to line its letters up with what is above or below them.
     */
    fun logoGlowPad(context: Context, textSize: Float): Int {
        val night = isDarkTheme(context)
        if (!night) return 0
        return LogoSpan.glowPad(LogoSpan.capHeight(getDisplayTypeface(context), textSize)).roundToInt()
    }

    /**
     * YTindir Modern: the search bar as a glass pill: a fine light edge on a dark grey fill and the search icon in
     * the accent. The SearchBar has no stroke attribute, so its own background shape is given one.
     */
    fun styleSearchBar(bar: com.google.android.material.search.SearchBar) {
        val context = bar.context
        if (!isModern(context)) return
        runCatching {
            val background = bar.background
            val shape = (background as? android.graphics.drawable.RippleDrawable)
                ?.takeIf { it.numberOfLayers > 0 }?.getDrawable(0) as? com.google.android.material.shape.MaterialShapeDrawable
                ?: background as? com.google.android.material.shape.MaterialShapeDrawable
                ?: return
            shape.strokeWidth = context.resources.displayMetrics.density
            shape.strokeColor = android.content.res.ColorStateList.valueOf(
                androidx.core.content.ContextCompat.getColor(context, R.color.glass_stroke))
            shape.fillColor = android.content.res.ColorStateList.valueOf(
                androidx.core.content.ContextCompat.getColor(context, R.color.glass_search_fill))
            bar.navigationIcon?.mutate()?.setTint(getThemeColor(context, R.attr.ytindirAccent))
        }
    }

    /** YTindir logo font: Oswald SemiBold, the narrow font of the glass card. */
    fun getDisplayTypeface(context: Context): Typeface? =
        runCatching { ResourcesCompat.getFont(context, R.font.oswald_semibold) }.getOrNull()

    private class DisplayTypefaceSpan(private val typeface: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(tp: TextPaint) { tp.typeface = typeface }
        override fun updateMeasureState(tp: TextPaint) { tp.typeface = typeface }
    }


    // YTindir: the green icon is the only launcher icon. Components are only touched
    // when their state is wrong, so the launcher shortcut doesn't flicker on every start.
    @Suppress("UNUSED_PARAMETER")
    fun updateAppIcon(activity: Activity, theme: String, appIconMode: String) {
        val pm = activity.packageManager
        for (appIcon in availableIcons) {
            val component = ComponentName(activity.packageName, "com.deniscerri.ytdl." + appIcon.activityAlias)
            val wanted = if (appIcon == AppIcon.Green) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            if (pm.getComponentEnabledSetting(component) != wanted) {
                pm.setComponentEnabledSetting(component, wanted, PackageManager.DONT_KILL_APP)
            }
        }
    }
}