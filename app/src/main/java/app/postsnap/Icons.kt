package app.postsnap

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun LayoutIcon(list: Boolean) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(22.dp)) {
        val w = size.width
        if (list) repeat(3) { i ->
            val top = w*(.12f + i*.31f)
            drawRoundRect(color, Offset(w*.06f, top), Size(w*.20f, w*.16f), CornerRadius(2f))
            drawRoundRect(color, Offset(w*.35f, top), Size(w*.59f, w*.16f), CornerRadius(2f))
        } else repeat(4) { i ->
            drawRoundRect(color, Offset(w*(.06f+i%2*.49f), w*(.06f+i/2*.49f)),
                Size(w*.39f,w*.39f), CornerRadius(w*.06f))
        }
    }
}

@Composable
fun ScanIcon() {
    val color = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val w = size.width
        repeat(4) { i ->
            scale(if (i%2 == 0) 1f else -1f, if (i/2 == 0) 1f else -1f) {
                drawPath(Path().apply {
                    moveTo(w*.12f, w*.32f); lineTo(w*.12f, w*.12f); lineTo(w*.32f,w*.12f)
                }, color, style = Stroke(w*.09f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        drawLine(color, Offset(w*.1f,w*.5f),Offset(w*.9f,w*.5f),w*.09f,StrokeCap.Round)
    }
}

@Composable
fun FlashIcon(active: Boolean) = FlashIcon(if (active) FlashMode.ON else FlashMode.OFF)

@Composable
fun FlashIcon(mode: FlashMode) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val w = size.width / 24f
        when (mode) {
            FlashMode.OFF -> {
                val bolt = Path().apply {
                    moveTo(13 * w, 2 * w); lineTo(5 * w, 14 * w); lineTo(11 * w, 14 * w)
                    lineTo(10 * w, 22 * w); lineTo(19 * w, 10 * w); lineTo(12 * w, 10 * w); close()
                }
                drawPath(bolt, color, style = Stroke(1.7f * w, join = StrokeJoin.Round))
                drawLine(color, Offset(3 * w, 3 * w), Offset(21 * w, 21 * w), 2 * w, StrokeCap.Round)
            }
            FlashMode.ON -> {
                val bolt = Path().apply {
                    moveTo(13 * w, 2 * w); lineTo(5 * w, 14 * w); lineTo(11 * w, 14 * w)
                    lineTo(10 * w, 22 * w); lineTo(19 * w, 10 * w); lineTo(12 * w, 10 * w); close()
                }
                drawPath(bolt, color)
            }
            FlashMode.TORCH -> {
                // Upward light rays
                drawLine(color, Offset(12 * w, 6.2f * w), Offset(12 * w, 2.4f * w), 1.8f * w, StrokeCap.Round)
                drawLine(color, Offset(8.4f * w, 7.0f * w), Offset(6.0f * w, 4.0f * w), 1.8f * w, StrokeCap.Round)
                drawLine(color, Offset(15.6f * w, 7.0f * w), Offset(18.0f * w, 4.0f * w), 1.8f * w, StrokeCap.Round)
                // Torch head + handle
                val head = Path().apply {
                    moveTo(7.2f * w, 9.2f * w)
                    lineTo(16.8f * w, 9.2f * w)
                    lineTo(14.8f * w, 12.8f * w)
                    lineTo(9.2f * w, 12.8f * w)
                    close()
                }
                drawPath(head, color)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(9.5f * w, 12.4f * w),
                    size = Size(5.0f * w, 8.8f * w),
                    cornerRadius = CornerRadius(1.6f * w, 1.6f * w)
                )
            }
        }
    }
}

@Composable
fun CopyIcon(modifier: Modifier = Modifier.size(18.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(color, Offset(9f * w, 8f * w), Size(11f * w, 13f * w), CornerRadius(2f * w), style = stroke)
        drawPath(Path().apply {
            moveTo(6f * w, 16f * w)
            lineTo(5f * w, 16f * w)
            lineTo(5f * w, 4f * w)
            lineTo(15f * w, 4f * w)
            lineTo(15f * w, 5.5f * w)
        }, color, style = stroke)
    }
}

