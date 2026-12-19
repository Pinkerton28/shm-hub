package dev.pinkerton.shmhub

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigDecimal

private val reportNotes = mapOf(
    "Выручка" to "Сумма и средний размер положительных платежей без ручных пополнений за выбранный период.",
    "Пользователи" to "Текущее состояние клиентской базы, услуг, балансов и бонусов на момент отчета.",
    "Клиенты" to "Новые, платящие и ушедшие клиенты по расчету SHM за выбранный период.",
    "Продления" to "Доля продлений и средний срок услуги по данным биллинга.",
    "Средние показатели" to "LTV показывает среднюю сумму платежей на платившего клиента за всю историю. Срок жизни клиента измеряется в месяцах.",
    "Биллинг" to "Ожидающие оплаты списания, заблокированные услуги и среднее время оплаты.",
    "Дебиторская задолженность" to "Отрицательные балансы незаблокированных клиентов. Группы определены давностью последнего входа, а не датой возникновения долга.",
    "Бонусы" to "Начисленные и потраченные бонусы, доля партнерских начислений, бонусная нагрузка в процентах от оборота и оставшийся долг."
)

@Composable
internal fun AnalyticsDashboard(data:ReadResult,position:LazyListState,open:Open) {
    val report=requireNotNull(data.analytics)
    var help by remember { mutableStateOf<Pair<String,String>?>(null) }
    val explain:(String,String)->Unit = { title,info -> help=title to info }
    val metrics=data.rows.filter { it.filter=="Сводка" }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide=maxWidth>=700.dp
        LazyColumn(Modifier.fillMaxSize(),state=position,verticalArrangement=Arrangement.spacedBy(14.dp),
            contentPadding=PaddingValues(top=8.dp,bottom=28.dp)) {
            if (data.hint.isNotBlank()) item { Caption("Обновлено: ${data.hint}") }
            for (row in report.tiles.chunked(if (wide) 4 else 2)) item {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    for (tile in row) Surface(onClick={ open(tile.route) },modifier=Modifier.weight(1f),
                        shape=RoundedCornerShape(17.dp),color=colors.surfaceVariant) {
                        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text(tile.title,Modifier.weight(1f),fontSize=13.sp,lineHeight=17.sp,color=colors.onSurfaceVariant)
                                TextButton(onClick={ explain(tile.title,tile.help) },modifier=Modifier.width(36.dp),
                                    contentPadding=PaddingValues(0.dp)) {
                                    Text("?",modifier=Modifier.semantics { contentDescription="Справка · ${tile.title}" })
                                }
                            }
                            Text(tile.value,fontWeight=FontWeight.Bold,fontSize=20.sp,lineHeight=24.sp)
                            Caption(tile.note)
                        }
                    }
                }
            }
            item {
                ChartPair(wide,{ TrendChart(report.revenue,true,explain) },{ TrendChart(report.charges,false,explain) })
            }
            item {
                ChartPair(wide,{ WeekdayChart(report.weekday,explain) },{ HorizontalChart(report.systems,true,explain,open) })
            }
            for (row in metrics.chunked(if (wide) 2 else 1)) item {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    for (metric in row) Column(Modifier.weight(1f)) {
                        ReportHeading(metric.title,reportNotes[metric.title].orEmpty(),explain)
                        Group {
                            for ((key,value) in metric.fields) FieldRow(key,value)
                            if (metric.title=="Дебиторская задолженность" && report.aging.isNotEmpty()) {
                                Item("По давности входа")
                                report.aging.forEach { (name,value) -> FieldRow(name,value) }
                            }
                        }
                    }
                }
            }
            for (rank in report.ranks) item {
                ReportHeading(rank.title,rank.help,explain)
                Group {
                    if (rank.entries.isEmpty()) Item("Нет данных")
                    rank.entries.forEachIndexed { index,entry ->
                        val title="${index+1}. ${entry.title}"
                        if (entry.route!=null) Item(title,entry.description,entry.value) { open(entry.route) }
                        else Item(title,entry.description,entry.value)
                    }
                    if (rank.title=="Топ клиентов") Item("Все клиенты") { open(profilesPage) }
                }
            }
            item {
                HorizontalChart(report.popular,false,explain,open)
                TextButton(onClick={ open(catalogPage) }) { Text("Все услуги") }
            }
            item {
                ReportHeading("Пополнение vs Списания",
                    "Разница равна пополнениям за вычетом списаний с баланса. Бонусы приведены отдельно.",explain)
                if (report.months.isEmpty()) Caption("Нет данных")
                else Surface(shape=RoundedCornerShape(16.dp),color=colors.surface) {
                    Column(Modifier.horizontalScroll(rememberScrollState())) {
                        for ((index,row) in (listOf(monthLabels)+report.months).withIndex()) {
                            Row(Modifier.background(if (index==0) colors.surfaceVariant else Color.Transparent)) {
                                row.forEachIndexed { i,cell ->
                                    Text(cell,Modifier.width(if (i==0) 105.dp else 153.dp).padding(10.dp),
                                        fontSize=14.sp,fontWeight=if (index==0) FontWeight.Bold else FontWeight.Normal)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    help?.let { (title,text) ->
        HubOverlay(title,{ help=null },bottom=true) {
            Text(text)
            TextButton(onClick={ help=null }) { Text("Закрыть") }
        }
    }
}

@Composable
private fun ChartPair(wide:Boolean,first:@Composable ()->Unit,second:@Composable ()->Unit) {
    if (wide) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f)) { first() }
        Box(Modifier.weight(1f)) { second() }
    } else Column(verticalArrangement=Arrangement.spacedBy(12.dp)) { first(); second() }
}

@Composable
private fun ReportHeading(title:String,help:String,explain:(String,String)->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f),fontSize=17.sp,lineHeight=21.sp,fontWeight=FontWeight.SemiBold)
        if (help.isNotBlank()) TextButton(onClick={ explain(title,help) },modifier=Modifier.width(44.dp),
            contentPadding=PaddingValues(0.dp)) { Text("?",modifier=Modifier.semantics { contentDescription="Справка · $title" }) }
    }
}

