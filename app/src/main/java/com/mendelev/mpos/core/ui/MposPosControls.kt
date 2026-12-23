package com.mendelev.mpos.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import com.mendelev.mpos.core.ui.isMposDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Explicit pinned Web POS variants; do not change generic editor/dialog controls. */
enum class PosControl { Surface, Outline, Cash, Card, Delete, Close, Secondary, Receiving, Warning }
@Composable fun MposPosControl(label: String,onClick: ()->Unit,modifier: Modifier=Modifier,enabled: Boolean=true,
    kind: PosControl=PosControl.Surface,height: Dp=46.dp,radius: Dp=12.dp,fontSize: Float=14f,icon: String?=null,horizontalPadding: Dp=14.dp,retainingAppearance: Boolean=false,singleLine: Boolean=false) {
    val c=MaterialTheme.colorScheme
    val background=when(kind) {
        PosControl.Warning->if(isMposDarkTheme()) Color(0xFF3A3022) else Color(0xFFFFF4E9)
        PosControl.Receiving->if(isMposDarkTheme()) Color(0xFF695015) else Color(0xFFFFE08A)
        PosControl.Cash->c.primary
        PosControl.Card->if(isMposDarkTheme()) Color(0xFF10131A) else Color(0xFF22273A)
        PosControl.Delete->c.errorContainer
        PosControl.Close,PosControl.Outline,PosControl.Secondary->c.background
        else->c.surface
    }
    val ink=when(kind) {PosControl.Warning->if(isMposDarkTheme()) Color(0xFFE9C989) else Color(0xFF8A5A17);PosControl.Receiving->if(isMposDarkTheme()) Color(0xFFFFE9AA) else Color(0xFF6B5200);PosControl.Cash->c.onPrimary;PosControl.Card->Color.White;PosControl.Delete->c.error;PosControl.Close->c.onSurfaceVariant;else->c.onSurface}
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
    Surface(onClick=onClick,enabled=enabled,modifier=modifier.heightIn(min=height),shape=RoundedCornerShape(radius),
        color=background,contentColor=ink.copy(alpha=if(enabled || retainingAppearance) 1f else .45f),
        border=if(kind in listOf(PosControl.Cash,PosControl.Card,PosControl.Secondary)) null else BorderStroke(1.dp,if(kind==PosControl.Warning) {if(isMposDarkTheme()) Color(0xFF5A4A30) else Color(0xFFF5DCB8)} else if(kind==PosControl.Receiving) {if(isMposDarkTheme()) Color(0xFFAA8434) else Color(0xFFE4BE45)} else if(kind==PosControl.Delete) c.error else c.outline)) {
        Row(Modifier.padding(horizontal=if(label.isEmpty()) 0.dp else horizontalPadding),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center) {
            if(icon!=null) {MposPosIcon(icon,Modifier.size(if(kind==PosControl.Close) 22.dp else if(kind==PosControl.Delete) 18.dp else 20.dp));if(label.isNotEmpty()) Spacer(Modifier.width(8.dp))}
            if(label.isNotEmpty()) Text(label,maxLines=if(singleLine) 1 else Int.MAX_VALUE,softWrap=!singleLine,fontSize=fontSize.sp,fontWeight=if(kind==PosControl.Cash || kind==PosControl.Card || kind==PosControl.Secondary || label=="Разделить") FontWeight.Bold else FontWeight.ExtraBold)
        }
    }
    }
}

