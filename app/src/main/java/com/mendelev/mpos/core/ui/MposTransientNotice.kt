package com.mendelev.mpos.core.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

@Composable
private fun MposTransientNotice(notice: TransientNotice) {
    val dark=isMposDarkTheme()
    val (background,ink,border)=when {
        notice.isError && dark -> Triple(Color(0xFF4B262A),Color(0xFFFFD0CE),Color(0xFFE07577))
        notice.isError -> Triple(Color(0xFFFDE9E8),Color(0xFFA12128),Color(0xFFE8999D))
        dark -> Triple(Color(0xFF193E32),Color(0xFFB8F5D6),Color(0xFF3CA982))
        else -> Triple(Color(0xFFE2F5E9),Color(0xFF116844),Color(0xFF79C6A0))
    }
    Surface(Modifier.widthIn(max=480.dp).testTag("transientNotice").semantics {
        liveRegion=if(notice.isError) LiveRegionMode.Assertive else LiveRegionMode.Polite
    },shape=RoundedCornerShape(24.dp),color=background,contentColor=ink,
        border=BorderStroke(1.dp,border),shadowElevation=3.dp) {
        Row(Modifier.heightIn(min=42.dp).padding(horizontal=13.dp,vertical=8.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
            Surface(Modifier.size(22.dp),shape=CircleShape,color=Color.Transparent,
                border=BorderStroke(1.dp,border)) {
                Box(contentAlignment=Alignment.Center) {
                    if(notice.isError) {
                        Text("!",modifier=Modifier.clearAndSetSemantics {},
                            color=ink,fontWeight=FontWeight.Bold)
                    } else {
                        MposPosIcon("check",Modifier.size(16.dp),tint=ink)
                    }
                }
            }
            Text(notice.message,style=MaterialTheme.typography.bodyMedium,fontWeight=FontWeight.SemiBold)
        }
    }
}

/** The overlay stays out of the parent layout and keeps its content through the exit animation. */
@Composable
fun BoxScope.MposTopNotice(notice: TransientNotice?,insideDialog: Boolean=false) {
    val top=if(!insideDialog && LocalMposTopNavigation.current!=null) 68.dp else 0.dp
    var previous by remember { mutableStateOf<TransientNotice?>(null) }
    SideEffect { if(notice!=null) previous=notice }
    Box(Modifier.align(Alignment.TopCenter).zIndex(1f).padding(top=top).clipToBounds()) {
        AnimatedVisibility(notice!=null,
            enter=slideInVertically(tween(TransientMessages.ENTER_MS,easing=FastOutSlowInEasing)){ -it }+
                fadeIn(tween(TransientMessages.ENTER_MS)),
            exit=slideOutVertically(tween(TransientMessages.EXIT_MS,easing=FastOutSlowInEasing)){ -it }+
                fadeOut(tween(TransientMessages.EXIT_MS))) {
            (notice ?: previous)?.let {
                Box(Modifier.padding(top=8.dp,start=12.dp,end=12.dp)) { MposTransientNotice(it) }
            }
        }
    }
}
