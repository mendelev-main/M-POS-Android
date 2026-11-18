package com.mendelev.mpos.feature.loyalty

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mendelev.mpos.core.ui.*
import com.mendelev.mpos.domain.loyalty.*

@Composable internal fun CustomerSection(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit) {
    Surface(modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surface,border=BorderStroke(1.dp,MaterialTheme.colorScheme.outline)) {
        Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
    }
}

@Composable internal fun CustomerIdentityHeading(customer:LoyaltyCustomer) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
        Surface(Modifier.size(52.dp),shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.primaryContainer,contentColor=MaterialTheme.colorScheme.primary) {
            Box(contentAlignment=Alignment.Center) {Text(customer.name.trim().take(1).uppercase(),fontSize=22.sp,fontWeight=FontWeight.ExtraBold)}
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Text(customer.name,fontSize=18.sp,lineHeight=24.sp,fontWeight=FontWeight.Bold)
            Text(customer.phone,fontSize=14.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Same presentation in the checkout and administration; availability still comes from the server. */
@Composable internal fun CustomerProgramOverview(program:LoyaltyProgram) {
    val ready=program.rewards>0
    val ink=if(ready) MaterialTheme.colorScheme.primary else if(isMposDarkTheme()) Color(0xFFE9A94F) else Color(0xFFB76315)
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Text(program.name,Modifier.weight(1f),fontSize=16.sp,lineHeight=22.sp,fontWeight=FontWeight.Bold)
        Surface(shape=RoundedCornerShape(12.dp),color=ink.copy(alpha=.1f),contentColor=ink,border=BorderStroke(1.dp,ink.copy(alpha=.35f))) {
            Text(if(ready) "Подарков: ${program.rewards}" else "Накопление",Modifier.padding(horizontal=10.dp,vertical=6.dp),fontSize=12.sp,fontWeight=FontWeight.SemiBold)
        }
    }
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        LinearProgressIndicator(progress={loyaltyProgramProgress(program)},modifier=Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).testTag("customerProgramProgress:${program.id}"),color=ink,trackColor=ink.copy(alpha=.15f))
        Text(if(ready) "Подарок доступен" else "${program.progress.replace('.',',')} из ${program.required}",fontSize=13.sp,color=ink,fontWeight=FontWeight.SemiBold)
    }
}

@Composable internal fun CustomerAction(label:String,onClick:()->Unit,modifier:Modifier=Modifier,enabled:Boolean=true,style:ActionStyle=ActionStyle.Primary) {
    val kind=when(style) {ActionStyle.Primary->PosControl.Cash;ActionStyle.Danger->PosControl.Delete;else->PosControl.Outline}
    MposPosControl(label,onClick,modifier,enabled,kind,height=44.dp,radius=14.dp,fontSize=14f,retainingAppearance=true,singleLine=true)
}