@Composable
fun PickTextIcon(modifier: Modifier = Modifier.size(18.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = 1.8f * w
        drawLine(color, Offset(4f * w, 6f * w), Offset(20f * w, 6f * w), stroke, StrokeCap.Round)
        drawLine(color, Offset(4f * w, 11.5f * w), Offset(15f * w, 11.5f * w), stroke, StrokeCap.Round)
        drawLine(color, Offset(4f * w, 17f * w), Offset(11f * w, 17f * w), stroke, StrokeCap.Round)
        drawRoundRect(
            color.copy(alpha = 0.28f),
            Offset(13.5f * w, 14f * w),
            Size(7.5f * w, 6f * w),
            CornerRadius(1.5f * w)
        )
        drawLine(color, Offset(15f * w, 17f * w), Offset(19.5f * w, 17f * w), stroke, StrokeCap.Round)
        drawLine(color, Offset(17.25f * w, 14.75f * w), Offset(17.25f * w, 19.25f * w), stroke, StrokeCap.Round)
    }
}

@Composable
fun OpenLinkIcon(modifier: Modifier = Modifier.size(18.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(Path().apply {
            moveTo(14f * w, 4f * w); lineTo(20f * w, 4f * w); lineTo(20f * w, 10f * w)
        }, color, style = stroke)
        drawLine(color, Offset(10f * w, 14f * w), Offset(20f * w, 4f * w), 1.8f * w, StrokeCap.Round)
        drawPath(Path().apply {
            moveTo(18f * w, 13.5f * w); lineTo(18f * w, 19f * w); lineTo(5f * w, 19f * w)
            lineTo(5f * w, 6f * w); lineTo(10.5f * w, 6f * w)
        }, color, style = stroke)
    }
}

@Composable
fun FlipCardIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(color, Offset(3.5f * w, 5.5f * w), Size(13f * w, 10f * w), CornerRadius(2f * w), style = stroke)
        drawPath(Path().apply {
            moveTo(7.5f * w, 18.5f * w)
            lineTo(18.5f * w, 18.5f * w)
            lineTo(20.5f * w, 16.5f * w)
            lineTo(20.5f * w, 9.5f * w)
        }, color, style = stroke)
    }
}

@Composable
fun RetakeCameraIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(Path().apply {
            moveTo(4f * w, 8.5f * w)
            lineTo(7.5f * w, 8.5f * w)
            lineTo(9.2f * w, 6f * w)
            lineTo(14.8f * w, 6f * w)
            lineTo(16.5f * w, 8.5f * w)
            lineTo(20f * w, 8.5f * w)
            lineTo(20f * w, 18.5f * w)
            lineTo(4f * w, 18.5f * w)
            close()
        }, color, style = stroke)
        drawCircle(color, 3f * w, Offset(12f * w, 13.5f * w), style = stroke)
    }
}

@Composable
fun SwapIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(color, Offset(4.5f * w, 8.5f * w), Offset(19.5f * w, 8.5f * w), 1.8f * w, StrokeCap.Round)
        drawPath(Path().apply {
            moveTo(15.5f * w, 5f * w); lineTo(19.5f * w, 8.5f * w); lineTo(15.5f * w, 12f * w)
        }, color, style = stroke)
        drawLine(color, Offset(19.5f * w, 15.5f * w), Offset(4.5f * w, 15.5f * w), 1.8f * w, StrokeCap.Round)
        drawPath(Path().apply {
            moveTo(8.5f * w, 12f * w); lineTo(4.5f * w, 15.5f * w); lineTo(8.5f * w, 19f * w)
        }, color, style = stroke)
    }
}

@Composable
fun UndoIcon(modifier: Modifier = Modifier.size(18.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(2f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(Path().apply {
            moveTo(9f * w, 5.5f * w)
            lineTo(4.5f * w, 10f * w)
            lineTo(9f * w, 14.5f * w)
        }, color, style = stroke)
        drawPath(Path().apply {
            moveTo(5.5f * w, 10f * w)
            lineTo(14.5f * w, 10f * w)
            cubicTo(18f * w, 10f * w, 19.5f * w, 12.2f * w, 19.5f * w, 14.8f * w)
            cubicTo(19.5f * w, 17.4f * w, 17.8f * w, 19f * w, 14.5f * w, 19f * w)
            lineTo(11f * w, 19f * w)
        }, color, style = stroke)
    }
}

@Composable
fun ImportPhotoIcon(modifier: Modifier = Modifier.size(21.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.85f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(3.5f * w, 4.5f * w),
            size = Size(17f * w, 15f * w),
            cornerRadius = CornerRadius(3f * w),
            style = stroke
        )
        drawCircle(color, 1.6f * w, Offset(8.6f * w, 9.2f * w))
        drawPath(Path().apply {
            moveTo(4.6f * w, 17.4f * w)
            lineTo(9.4f * w, 12.6f * w)
            lineTo(13f * w, 16f * w)
            lineTo(16f * w, 13.2f * w)
            lineTo(19.6f * w, 17.4f * w)
        }, color, style = stroke)
    }
}

