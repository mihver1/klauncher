package dev.klauncher

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.klauncher.weather.Conditions
import kotlin.math.cos
import kotlin.math.sin

internal val Conditions.degrees get() = "${temperature}°".replace('-', '−')

internal fun description(code: Int?) = when (code) {
    0 -> "Ясно"
    1 -> "Малооблачно"
    2 -> "Переменная облачность"
    3 -> "Пасмурно"
    45, 48 -> "Туман"
    in 51..55 -> "Морось"
    56, 57, 66, 67 -> "Ледяной дождь"
    in 61..65 -> "Дождь"
    in 71..77, 85, 86 -> "Снег"
    in 80..82 -> "Ливень"
    in 95..99 -> "Гроза"
    else -> "Погода"
}

@Composable
internal fun WeatherBadge(ui: Launcher, data: Conditions?) {
    val weather = ui.weather
    val text = when {
        weather.city == null -> "Погода"
        data != null -> data.degrees
        weather.refreshing -> "…"
        else -> "—°"
    }
    Row(Modifier.clickable { ui.showPreferences(Section.WEATHER) }
        .heightIn(min = 154.u).padding(start = 24.u), verticalAlignment = Alignment.CenterVertically) {
        WeatherGlyph(data, Modifier.size(85.u))
        Spacer(Modifier.width(22.u))
        Label(text, if (weather.city == null) 57 else 90, color = if (weather.stale) Soft else White, spacing = -2f)
    }
}

/** Stroke icons on a 64-unit grid, independent of the device emoji font. */
@Composable
internal fun WeatherGlyph(data: Conditions?, modifier: Modifier) {
    val code = data?.code
    val tint = Accent
    Canvas(modifier.semantics { contentDescription = description(code) }) {
        scale(size.minDimension / 64f, pivot = Offset.Zero) {
            val stroke = Stroke(4.4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun line(x: Float, y: Float, x2: Float, y2: Float) =
                drawLine(tint, Offset(x, y), Offset(x2, y2), stroke.width, StrokeCap.Round)
            fun cloud(y: Float) {
                val path = Path().apply {
                    moveTo(18f, y)
                    cubicTo(0f, y, 0f, y - 26, 17f, y - 26)
                    cubicTo(23f, y - 45, 49f, y - 41, 49f, y - 22)
                    cubicTo(64f, y - 20, 62f, y, 48f, y)
                    close()
                }
                drawPath(path, tint, style = stroke)
            }
            when {
                (code == 0 || code == 1) && !data.isDay -> drawPath(Path().apply {
                    moveTo(35f, 6f)
                    cubicTo(18f, 23f, 37f, 49f, 57f, 38f)
                    cubicTo(49f, 69f, 5f, 62f, 7f, 31f)
                    cubicTo(8f, 17f, 19f, 6f, 35f, 6f)
                }, tint, style = stroke)
                code == 0 || code == 1 -> {
                    drawCircle(tint, 15f, Offset(32f, 32f), style = stroke)
                    repeat(8) {
                        val angle = it * Math.PI / 4
                        val x = cos(angle).toFloat()
                        val y = sin(angle).toFloat()
                        line(32 + x * 24, 32 + y * 24, 32 + x * 29, 32 + y * 29)
                    }
                }
                code == 45 || code == 48 -> {
                    line(11f, 17f, 53f, 17f)
                    line(4f, 32f, 45f, 32f)
                    line(18f, 47f, 58f, 47f)
                }
                code == null || code < 50 -> {
                    cloud(51f)
                    if (code == null) {
                        line(26f, 34f, 38f, 34f)
                        line(32f, 28f, 32f, 40f)
                    }
                }
                else -> {
                    cloud(42f)
                    when (code) {
                        in 95..99 -> {
                            line(34f, 42f, 27f, 51f)
                            line(27f, 51f, 36f, 51f)
                            line(36f, 51f, 29f, 60f)
                        }
                        in 71..77, 85, 86 -> repeat(3) {
                            drawCircle(tint, 3.2f, Offset(17f + it * 15, if (it == 1) 58f else 53f))
                        }
                        else -> repeat(3) {
                            val x = 20f + it * 15
                            line(x, 51f, x - 4f, 59f)
                        }
                    }
                }
            }
        }
    }
}
