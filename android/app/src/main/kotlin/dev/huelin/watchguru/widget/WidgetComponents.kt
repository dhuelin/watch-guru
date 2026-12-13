package dev.huelin.watchguru.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.ContentScale
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.size
import androidx.glance.material3.ColorProviders
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import dev.huelin.watchguru.MainActivity
import dev.huelin.watchguru.R
import dev.huelin.watchguru.ui.theme.DarkScheme
import dev.huelin.watchguru.ui.theme.LightScheme

/** What both widgets draw with (#281). */

/**
 * The app's own palette, or the wallpaper's when the user chose that in
 * Profile and the system offers it (Android 12 and up).
 *
 * Always the same as the app: a widget in wallpaper colours beside an app in
 * violet looked like it belonged to something else.
 */
@Composable
internal fun widgetColors(wallpaperColours: Boolean) =
    if (wallpaperColours && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        GlanceTheme.colors
    } else {
        ColorProviders(light = LightScheme, dark = DarkScheme)
    }

/** A poster at a fixed size, or a quiet placeholder while there is none. */
@Composable
internal fun WidgetPoster(bitmap: Bitmap?, width: Dp) {
    val modifier = GlanceModifier
        .size(width, width * 1.5f)
        .cornerRadius(if (width > 40.dp) 8.dp else 6.dp)
    if (bitmap != null) {
        Image(
            provider = ImageProvider(bitmap),
            // Decorative: the series name is the next thing read out.
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Box(
            modifier = modifier.background(GlanceTheme.colors.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_tv),
                contentDescription = null,
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
                modifier = GlanceModifier.size(width / 2, width / 2),
            )
        }
    }
}

/** Watched share of a series, as the app's own cards show it. */
@Composable
internal fun WidgetProgress(progress: Float, onImage: Boolean = false) {
    LinearProgressIndicator(
        progress = progress,
        modifier = GlanceModifier.fillMaxWidth().height(4.dp),
        color = GlanceTheme.colors.primary,
        backgroundColor = if (onImage) WhiteTrack else GlanceTheme.colors.surfaceVariant,
    )
}

/** The section a widget shows, in the theme's primary colour. */
@Composable
internal fun WidgetHeading(text: String, onImage: Boolean = false) {
    Text(
        text = text,
        maxLines = 1,
        style = TextStyle(
            color = if (onImage) OnImage else GlanceTheme.colors.primary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        ),
    )
}

/**
 * The widget's own background: Android 12's system corner radius and
 * `appWidgetBackground`, so the launcher can animate it into the app; a fixed
 * radius before that.
 */
internal fun GlanceModifier.widgetSurface(colour: androidx.glance.unit.ColorProvider): GlanceModifier {
    val base = appWidgetBackground().background(colour)
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        base.cornerRadius(android.R.dimen.system_app_widget_background_radius)
    } else {
        base.cornerRadius(16.dp)
    }
}

/** Every state that is not a list. */
@Composable
internal fun WidgetMessage(resource: Int) {
    Box(
        modifier = GlanceModifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = LocalContext.current.getString(resource),
            style = TextStyle(
                color = GlanceTheme.colors.onSurfaceVariant,
                fontSize = 13.sp,
            ),
        )
    }
}

/** White text over a still, whatever the theme. */
internal val OnImage = androidx.glance.unit.ColorProvider(androidx.compose.ui.graphics.Color.White)
internal val OnImageSecondary =
    androidx.glance.unit.ColorProvider(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.8f))
private val WhiteTrack =
    androidx.glance.unit.ColorProvider(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.3f))

/**
 * Opens a `watchguru://` link in the app: a series (`titles/{id}`) or Coming
 * up (`coming-up`). Explicit, so no other app can answer it.
 */
internal fun Context.appLink(path: String): Intent =
    Intent(Intent.ACTION_VIEW, Uri.parse("watchguru://$path"), this, MainActivity::class.java)

/** Redraws every Watch Guru widget on the home screen. */
suspend fun updateAllWidgets(context: Context) {
    UpNextWidget().updateAll(context)
    ComingUpWidget().updateAll(context)
}
