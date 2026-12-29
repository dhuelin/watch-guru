package dev.huelin.watchguru.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.action.ActionCallback

/**
 * Marking the next episode watched, from the home screen.
 *
 * The whole point of the widget: one tap, no app. It goes through the same
 * repository the screens use, so it reaches the server when there is signal and
 * joins the replay queue when there is not. What the row shows meanwhile is
 * [WidgetTicks]' part.
 *
 * `ActionCallback` runs in the app's process with a suspending body, so there is
 * no need for a service, a worker or a broadcast of our own.
 */
class MarkWatchedAction : ActionCallback {

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val tapped = parameters.tapped() ?: return
        context.widgetDependencies().widgets().ticks.tick(tapped)
    }

    companion object {
        /**
         * Both ids, because the queue needs them both.
         *
         * The episode is what gets marked; the title is what the pending entry
         * is collapsed on, so two taps on the same series leave one entry
         * rather than two.
         */
        fun parameters(entry: UpNextWidgetEntry, order: List<Long>) = actionParametersOf(
            EpisodeId to entry.episodeId,
            TitleId to entry.titleId,
            Order to order.joinToString(","),
        )
    }
}

/**
 * Takes back the mark a row still speaks of (#417).
 *
 * The history entry travels with the button: should the app's process have
 * ended since the row was drawn, the tap still means that one viewing.
 */
class UndoMarkAction : ActionCallback {

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val tapped = parameters.tapped() ?: return
        val eventId = parameters[EventId] ?: return
        context.widgetDependencies().widgets().ticks.undo(tapped, eventId)
    }

    companion object {
        fun parameters(entry: UpNextWidgetEntry, eventId: Long) = actionParametersOf(
            EpisodeId to entry.episodeId,
            TitleId to entry.titleId,
            EventId to eventId,
        )
    }
}

/**
 * A button with nothing to do at the moment. Without an action of its own the
 * tap would fall through to the widget and open the first row's series.
 */
class NothingToDoAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) = Unit
}

private val EpisodeId = ActionParameters.Key<Long>("episodeId")
private val TitleId = ActionParameters.Key<Long>("titleId")
private val EventId = ActionParameters.Key<Long>("eventId")

/** The series on the widget, top to bottom; as text, which compares by content. */
private val Order = ActionParameters.Key<String>("order")

private fun ActionParameters.tapped(): WidgetTicks.Tapped? {
    return WidgetTicks.Tapped(
        titleId = this[TitleId] ?: return null,
        episodeId = this[EpisodeId] ?: return null,
        order = this[Order].orEmpty().split(",").mapNotNull { it.toLongOrNull() },
    )
}