@Composable
private fun Plot(series:ChartSeries,explain:(String,String)->Unit,content:@Composable ColumnScope.()->Unit) {
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),color=colors.surface) {
        Column(Modifier.padding(horizontal=14.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
            ReportHeading(series.title,series.help,explain)
            if (series.points.isEmpty()) Caption("Нет данных") else content()
        }
    }
}

private fun ChartPoint.caption() = joinInfo(label,amount.rubles(),count.takeIf { it.isNotBlank() }?.let { "Операций: $it" }.orEmpty())

@Composable
private fun TrendChart(series:ChartSeries,average:Boolean,explain:(String,String)->Unit) {
    Plot(series,explain) {
        val points=series.points
        var selected by remember(series) { mutableIntStateOf(points.lastIndex) }
        val ink=if (average) Color(0xFF18A478) else Color(0xFF159AB8)
        val grid=colors.onSurfaceVariant.copy(alpha=.22f)
        val line=colors.onSurfaceVariant
        Text(points[selected].caption(),fontWeight=FontWeight.SemiBold)
        Caption(series.high.rubles())
        Canvas(Modifier.fillMaxWidth().height(150.dp).padding(horizontal=6.dp)
            .semantics { contentDescription=series.title+" · "+points[selected].caption() }
            .pointerInput(points) {
                detectTapGestures { selected=pointAt(it.x,size.width,points.size) }
            }.pointerInput(points) {
                detectHorizontalDragGestures { change,_ ->
                    change.consume()
                    selected=pointAt(change.position.x,size.width,points.size)
                }
            }) {
            fun x(i:Int)=if (points.size==1) size.width/2 else size.width*i/points.lastIndex
            fun y(v:BigDecimal)=size.height*(1-series.fraction(v))
            for (i in 0..4) {
                val yy=size.height*i/4
                drawLine(grid,Offset(0f,yy),Offset(size.width,yy),1.dp.toPx())
            }
            val stroke=Path()
            val fill=Path().apply { moveTo(x(0),y(BigDecimal.ZERO)) }
            points.forEachIndexed { i,p ->
                if (i==0) stroke.moveTo(x(i),y(p.amount)) else stroke.lineTo(x(i),y(p.amount))
                fill.lineTo(x(i),y(p.amount))
            }
            fill.lineTo(x(points.lastIndex),y(BigDecimal.ZERO))
            fill.close()
            drawPath(fill,Brush.verticalGradient(listOf(ink.copy(alpha=.25f),ink.copy(alpha=.02f))))
            if (average && series.average!=null) {
                val mid=y(series.average)
                drawLine(line,Offset(0f,mid),Offset(size.width,mid),1.dp.toPx(),pathEffect=PathEffect.dashPathEffect(floatArrayOf(12f,10f)))
            }
            drawPath(stroke,ink,style=androidx.compose.ui.graphics.drawscope.Stroke(2.5.dp.toPx(),join=StrokeJoin.Round))
            val p=Offset(x(selected),y(points[selected].amount))
            drawLine(ink.copy(alpha=.5f),Offset(p.x,0f),Offset(p.x,size.height),1.dp.toPx())
            drawCircle(ink,5.dp.toPx(),p)
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Caption(points.first().label)
            if(points.size>1) Caption(points.last().label)
        }
        if (average) Caption("Среднее: ${series.average?.rubles()}")
        if (series.low.signum()<0) Caption("Минимум: ${series.low.rubles()}")
    }
}