@Composable
fun ExportIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.85f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(color, Offset(12f * w, 15f * w), Offset(12f * w, 4.5f * w), 1.85f * w, StrokeCap.Round)
        drawPath(Path().apply {
            moveTo(7.5f * w, 8.8f * w)
            lineTo(12f * w, 4.3f * w)
            lineTo(16.5f * w, 8.8f * w)
        }, color, style = stroke)
        drawPath(Path().apply {
            moveTo(5f * w, 13.5f * w)
            lineTo(5f * w, 18.5f * w)
            lineTo(19f * w, 18.5f * w)
            lineTo(19f * w, 13.5f * w)
        }, color, style = stroke)
    }
}

@Composable
fun GallerySaveIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(3.5f * w, 4.5f * w),
            size = Size(17f * w, 15f * w),
            cornerRadius = CornerRadius(2.8f * w),
            style = stroke
        )
        drawCircle(color, 1.5f * w, Offset(8.5f * w, 9.2f * w))
        drawPath(Path().apply {
            moveTo(4.6f * w, 17.2f * w)
            lineTo(9.4f * w, 12.6f * w)
            lineTo(13f * w, 16f * w)
            lineTo(16f * w, 13.2f * w)
            lineTo(19.6f * w, 17.2f * w)
        }, color, style = stroke)
    }
}

@Composable
fun ArchiveZipIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(4f * w, 4.5f * w),
            size = Size(16f * w, 15f * w),
            cornerRadius = CornerRadius(2.5f * w),
            style = stroke
        )
        drawLine(color, Offset(4.5f * w, 9f * w), Offset(19.5f * w, 9f * w), 1.6f * w)
        drawLine(color, Offset(10f * w, 13.2f * w), Offset(14f * w, 13.2f * w), 2f * w, StrokeCap.Round)
    }
}

@Composable
fun ImportBackupIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.85f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(color, Offset(12f * w, 4.5f * w), Offset(12f * w, 15f * w), 1.85f * w, StrokeCap.Round)
        drawPath(Path().apply {
            moveTo(7.5f * w, 10.7f * w)
            lineTo(12f * w, 15.2f * w)
            lineTo(16.5f * w, 10.7f * w)
        }, color, style = stroke)
        drawPath(Path().apply {
            moveTo(5f * w, 13.5f * w)
            lineTo(5f * w, 18.5f * w)
            lineTo(19f * w, 18.5f * w)
            lineTo(19f * w, 13.5f * w)
        }, color, style = stroke)
    }
}

@Composable
fun PostcardShowcaseIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.75f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(color, Offset(3.5f * w, 3.5f * w), Size(17f * w, 17f * w), CornerRadius(2.8f * w), style = stroke)
        drawRoundRect(color, Offset(6.5f * w, 6.2f * w), Size(11f * w, 5.2f * w), CornerRadius(1.2f * w), style = stroke)
        drawRoundRect(color, Offset(6.5f * w, 13.2f * w), Size(11f * w, 4.6f * w), CornerRadius(1.2f * w), style = stroke)
    }
}

@Composable
fun ShareTextIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawRoundRect(color, Offset(4f * w, 4f * w), Size(16f * w, 16f * w), CornerRadius(2.5f * w), style = stroke)
        drawLine(color, Offset(7.5f * w, 9f * w), Offset(16.5f * w, 9f * w), 1.7f * w, StrokeCap.Round)
        drawLine(color, Offset(7.5f * w, 12.5f * w), Offset(16.5f * w, 12.5f * w), 1.7f * w, StrokeCap.Round)
        drawLine(color, Offset(7.5f * w, 16f * w), Offset(13f * w, 16f * w), 1.7f * w, StrokeCap.Round)
    }
}

