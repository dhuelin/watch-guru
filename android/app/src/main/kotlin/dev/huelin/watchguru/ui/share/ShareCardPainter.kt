package dev.huelin.watchguru.ui.share

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import dev.huelin.watchguru.R
import dev.huelin.watchguru.ui.components.initialsOf
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Draws a [ShareCard] as a 1080 x 1920 story image (#257), the same layout
 * as iOS's cards: 360 x 640 points at 3x.
 *
 * Plain android.graphics rather than Compose: it runs off the main thread,
 * needs no window, and gives the same pixels on every phone whatever its
 * density, font scale or light/dark setting. Always dark, so a shared card
 * looks the same to everybody who sees it.
 */
internal class ShareCardPainter(private val context: Context) {

    fun draw(card: ShareCard, posters: Map<String, Bitmap>): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        background(canvas)
        val area = RectF(PAD, PAD, WIDTH - PAD, HEIGHT - PAD - LOGO_HEIGHT - pt(8f))
        when (card) {
            is ShareCard.Stats -> stats(canvas, area, card)
            is ShareCard.Favourites -> favourites(canvas, area, card, posters)
            is ShareCard.Log -> log(canvas, area, card, posters)
            is ShareCard.MonthlyWrap -> monthlyWrap(canvas, area, card, posters)
        }
        footer(canvas)
        return bitmap
    }

    private fun background(canvas: Canvas) {
        canvas.drawColor(BACKGROUND)
        val paint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, 0f, HEIGHT / 2f,
                withAlpha(PRIMARY, 0.38f), withAlpha(BACKGROUND, 0f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT / 2f, paint)
    }

    /** The logo, and beside it where to get the app: many places take the picture without its text (#429). */
    private fun footer(canvas: Canvas) {
        val logo = BitmapFactory.decodeResource(context.resources, R.drawable.watch_guru_logo) ?: return
        val height = LOGO_HEIGHT
        val width = height * logo.width / logo.height
        val top = HEIGHT - PAD - height
        canvas.drawBitmap(logo, null, RectF(PAD, top, PAD + width, top + height), Paint(Paint.FILTER_BITMAP_FLAG))
        logo.recycle()
        val left = PAD + width + pt(12f)
        val size = pt(14f)
        // Centred on the logo; the line is as high as its font says.
        val line = textPaint(size, bold = false, SECONDARY_TEXT).fontMetrics.let { it.descent - it.ascent }
        text(
            canvas, APP_ADDRESS, left, top + (height - line) / 2, WIDTH - PAD - left, size,
            color = SECONDARY_TEXT, maxLines = 1, shrink = true,
        )
    }

    private fun stats(canvas: Canvas, area: RectF, card: ShareCard.Stats) {
        var y = area.top
        val width = area.width()
        y += text(canvas, card.label.uppercase(), area.left, y, width, pt(16f), bold = true, color = PRIMARY) + pt(14f)
        y += text(canvas, card.hero, area.left, y, width, pt(92f), bold = true, color = ON_SURFACE, maxLines = 1, shrink = true) + pt(14f)
        card.days?.let {
            y += text(canvas, it, area.left, y, width, pt(20f), bold = true, color = ON_SURFACE) + pt(14f)
        }
        y += text(canvas, card.detail, area.left, y, width, pt(16f), color = SECONDARY_TEXT)
        card.streak?.let {
            y += pt(32f)
            val size = pt(18f)
            text(canvas, "🔥", area.left, y, pt(30f), size)
            y += text(canvas, it, area.left + pt(30f), y, width - pt(30f), size, bold = true, color = ON_SURFACE)
        }
        if (card.genres.isNotEmpty()) {
            y += pt(32f)
            y += text(canvas, card.genresHeading.uppercase(), area.left, y, width, pt(14f), bold = true, color = SECONDARY_TEXT) + pt(8f)
            card.genres.take(3).forEachIndexed { index, genre ->
                text(canvas, "${index + 1}", area.left, y, pt(34f), pt(22f), bold = true, color = PRIMARY)
                y += text(canvas, genre, area.left + pt(34f), y, width - pt(34f), pt(22f), bold = true, color = ON_SURFACE, maxLines = 1) + pt(8f)
            }
        }
    }

    private fun favourites(canvas: Canvas, area: RectF, card: ShareCard.Favourites, posters: Map<String, Bitmap>) {
        var y = area.top
        y += text(canvas, card.heading, area.left, y, area.width(), pt(30f), bold = true, color = ON_SURFACE) + pt(18f)
        val cell = pt(136f)
        val gap = pt(14f)
        val left = area.centerX() - cell - gap / 2
        card.titles.take(4).forEachIndexed { index, poster ->
            val x = left + (index % 2) * (cell + gap)
            val top = y + (index / 2) * (cell * 1.5f + pt(6f) + pt(20f) + gap)
            poster(canvas, RectF(x, top, x + cell, top + cell * 1.5f), poster, posters[poster.url], pt(10f))
            text(canvas, poster.title, x, top + cell * 1.5f + pt(6f), cell, pt(14f), bold = true, color = ON_SURFACE, maxLines = 1)
        }
    }

    private fun monthlyWrap(canvas: Canvas, area: RectF, card: ShareCard.MonthlyWrap, posters: Map<String, Bitmap>) {
        var y = area.top
        val width = area.width()
        y += text(canvas, card.heading, area.left, y, width, pt(30f), bold = true, color = ON_SURFACE) + pt(14f)
        y += text(canvas, card.hero, area.left, y, width, pt(92f), bold = true, color = ON_SURFACE, maxLines = 1, shrink = true) + pt(14f)
        y += text(canvas, card.detail, area.left, y, width, pt(16f), color = SECONDARY_TEXT)
        if (card.titles.isNotEmpty()) {
            y += pt(32f)
            y += text(canvas, card.topHeading.uppercase(), area.left, y, width, pt(14f), bold = true, color = SECONDARY_TEXT) + pt(8f)
            val cell = pt(92f)
            val gap = pt(12f)
            card.titles.take(3).forEachIndexed { index, poster ->
                val x = area.left + index * (cell + gap)
                poster(canvas, RectF(x, y, x + cell, y + cell * 1.5f), poster, posters[poster.url], pt(10f))
                text(canvas, poster.title, x, y + cell * 1.5f + pt(6f), cell, pt(13f), bold = true, color = ON_SURFACE, maxLines = 2)
            }
        }
    }

    private fun log(canvas: Canvas, area: RectF, card: ShareCard.Log, posters: Map<String, Bitmap>) {
        var y = area.top
        val width = area.width()
        val posterWidth = pt(170f)
        val posterLeft = area.centerX() - posterWidth / 2
        poster(canvas, RectF(posterLeft, y, posterLeft + posterWidth, y + posterWidth * 1.5f), card.poster, posters[card.poster.url], pt(14f))
        y += posterWidth * 1.5f + pt(22f)
        y += text(canvas, card.watched.uppercase(), area.left, y, width, pt(16f), bold = true, color = PRIMARY) + pt(14f)
        y += text(canvas, card.headline, area.left, y, width, pt(28f), bold = true, color = ON_SURFACE, maxLines = 2) + pt(14f)
        card.subtitle?.let {
            y += text(canvas, it, area.left, y, width, pt(18f), bold = true, color = SECONDARY_TEXT, maxLines = 1) + pt(14f)
        }
        card.rating?.let {
            stars(canvas, area.left, y + pt(6f), it)
            y += pt(6f) + pt(28f) + pt(14f)
        }
        card.mood?.let { mood ->
            val paint = textPaint(pt(18f), bold = true, color = ON_SURFACE)
            val textWidth = min(paint.measureText(mood), width - pt(28f))
            val chip = RectF(area.left, y, area.left + textWidth + pt(28f), y + pt(40f))
            canvas.drawRoundRect(chip, chip.height() / 2, chip.height() / 2, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CARD })
            text(canvas, mood, chip.left + pt(14f), chip.top + pt(9f), textWidth + pt(2f), pt(18f), bold = true, color = ON_SURFACE, maxLines = 1)
        }
    }

    /** A poster cropped to fill its frame, or the title's initials. */
    private fun poster(canvas: Canvas, frame: RectF, poster: ShareCard.Poster, image: Bitmap?, radius: Float) {
        val clip = Path().apply { addRoundRect(frame, radius, radius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawColor(CARD)
        if (image != null) {
            val scale = max(frame.width() / image.width, frame.height() / image.height)
            val w = image.width * scale
            val h = image.height * scale
            val dst = RectF(frame.centerX() - w / 2, frame.centerY() - h / 2, frame.centerX() + w / 2, frame.centerY() + h / 2)
            canvas.drawBitmap(image, null, dst, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        } else {
            val paint = textPaint(pt(26f), bold = true, color = SECONDARY_TEXT).apply { textAlign = Paint.Align.CENTER }
            val baseline = frame.centerY() - (paint.descent() + paint.ascent()) / 2
            canvas.drawText(initialsOf(poster.title), frame.centerX(), baseline, paint)
        }
        canvas.restore()
    }

    /** Five stars for a rating out of ten, an odd number being half a star. */
    private fun stars(canvas: Canvas, left: Float, top: Float, rating: Int) {
        val size = pt(28f)
        val gap = pt(4f)
        val filled = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PRIMARY }
        val empty = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(ON_SURFACE, 0.3f)
            style = Paint.Style.STROKE
            strokeWidth = pt(2f)
            strokeJoin = Paint.Join.ROUND
        }
        for (star in 0 until 5) {
            val x = left + star * (size + gap)
            val path = starPath(x + size / 2, top + size / 2, size / 2)
            val value = rating - star * 2
            canvas.drawPath(path, empty)
            when {
                value >= 2 -> canvas.drawPath(path, filled)
                value == 1 -> {
                    canvas.save()
                    canvas.clipRect(x, top, x + size / 2, top + size)
                    canvas.drawPath(path, filled)
                    canvas.restore()
                }
            }
        }
    }

    private fun starPath(cx: Float, cy: Float, radius: Float): Path = Path().apply {
        val inner = radius * 0.45f
        for (i in 0 until 10) {
            val r = if (i % 2 == 0) radius else inner
            val angle = Math.toRadians(-90.0 + i * 36.0)
            val px = cx + (r * cos(angle)).toFloat()
            val py = cy + (r * sin(angle)).toFloat()
            if (i == 0) moveTo(px, py) else lineTo(px, py)
        }
        close()
    }

    /** Draws text wrapped to [width] and returns the height it took. */
    private fun text(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        width: Float,
        size: Float,
        bold: Boolean = false,
        color: Int = ON_SURFACE,
        maxLines: Int = 3,
        shrink: Boolean = false,
    ): Float {
        val paint = textPaint(size, bold, color)
        if (shrink) {
            // One line that never cuts the figure: smaller until it fits, down to half.
            while (paint.measureText(text) > width && paint.textSize > size / 2) paint.textSize -= pt(2f)
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, max(1, width.toInt()))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
        return layout.height.toFloat()
    }

    private fun textPaint(size: Float, bold: Boolean, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = if (bold) Typeface.create(Typeface.DEFAULT, Typeface.BOLD) else Typeface.DEFAULT
    }

    internal companion object {
        const val WIDTH = 1080
        const val HEIGHT = 1920
        private const val SCALE = 3f
        private fun pt(value: Float) = value * SCALE
        private val PAD = pt(28f)
        private val LOGO_HEIGHT = pt(40f)

        // The dark theme's colours (Theme.kt), fixed so the card never follows the phone.
        private const val BACKGROUND = 0xFF110F15.toInt()
        private const val PRIMARY = 0xFFCCB7FF.toInt()
        private const val ON_SURFACE = 0xFFE2E2E4.toInt()
        private const val SECONDARY_TEXT = 0xFFC7C5CF.toInt()
        private const val CARD = 0xFF2B2930.toInt()

        private fun withAlpha(color: Int, alpha: Float): Int =
            (color and 0x00FFFFFF) or ((alpha * 255).toInt() shl 24)
    }
}