internal fun pointAt(x:Float,width:Int,count:Int):Int {
    require(count>0)
    return (x/width.coerceAtLeast(1)*(count-1)+.5f).toInt().coerceIn(0,count-1)
}

@Composable
private fun WeekdayChart(series:ChartSeries,explain:(String,String)->Unit) {
    Plot(series,explain) {
        var index by remember(series) { mutableIntStateOf(0) }
        val ink=colors.primary
        Text(series.points[index].caption(),fontWeight=FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            series.points.forEachIndexed { i,p ->
                Column(Modifier.weight(1f).clickable { index=i },horizontalAlignment=Alignment.CenterHorizontally) {
                    Box(Modifier.height(116.dp).fillMaxWidth(),contentAlignment=Alignment.BottomCenter) {
                        Box(Modifier.fillMaxWidth(.77f).fillMaxHeight(series.fraction(p.amount))
                            .background(ink.copy(alpha=if(i==index) 1f else .5f),RoundedCornerShape(topStart=6.dp,topEnd=6.dp)))
                    }
                    Text(listOf("Вс","Пн","Вт","Ср","Чт","Пт","Сб")[weekdays.indexOf(p.label)-1],
                        Modifier.padding(vertical=8.dp),fontSize=13.sp)
                }
            }
        }
    }
}

@Composable
private fun HorizontalChart(series:ChartSeries,money:Boolean,explain:(String,String)->Unit,open:Open) {
    Plot(series,explain) {
        for (point in series.points) Column(Modifier.fillMaxWidth().clickable(enabled=point.route!=null) {
            point.route?.let { open(it) }
        }.padding(vertical=5.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Text(point.label,Modifier.weight(1f),fontSize=14.sp,lineHeight=18.sp)
                Text(if (money) point.amount.rubles() else point.amount.toPlainString(),fontWeight=FontWeight.SemiBold)
            }
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(9.dp).background(colors.surfaceVariant,RoundedCornerShape(6.dp))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(series.fraction(point.amount)).background(colors.primary,RoundedCornerShape(6.dp)))
            }
        }
    }
}
