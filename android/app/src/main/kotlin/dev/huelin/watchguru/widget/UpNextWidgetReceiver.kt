package dev.huelin.watchguru.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver

/**
 * The manifest's way in to [UpNextWidget].
 *
 * Little but the wiring: Glance's receiver handles every broadcast the
 * framework sends a widget. This adds the rounds that keep the content right
 * while a widget is on the home screen (#417).
 */
class UpNextWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget get() = UpNextWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        // Here, because this also runs after an update of the app: widgets
        // placed before the rounds existed get them too.
        WidgetRefreshWorker.schedule(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetRefreshWorker.stopIfUnused(context)
    }
}