@Composable
fun ThemePaletteIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(Path().apply {
            moveTo(12f * w, 3.5f * w)
            cubicTo(16.8f * w, 3.5f * w, 20.5f * w, 7.2f * w, 20.5f * w, 11.8f * w)
            cubicTo(20.5f * w, 14.3f * w, 18.8f * w, 15.3f * w, 17f * w, 15.3f * w)
            lineTo(15.4f * w, 15.3f * w)
            cubicTo(14.3f * w, 15.3f * w, 13.7f * w, 16.2f * w, 14.1f * w, 17.3f * w)
            cubicTo(14.5f * w, 18.5f * w, 14.2f * w, 20.5f * w, 12f * w, 20.5f * w)
            cubicTo(7.3f * w, 20.5f * w, 3.5f * w, 16.7f * w, 3.5f * w, 12f * w)
            cubicTo(3.5f * w, 7.3f * w, 7.3f * w, 3.5f * w, 12f * w, 3.5f * w)
            close()
        }, color, style = stroke)
        drawCircle(color, 1.15f * w, Offset(8.5f * w, 10.5f * w))
        drawCircle(color, 1.15f * w, Offset(11.8f * w, 7.8f * w))
        drawCircle(color, 1.15f * w, Offset(15.6f * w, 9.8f * w))
        drawCircle(color, 1.15f * w, Offset(8.8f * w, 14.5f * w))
    }
}

@Composable
fun SystemModeIcon(modifier: Modifier = Modifier.size(16.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val r = 7.8f * w
        drawCircle(color, r, Offset(12f * w, 12f * w), style = Stroke(1.9f * w))
        drawArc(
            color = color,
            startAngle = -90f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(12f * w - r, 12f * w - r),
            size = Size(r * 2f, r * 2f)
        )
    }
}

@Composable
fun LightModeIcon(modifier: Modifier = Modifier.size(16.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val cx = 12f * w
        val cy = 12f * w
        drawCircle(color, 3.9f * w, Offset(cx, cy), style = Stroke(1.85f * w))
        for (i in 0 until 8) {
            val rad = i * PI / 4.0
            val dx = cos(rad).toFloat()
            val dy = sin(rad).toFloat()
            drawLine(
                color = color,
                start = Offset(cx + dx * 6.7f * w, cy + dy * 6.7f * w),
                end = Offset(cx + dx * 9.0f * w, cy + dy * 9.0f * w),
                strokeWidth = 1.85f * w,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
fun DarkModeIcon(modifier: Modifier = Modifier.size(16.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.85f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val rect = Rect(4f * w, 4f * w, 20f * w, 20f * w)
        drawPath(Path().apply {
            arcTo(rect, startAngleDegrees = 255f, sweepAngleDegrees = -235f, forceMoveTo = false)
            cubicTo(14.8f * w, 15.6f * w, 9.4f * w, 10.6f * w, 9.93f * w, 4.27f * w)
            close()
        }, color, style = stroke)
    }
}

@Composable
fun LibraryStackIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.8f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawLine(color, Offset(6.5f * w, 5.5f * w), Offset(17.5f * w, 5.5f * w), 1.75f * w, StrokeCap.Round)
        drawRoundRect(
            color = color,
            topLeft = Offset(3.8f * w, 8.4f * w),
            size = Size(16.4f * w, 11.6f * w),
            cornerRadius = CornerRadius(2.4f * w),
            style = stroke
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(14.3f * w, 11f * w),
            size = Size(3.1f * w, 3.1f * w),
            cornerRadius = CornerRadius(0.6f * w),
            style = Stroke(1.45f * w, join = StrokeJoin.Round)
        )
        drawLine(color, Offset(6.8f * w, 12.4f * w), Offset(11.6f * w, 12.4f * w), 1.55f * w, StrokeCap.Round)
        drawLine(color, Offset(6.8f * w, 16f * w), Offset(13.8f * w, 16f * w), 1.55f * w, StrokeCap.Round)
    }
}

@Composable
fun ClearMarksIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.85f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(Path().apply {
            moveTo(2.8f * w, 12.5f * w)
            lineTo(7.4f * w, 17.2f * w)
            lineTo(16.6f * w, 7.2f * w)
        }, color, style = stroke)
        drawPath(Path().apply {
            moveTo(10.5f * w, 14.2f * w)
            lineTo(13.4f * w, 17.2f * w)
            lineTo(21.4f * w, 7.2f * w)
        }, color, style = stroke)
    }
}

@Composable
fun UpdateCheckIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.85f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val rect = Rect(4f * w, 4f * w, 20f * w, 20f * w)
        // Clockwise arc from +35° (lower-right) sweeping 290° to -35° (upper-right = (18.55, 7.41))
        drawPath(Path().apply {
            arcTo(rect, startAngleDegrees = 35f, sweepAngleDegrees = 290f, forceMoveTo = false)
        }, color, style = stroke)
        // Arrowhead anchored precisely at the arc's upper-right tip (18.55, 7.41)
        drawPath(Path().apply {
            moveTo(18.55f * w, 4.1f * w)
            lineTo(18.55f * w, 7.41f * w)
            lineTo(15.25f * w, 7.41f * w)
        }, color, style = stroke)
        // Centered upward update arrow
        drawLine(color, Offset(12f * w, 15.6f * w), Offset(12f * w, 8.6f * w), 1.85f * w, StrokeCap.Round)
        drawPath(Path().apply {
            moveTo(9.3f * w, 11.3f * w)
            lineTo(12f * w, 8.6f * w)
            lineTo(14.7f * w, 11.3f * w)
        }, color, style = stroke)
    }
}

