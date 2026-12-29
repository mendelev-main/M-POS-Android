package com.mendelev.mpos.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import com.mendelev.mpos.core.ui.isMposDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Shared POS navigation; route callbacks never execute financial commands. */
data class MposTopNavigation(
    val route: String,
    val shiftOpen: Boolean,
    val shiftLoading: Boolean = false,
    val shiftUnavailable: Boolean = false,
    val shiftPending: Boolean = false,
    val shiftName: String = "Локальный владелец",
    val inventoryReminder: Boolean=false,
    val adminActive: Boolean=false,
    val eventsCount: Int=0,
    val updateAvailable: Boolean=false,
    val siteEnabled: Boolean=true,
    val navigate: (String) -> Unit,
)
val LocalMposTopNavigation = staticCompositionLocalOf<MposTopNavigation?> { null }
private val destinations = listOf(
    "purchaseOrders" to "Поставки", "history" to "Чеки",

)

// Approved «Отдельные капсулы»: fixed chrome palette, independent of feature themes.
private val topInk=Color(0xFFF4F6FA)
private val topMuted=Color(0xFFB5BAC5)
private val topGreen=Color(0xFF55D5A7)
private val topRed=Color(0xFFFF7D73)
private val topShape=androidx.compose.foundation.shape.RoundedCornerShape(14.dp)

@Composable
fun MposTopBar(navigation: MposTopNavigation, enabled: Boolean = true) {
    val allowed=enabled && !navigation.shiftPending
    val dark=isMposDarkTheme()
    val navy=if(dark) Color(0xFF10131A) else Color(0xFF22273A)
    val surface=if(dark) Color(0xFF222631) else Color(0xFF353B4C)
    val edge=if(dark) Color(0xFF353B49) else Color(0xFF53596A)
    BoxWithConstraints(Modifier.fillMaxWidth().background(navy).testTag("mposTopBar").semantics {testTagsAsResourceId=true}) {
        val compact=maxWidth<=700.dp
        Row(Modifier.horizontalScroll(rememberScrollState()).widthIn(min=maxWidth)
            .padding(horizontal=if(compact) 12.dp else 16.dp,vertical=10.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            TopItem("M POS","workspace",navigation,allowed,
                selected=navigation.route in setOf("workspace","checkout"),brand=true)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                destinations.forEach {(route,label)->TopItem(label,route,navigation,allowed,
                    selected=navigation.route==route || route=="purchaseOrders" && navigation.route=="receiving")}
                if(navigation.inventoryReminder) TopItem("Инвентаризация","inventoryWork",navigation,allowed,
                    selected=navigation.route in setOf("inventory","inventoryWork","inventoryHistory"))
            }
            Spacer(Modifier.weight(1f))
            if(navigation.siteEnabled) TopItem("События","events",navigation,allowed,icon="bell",badge=navigation.eventsCount)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                val shiftLabel=when {
                    navigation.shiftLoading->"Загрузка смены"
                    navigation.shiftUnavailable->"Смена недоступна"
                    navigation.shiftOpen->shortEmployeeName(navigation.shiftName)
                    else->"Открыть смену"
                }
                TopItem(shiftLabel,"shift",navigation,allowed,shift=true,
                    surface=surface,edge=edge)
                if(navigation.adminActive) TopAction("Панель администратора","Сессия администратора активна",
                    "admin",Color(0xFF193C32),topGreen,Color(0xFF3A6958),allowed,"topNav-adminActive") {navigation.navigate("settingsAdmin")}
                if(navigation.updateAvailable) TopAction("Обновления","Доступна новая версия",
                    "refresh",Color(0xFF412825),topRed,Color(0xFF79504A),allowed,"topNav-updates") {navigation.navigate("settingsUpdates")}
                TopAction("Настройки",null,"settings",surface,topInk,
                    if(navigation.route=="settings") topMuted else edge,allowed,"topNav-settings",navigation.route=="settings") {navigation.navigate("settings")}
            }
        }
    }
}

@Composable private fun TopAction(label: String,status: String?,icon: String,background: Color,ink: Color,edge: Color,
    enabled: Boolean,tag: String,selected: Boolean=false,onClick: ()->Unit) {
    Box(Modifier.size(48.dp).clip(topShape).background(background).border(1.dp,edge,topShape)
        .clickable(enabled=enabled,role=Role.Button,onClick=onClick)
        .semantics {contentDescription=label;this.selected=selected;if(status!=null) stateDescription=status}
        .testTag(tag),contentAlignment=Alignment.Center) {
        if(icon=="settings") TopIcon(icon,ink) else MposPosIcon(icon,Modifier.size(21.dp),tint=ink)
    }
}

