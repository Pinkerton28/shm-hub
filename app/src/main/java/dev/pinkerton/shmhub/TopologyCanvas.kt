package dev.pinkerton.shmhub

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import kotlin.math.*

internal fun topologyColor(kind:String) = when (kind) {
    "event","handler" -> Color(0xFFF59E0B)
    "category","match" -> Color(0xFFA855F7)
    "group","route" -> Color(0xFF14B8A6)
    "server" -> Color(0xFF0D9488)
    "bot" -> Color(0xFF3B82F6)
    "entry","public" -> Color(0xFFFB7185)
    else -> Color(0xFF8496BA)
}

internal class DiagramCamera(private val density:Float) {
    var size by mutableStateOf(IntSize.Zero)
    var scale by mutableFloatStateOf(density)
    var origin by mutableStateOf(Offset.Zero)
    val percent get() = (100*scale/density).roundToInt()
    private val middle get() = Offset(size.width/2f,size.height/2f)
    fun zoom(factor:Float,pivot:Offset=middle,pan:Offset=Offset.Zero) {
        val next = (scale*factor).coerceIn(.005f*density,3f*density)
        origin = pivot + pan - (pivot-origin)*(next/scale)
        scale = next
    }
    fun fit(points:Collection<NodePosition>,focus:Boolean=false) {
        if (points.isEmpty() || size.width==0 || size.height==0) return
        val left=points.minOf { it.x }
        val right=points.maxOf { it.x } + nodeWidth
        val top=points.minOf { it.y }
        val bottom=points.maxOf { it.y } + nodeHeight
        val fit = min(size.width/(right-left+38),size.height/(bottom-top+38))
        scale = if (focus) min(fit,density) else min(fit,1.15f*density)
        origin = middle - Offset((left+right)/2,(top+bottom)/2)*scale
    }
}

private fun Paint.fitText(text:String,width:Float):String {
    val clean = text.replace('\n',' ')
    val count = breakText(clean,true,width,null)
    return if (count==clean.length) clean else clean.take((count-1).coerceAtLeast(0))+"…"
}