@Composable
fun FilterMagicIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.75f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // Three overlapping filter circles (classic photography color-filter glyph)
        drawCircle(color, 4.6f * w, Offset(12f * w, 8.2f * w), style = stroke)
        drawCircle(color, 4.6f * w, Offset(8.6f * w, 14.4f * w), style = stroke)
        drawCircle(color, 4.6f * w, Offset(15.4f * w, 14.4f * w), style = stroke)
    }
}

@Composable
fun FilterListIcon(modifier: Modifier = Modifier.size(20.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = 1.9f * w
        drawLine(color, Offset(4f * w, 7f * w), Offset(20f * w, 7f * w), stroke, StrokeCap.Round)
        drawLine(color, Offset(7f * w, 12f * w), Offset(17f * w, 12f * w), stroke, StrokeCap.Round)
        drawLine(color, Offset(10f * w, 17f * w), Offset(14f * w, 17f * w), stroke, StrokeCap.Round)
    }
}

@Composable
fun RotateRightIcon(modifier: Modifier = Modifier.size(19.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.85f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val rect = Rect(5.8f * w, 6.3f * w, 18.2f * w, 18.7f * w)
        drawPath(Path().apply {
            arcTo(rect, startAngleDegrees = 100f, sweepAngleDegrees = 215f, forceMoveTo = false)
        }, color, style = stroke)
        // Arrowhead anchored precisely at arc tip -45° = (16.384, 8.116)
        drawPath(Path().apply {
            moveTo(16.384f * w, 4.92f * w)
            lineTo(16.384f * w, 8.116f * w)
            lineTo(13.18f * w, 8.116f * w)
        }, color, style = stroke)
    }
}

@Composable
fun RotateLeftIcon(modifier: Modifier = Modifier.size(19.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.85f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val rect = Rect(5.8f * w, 6.3f * w, 18.2f * w, 18.7f * w)
        drawPath(Path().apply {
            arcTo(rect, startAngleDegrees = 80f, sweepAngleDegrees = -215f, forceMoveTo = false)
        }, color, style = stroke)
        // Arrowhead anchored precisely at arc tip -135° = (7.616, 8.116)
        drawPath(Path().apply {
            moveTo(7.616f * w, 4.92f * w)
            lineTo(7.616f * w, 8.116f * w)
            lineTo(10.82f * w, 8.116f * w)
        }, color, style = stroke)
    }
}

@Composable
fun CropEditIcon(modifier: Modifier = Modifier.size(19.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.85f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(Path().apply {
            moveTo(7f * w, 3.5f * w)
            lineTo(7f * w, 17f * w)
            lineTo(20.5f * w, 17f * w)
        }, color, style = stroke)
        drawPath(Path().apply {
            moveTo(3.5f * w, 7f * w)
            lineTo(17f * w, 7f * w)
            lineTo(17f * w, 20.5f * w)
        }, color, style = stroke)
    }
}

@Composable
fun FitScreenIcon(modifier: Modifier = Modifier.size(19.dp)) {
    val color = LocalContentColor.current
    Canvas(modifier) {
        val w = size.width / 24f
        val stroke = Stroke(1.85f * w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        // Four outer viewport corner brackets
        drawPath(Path().apply {
            moveTo(4f * w, 8.8f * w); lineTo(4f * w, 5f * w); lineTo(7.8f * w, 5f * w)
            moveTo(16.2f * w, 5f * w); lineTo(20f * w, 5f * w); lineTo(20f * w, 8.8f * w)
            moveTo(4f * w, 15.2f * w); lineTo(4f * w, 19f * w); lineTo(7.8f * w, 19f * w)
            moveTo(16.2f * w, 19f * w); lineTo(20f * w, 19f * w); lineTo(20f * w, 15.2f * w)
        }, color, style = stroke)
        // Centered card frame inside
        drawRoundRect(
            color = color,
            topLeft = Offset(8.2f * w, 9.2f * w),
            size = Size(7.6f * w, 5.6f * w),
            cornerRadius = CornerRadius(1.2f * w),
            style = stroke
        )
    }
}