@Composable
private fun TopItem(label: String,route: String,nav: MposTopNavigation,enabled: Boolean,
    selected: Boolean=nav.route==route,brand: Boolean=false,icon: String?=null,
    shift: Boolean=false,surface: Color=Color.Transparent,edge: Color=Color.Transparent,badge: Int=0) {
    val inventory=route in setOf("inventory","inventoryWork")
    val ink=if(inventory) Color(0xFFE9C989) else if(selected || shift || brand) topInk else topMuted
    val background=when {inventory->Color(0xFF3A3022);shift->surface;selected->Color.White.copy(alpha=.086f);else->Color.Transparent}
    val chromeEdge=if(isMposDarkTheme()) Color(0xFF353B49) else Color(0xFF53596A)
    val outline=when {inventory->Color(0xFF69583A);selected->Color(0xFF7C8596);edge!=Color.Transparent->edge;else->chromeEdge}
    val leadingIcon = icon ?: when (route) {
        "workspace" -> "workspace-grid"
        "purchaseOrders" -> "package"
        "history" -> "receipt"
        else -> null
    }
    val minimumWidth=when(route) {"purchaseOrders"->132.dp;"workspace","history"->112.dp;else->0.dp}
    Box(Modifier.widthIn(min=minimumWidth).heightIn(min=48.dp).clip(topShape).background(background)
        .border(1.dp,outline,topShape)
        .clickable(enabled=enabled,role=Role.Tab) {nav.navigate(route)}
        .semantics {this.selected=selected}.testTag("topNav-$route"),contentAlignment=Alignment.Center) {
        Row(Modifier.testTag("topCapsule-$route").heightIn(min=48.dp)
            .padding(horizontal=16.dp,vertical=8.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
            if(shift) Canvas(Modifier.size(8.dp)) {
                val dot=if(nav.shiftLoading || nav.shiftUnavailable) topMuted else if(nav.shiftOpen) topGreen else topRed
                drawCircle(dot.copy(alpha=.11f),radius=size.minDimension/2+4.dp.toPx())
                drawCircle(dot)
            }
            if (leadingIcon != null) TopIcon(leadingIcon, ink)
            Text(label,color=ink,style=MaterialTheme.typography.bodyMedium.copy(fontSize=14.sp,lineHeight=20.sp,fontWeight=FontWeight.SemiBold),
                maxLines=1,softWrap=false,overflow=TextOverflow.Visible)
            // Count remains after the label, including all transient top-bar configurations.
            if(route=="events") MposCountBadge(badge,MposCountTone.Events,Modifier.testTag("topNav-eventsCount"))
        }
    }
}

/** Navigation icons share a 24-unit viewport and rounded strokes. */
@Composable private fun TopIcon(kind: String, ink: Color) {
    val path=remember(kind) {
        val geometry = when (kind) {
            "workspace-grid" ->
                "M4.5 3H9Q10.5 3 10.5 4.5V9Q10.5 10.5 9 10.5H4.5Q3 10.5 3 9V4.5Q3 3 4.5 3Z" +
                "M15 3H19.5Q21 3 21 4.5V9Q21 10.5 19.5 10.5H15Q13.5 10.5 13.5 9V4.5Q13.5 3 15 3Z" +
                "M4.5 13.5H9Q10.5 13.5 10.5 15V19.5Q10.5 21 9 21H4.5Q3 21 3 19.5V15Q3 13.5 4.5 13.5Z" +
                "M15 13.5H19.5Q21 13.5 21 15V19.5Q21 21 19.5 21H15Q13.5 21 13.5 19.5V15Q13.5 13.5 15 13.5Z"
            "package" ->
                "M2.5 7L12 2L21.5 7V17L12 22L2.5 17ZM2.5 7L12 12L21.5 7M12 12V22M7.25 4.5L16.75 9.5V13"
            "receipt" ->
                "M4.5 21V4Q4.5 2.5 6 2.5H18Q19.5 2.5 19.5 4V21L17 19L14.5 21L12 19L9.5 21L7 19Z" +
                "M8 7H16M8 11H16M8 15H12"
            "bell" -> "M18 8a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9M10 21h4"
            else -> "M9.7 3.4h4.6l.6 2.1c.5.2 1 .5 1.4.8l2.1-.6 2.3 4-1.5 1.5v1.6l1.5 1.5-2.3 4-2.1-.6c-.4.3-.9.6-1.4.8l-.6 2.1H9.7l-.6-2.1c-.5-.2-1-.5-1.4-.8l-2.1.6-2.3-4 1.5-1.5v-1.6L3.3 9.7l2.3-4 2.1.6c.4-.3.9-.6 1.4-.8l.6-2.1Z"
        }
        PathParser().parsePathString(geometry).toPath()
    }
    val sizeDp = if (kind == "bell" || kind == "settings") 21.dp else 22.dp
    Canvas(Modifier.size(sizeDp)) {
        val scale=size.width/24f
        with(drawContext.canvas) {
            save(); scale(scale,scale)
            val stroke=Stroke(width=if(kind=="settings") 1.8f else 1.9f,cap=StrokeCap.Round,join=StrokeJoin.Round)
            drawPath(path,ink,style=stroke)
            if(kind=="settings") drawCircle(ink,2.6f,Offset(12f,12f),style=stroke)
            restore()
        }
    }
}

private fun shortEmployeeName(name: String): String {
    val parts=name.trim().split(Regex("\\s+")).filter {it.isNotEmpty()}
    return parts.firstOrNull()?.let { surname ->
        surname + parts.drop(1).take(2).joinToString("", prefix=if(parts.size>1) " " else "") {it.first().uppercaseChar().toString()+"."}
    } ?: "Сотрудник"
}

@Composable fun PlannedModuleScreen(route: String) {
    val label=if(route=="events") "События" else destinations.firstOrNull {it.first==route}?.second ?: "M POS"
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        MposAppBar {}
        Column(Modifier.padding(24.dp), verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Text(label,style=MaterialTheme.typography.titleLarge)
            MposNotice("Раздел будет подключён на соответствующем этапе плана. Сейчас доступна навигация; данные и операции этого модуля ещё не реализованы.")
        }
    }
}