@Composable
internal fun DiagramCanvas(graph:TopologyGraph,visible:Set<String>,positions:Map<String,NodePosition>,
                           selected:String?,hits:Set<String>,camera:DiagramCamera,modifier:Modifier,
                           select:(String?)->Unit,move:(String,NodePosition)->Unit) {
    val surface = colors.surface.toArgb()
    val ink = colors.onSurface.toArgb()
    val muted = colors.onSurfaceVariant.toArgb()
    val accent = colors.primary.toArgb()
    val background = colors.surfaceVariant.copy(alpha=.36f).toArgb()
    val dot = colors.onSurface.copy(alpha=.08f).toArgb()
    val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG) }
    val lines = remember(visible,graph) { graph.edges.filter { it.from in visible && it.to in visible } }
    val chain = remember(selected,visible,graph) { selected?.let { graph.chain(it,visible) } }
    val onMove by rememberUpdatedState(move)
    val onSelect by rememberUpdatedState(select)
    val current by rememberUpdatedState(positions)
    val density = LocalDensity.current.density
    Canvas(modifier.onSizeChanged { camera.size=it }
        .semantics { contentDescription="Граф топологии, узлов: ${visible.size}. Для навигации доступен список." }
        .pointerInput(graph,visible,camera) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val world = (down.position-camera.origin)/camera.scale
                val id = visible.lastOrNull { key ->
                    val p = current[key] ?: return@lastOrNull false
                    world.x-p.x in 0f..nodeWidth && world.y-p.y in 0f..nodeHeight
                }
                var drag = false
                var multi = false
                var moved = Offset.Zero
                do {
                    val event = awaitPointerEvent()
                    if (event.changes.any { it.isConsumed }) { drag=true; break }
                    if (event.changes.count { it.pressed } > 1) multi=true
                    val pan = event.calculatePan()
                    moved += pan
                    if (multi || moved.getDistance()>viewConfiguration.touchSlop) drag=true
                    if (drag && event.changes.any { it.pressed }) {
                        if (id!=null && !multi) {
                            current[id]?.let { p ->
                                onMove(id,NodePosition(p.x+pan.x/camera.scale,p.y+pan.y/camera.scale))
                            }
                        } else {
                            val pivot=event.calculateCentroid(useCurrent=false)
                            if (pivot.x.isFinite() && pivot.y.isFinite()) camera.zoom(event.calculateZoom(),pivot,pan)
                        }
                        event.changes.forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
                if (!drag) onSelect(id)
            }
        }) {
        val canvas = drawContext.canvas.nativeCanvas
        canvas.save()
        canvas.clipRect(0f,0f,size.width,size.height)
        canvas.drawColor(background)
        val step=24f*density
        paint.style=Paint.Style.FILL
        paint.color=dot
        var gx=camera.origin.x%step
        while (gx<size.width) {
            var gy=camera.origin.y%step
            while (gy<size.height) { canvas.drawCircle(gx,gy,density,paint); gy+=step }
            gx+=step
        }
        canvas.translate(camera.origin.x,camera.origin.y)
        canvas.scale(camera.scale,camera.scale)
        for (edge in lines) {
            val a=positions[edge.from] ?: continue
            val b=positions[edge.to] ?: continue
            val dx=b.x-a.x
            val dy=b.y-a.y
            val horizontal=abs(dx)>nodeWidth*.7f
            val dir=if ((if (horizontal) dx else dy)>=0) 1f else -1f
            val ux=if(horizontal) dir else 0f
            val uy=if(horizontal) 0f else dir
            val x=a.x+nodeWidth*(1+ux)/2
            val y=a.y+nodeHeight*(1+uy)/2
            val tx=b.x+nodeWidth*(1-ux)/2
            val ty=b.y+nodeHeight*(1-uy)/2
            val highlighted=chain!=null && edge.from in chain && edge.to in chain
            paint.color=topologyColor(edge.kind).toArgb()
            paint.alpha=if (highlighted) 255 else if (chain==null) 158 else 35
            paint.style=Paint.Style.STROKE
            paint.strokeWidth=if (highlighted) 4f else 2f
            val curve=android.graphics.Path()
            curve.moveTo(x,y)
            val bend=max(24f,abs((tx-x)*ux+(ty-y)*uy)*.48f)
            curve.cubicTo(x+ux*bend,y+uy*bend,tx-ux*bend,ty-uy*bend,tx,ty)
            curve.lineTo(tx-ux*11-uy*6,ty-uy*11+ux*6)
            curve.moveTo(tx,ty)
            curve.lineTo(tx-ux*11+uy*6,ty-uy*11-ux*6)
            canvas.drawPath(curve,paint)
        }
        val textVisible = camera.scale/density>.30f
        for (uid in visible) {
            val n=graph.nodes.getValue(uid)
            val p=positions[uid] ?: continue
            val x=p.x
            val y=p.y
            val tint=topologyColor(n.type).toArgb()
            val active = selected==uid || uid in hits
            val dim = chain!=null && uid !in chain && !active
            canvas.save()
            canvas.translate(x,y)
            paint.style=Paint.Style.FILL
            paint.color=if (textVisible) surface else tint
            paint.alpha=if(dim) 92 else 255
            canvas.drawRoundRect(0f,0f,nodeWidth,nodeHeight,13f,13f,paint)
            paint.style=Paint.Style.STROKE
            paint.color=if (active) accent else tint
            paint.alpha=if(dim) 56 else 255
            paint.strokeWidth=if(active) 5f else 1.8f
            canvas.drawRoundRect(0f,0f,nodeWidth,nodeHeight,13f,13f,paint)
            paint.style=Paint.Style.FILL
            if (textVisible) {
                canvas.drawCircle(17f,19f,5f,paint)
                paint.typeface=Typeface.DEFAULT
                paint.textSize=13f
                paint.color=muted
                paint.alpha=if(dim) 95 else 255
                canvas.drawText(paint.fitText(joinInfo(n.label,n.badge),204f),29f,24f,paint)
                canvas.drawText(paint.fitText(n.subtitle,218f),14f,78f,paint)
                paint.color=ink
                paint.alpha=if(dim) 95 else 255
                paint.textSize=17f
                paint.typeface=Typeface.DEFAULT_BOLD
                canvas.drawText(paint.fitText(n.title,218f),14f,53f,paint)
            }
            canvas.restore()
        }
        canvas.restore()
    }
}