/** Paths are copied from pinned pos.html / parked-orders.js, in a 24×24 viewport. */
@Composable fun MposPosIcon(name: String,modifier: Modifier=Modifier,tint: Color?=null) {
    val ink=tint ?: when(name) {"close","delete"->MaterialTheme.colorScheme.error;"add"->MaterialTheme.colorScheme.primary;else->LocalContentColor.current}
    val path=when(name) {
        "package"->"M3 7L12 2L21 7V17L12 22L3 17ZM3 7L12 12L21 7M12 12V22M7.5 4.5L16.5 9.5"
        "backup"->"M3 4H21V9H3ZM5 9V21H19V9M9 13H15M12 12V18M9 15L12 18L15 15"
        "discount"->"M4 4H20V20H4ZM8 16L16 8M8 8H8.01M16 16H16.01"
        "receipt-label"->"M3 3H12L22 13L13 22L3 12ZM7 7H7.01"

        "settings"->"M9.7 3.4h4.6l.6 2.1c.5.2 1 .5 1.4.8l2.1-.6 2.3 4-1.5 1.5v1.6l1.5 1.5-2.3 4-2.1-.6c-.4.3-.9.6-1.4.8l-.6 2.1H9.7l-.6-2.1c-.5-.2-1-.5-1.4-.8l-2.1.6-2.3-4 1.5-1.5v-1.6L3.3 9.7l2.3-4 2.1.6c.4-.3.9-.6 1.4-.8l.6-2.1ZM14.6 12a2.6 2.6 0 1 1-5.2 0a2.6 2.6 0 1 1 5.2 0Z"
        "workspace-grid"->"M3 3H10V10H3ZM14 3H21V10H14ZM3 14H10V21H3ZM14 14H21V21H14Z"
        "phone"->"M22 16.92V20A2 2 0 0 1 19.82 22A19.79 19.79 0 0 1 11.19 18.93A19.5 19.5 0 0 1 5.19 12.93A19.79 19.79 0 0 1 2.1 4.18A2 2 0 0 1 4.09 2H7.09A2 2 0 0 1 9.09 3.72C9.22 4.68 9.45 5.62 9.78 6.52A2 2 0 0 1 9.33 8.63L8.06 9.9A16 16 0 0 0 14.06 15.9L15.33 14.63A2 2 0 0 1 17.44 14.18C18.34 14.51 19.28 14.74 20.24 14.87A2 2 0 0 1 22 16.92Z"
        "location"->"M21 10C21 17 12 22 12 22C12 22 3 17 3 10A9 9 0 1 1 21 10ZM15 10A3 3 0 1 1 9 10A3 3 0 1 1 15 10"
        "comment"->"M21 11.5A8.38 8.38 0 0 1 20.1 15.3A8.5 8.5 0 0 1 12.5 20A8.38 8.38 0 0 1 8.7 19.1L3 21L4.9 15.3A8.38 8.38 0 0 1 4 11.5A8.5 8.5 0 0 1 8.7 3.9A8.38 8.38 0 0 1 12.5 3H13A8.48 8.48 0 0 1 21 11V11.5Z"
        "events"->"M18 8A6 6 0 0 0 6 8C6 15 3 15 3 17H21C21 15 18 15 18 8M10 21H14"
        "customer"->"M16 7A4 4 0 1 1 8 7A4 4 0 1 1 16 7M4 21V19A6 6 0 0 1 10 13H14A6 6 0 0 1 20 19V21"
        "calendar"->"M4 5H20V21H4ZM4 10H20M8 3V7M16 3V7M8 14H10M14 14H16M8 18H10M14 18H16"
        "history"->"M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12ZM12 7V12L15 14"
        "loyalty"->"M20 8V20H4V8M2 8H22M12 8V20M12 8H7A3 3 0 1 1 10 5L12 8ZM12 8H17A3 3 0 1 0 14 5L12 8Z"
        "network"->"M8 2H16V8H8ZM2 16H10V22H2ZM14 16H22V22H14ZM12 8V12M6 16V12H18V16"
        "company"->"M4 22V4L12 2V22M12 8H20V22M2 22H22M7 7H9M7 11H9M7 15H9M16 12H17M16 16H17"
        "inventory"->"M5 4H19V22H5ZM9 2H15V6H9ZM8 12L10 14L15 9M8 18H16"
        "warehouse"->"M3 9L12 3L21 9V21H3ZM7 21V12H17V21M7 16H17M7 19H17"
        "analytics"->"M3 3V21H22M7 17V12M12 17V8M17 17V5"
        "next"->"M9 6L15 12L9 18"
        "minus"->"M5 12H19"
        "drawer"->"M3 5H21V20H3ZM3 12H21M9 16H15M7 8H9M12 8H14M17 8H17.01"
        "add"->"M12 5V19M5 12H19"
        "edit"->"M16 3L21 8L8 21H3V16L16 3ZM13 6L18 11"
        "copy"->"M8 8H21V21H8ZM16 8V3H3V16H8"
        "check"->"M5 12L10 17L20 7"
        "close"->"M6 6L18 18M18 6L6 18"
        "bill"->"M6 3H18V21L15 19L12 21L9 19L6 21ZM9 7H15M9 11H15M9 15H12"
        "printer"->"M7 8V3H17V8M7 17H4V8H20V17H17M7 14H17V21H7ZM17 11H17.01"
        "admin"->"M12 3L20 6V12C20 17 15 20 12 22C9 20 4 17 4 12V6L12 3ZM8 12L11 15L16 9"
        "sun"->"M16 12A4 4 0 1 1 8 12A4 4 0 1 1 16 12M12 2v2M12 20v2M4.93 4.93l1.42 1.42M17.65 17.65l1.42 1.42M2 12h2M20 12h2M4.93 19.07l1.42-1.42M17.65 6.35l1.42-1.42"
        "moon"->"M20.5 14.2A8.5 8.5 0 0 1 9.8 3.5 8.5 8.5 0 1 0 20.5 14.2Z"
        "send"->"M22 2L9 15M22 2L15 22L11 13L2 9Z"
        "share"->"M12 16V3M7 8L12 3L17 8M5 13V21H19V13"
        "refresh"->"M3 12A9 9 0 0 1 18.36 5.64L21 8M21 3V8H16M21 12A9 9 0 0 1 5.64 18.36L3 16M8 16H3V21"
        "star"->"M12 2.8L15 9L22 10L17 14.8L18.2 22L12 18.5L5.8 22L7 14.8L2 10L9 9Z"
        "delete"->"M4 7H20M9 7V4H15V7M6 7L7 20H17L18 7M10 11V16M14 11V16"
        "takeaway"->"M6 7H18L20 21H4L6 7ZM9 8V6A3 3 0 0 1 15 6V8"
        "delivery"->"M3 6H14V18H3ZM14 10H18L21 14V18H14M9 18A2 2 0 1 1 5 18A2 2 0 1 1 9 18M20 18A2 2 0 1 1 16 18A2 2 0 1 1 20 18"
        "here"->"M5 3V9A3 3 0 0 0 11 9V3M8 3V21M19 21V3C15 5 14 10 18 12H19"
        "card"->"M6 5H18Q21 5 21 8V16Q21 19 18 19H6Q3 19 3 16V8Q3 5 6 5ZM3 10H21M7 15H10"
        else->"M4 5H20Q22 5 22 7V17Q22 19 20 19H4Q2 19 2 17V7Q2 5 4 5ZM15 12A3 3 0 1 1 9 12A3 3 0 1 1 15 12M6 9H6.01M18 15H18.01"
    }
    Canvas(modifier) {scale(size.width/24f,size.height/24f,pivot=androidx.compose.ui.geometry.Offset.Zero) {
        drawPath(PathParser().parsePathString(path).toPath(),ink,style=Stroke(if(name in setOf("close","sun","moon")) 1.8f else 1.7f,cap=StrokeCap.Round,join=StrokeJoin.Round))
    }}
}
