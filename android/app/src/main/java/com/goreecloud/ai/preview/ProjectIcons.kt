package com.goreecloud.ai.preview

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** One picture a project can wear. Its shape is read only when it is first drawn. */
internal class ProjectIcon(val name: String, val label: String, val category: String, private val data: String) {
    val path: Path by lazy(LazyThreadSafetyMode.PUBLICATION) { PathParser().parsePathString(data).toPath() }
}

internal object ProjectIcons {
    @Volatile private var loaded: Map<String, ProjectIcon>? = null

    private fun map(context: Context): Map<String, ProjectIcon> = loaded ?: synchronized(this) {
        loaded ?: context.applicationContext.assets.open("project_icons.tsv").bufferedReader().useLines { lines ->
            lines.map { it.split('\t') }.filter { it.size == 4 }.map { ProjectIcon(it[0], it[1], it[2], it[3]) }.associateBy { it.name }
        }.also { loaded = it }
    }

    @Volatile private var search: IconFinder? = null
    fun finder(context: Context): IconFinder = search ?: context.applicationContext.assets.open("project_icon_words.tsv").bufferedReader().use { it.readLines() }.let { words ->
        IconFinder(map(context).values.map { IconFinder.Entry(it.name, it.label, it.category) }, words) }.also { search = it }

    fun all(context: Context): Collection<ProjectIcon> = map(context).values
    fun find(context: Context, name: String): ProjectIcon = map(context).let { it[name] ?: it.getValue("folder") }
}

internal fun DrawScope.drawIcon(icon: ProjectIcon, color: Color, at: Offset, side: Float) {
    val unit = side / 256f
    withTransform({ translate(at.x, at.y); scale(unit, unit, Offset.Zero) }) { drawPath(icon.path, color) }
}

@Composable
internal fun IconShape(icon: ProjectIcon, color: Color, size: Dp, modifier: Modifier = Modifier) =
    Canvas(modifier.size(size)) { drawIcon(icon, color, Offset.Zero, this.size.minDimension) }

/** A project's badge: its picture on its color, in the rounded diamond of the GoreeCloud AI icon. */
@Composable
internal fun Emblem(glyph: String, color: String, size: Dp, modifier: Modifier = Modifier, on: Color = palette.canvas) {
    val context = LocalContext.current
    val icon = remember(glyph) { ProjectIcons.find(context, glyph) }
    val room = remember(color) { RoomColors(RoomColors.parse(color), false) }
    val rim = room.rim(on.toArgb())
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val side = this.size.minDimension
            rotate(45f) {
                drawRoundRect(Color(room.field), Offset(side * 0.16f, side * 0.16f), Size(side * 0.68f, side * 0.68f), CornerRadius(side * 0.2f))
                if (rim != 0) drawRoundRect(Color(rim), Offset(side * 0.16f, side * 0.16f), Size(side * 0.68f, side * 0.68f), CornerRadius(side * 0.2f), Stroke(1.5.dp.toPx()))
            }
        }
        IconShape(icon, Color(room.onField), size * 0.5f)
    }
}
