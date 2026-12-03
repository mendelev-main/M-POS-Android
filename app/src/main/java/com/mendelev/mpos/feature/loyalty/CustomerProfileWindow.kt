package com.mendelev.mpos.feature.loyalty

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import com.mendelev.mpos.domain.workspace.CurrentCart

/** Customer actions and entitlements are unchanged; shared modern profile appearance. */
@Composable internal fun CustomerProfileWindow(profile: LoyaltySelection,cart: CurrentCart,loading: Boolean,busy: Boolean,error: String?,
    onClose: ()->Unit,notice: TransientNotice?=null,onChange: ()->Unit,onDone: ()->Unit,onRemove: ()->Unit,onRetry: ()->Unit,onEnroll: ()->Unit,
    onGift: (String,Boolean)->Unit,onTelegram: ()->Unit) {
    val locked=busy || loading
    val telegram=Regex("[A-Za-z][A-Za-z0-9_]{3,31}").matches(profile.customer.username.removePrefix("@"))
    MposDialog("",onClose,closable=!locked,maxWidth=720.dp,contentPadding=24.dp,spacing=18.dp,notice=notice,header={
        Box(Modifier.weight(1f).padding(end=12.dp)) {CustomerIdentityHeading(profile.customer)}
        MposCloseButton(onClose,!locked,Modifier.align(Alignment.Top))
    }) {
        Column(Modifier.weight(1f,fill=false).fillMaxWidth().verticalScroll(rememberScrollState()).testTag("loyaltyCustomerWindow"),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            CustomerSection {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text(if(telegram) "@"+profile.customer.username.removePrefix("@") else "Telegram не привязан",Modifier.weight(1f),fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    CustomerAction("Telegram",onTelegram,enabled=telegram && !locked,style=ActionStyle.Secondary)
                }
            }
            when {
                loading->CustomerProfileState("Загружаем программы","Данные клиента обновляются…")
                error!=null->CustomerProfileState("Не удалось загрузить программы","Проверьте интернет и повторите.",true) {
                    CustomerAction("Повторить",onRetry,enabled=!locked,style=ActionStyle.Secondary,modifier=Modifier.testTag("customerProfileRetry"))
                }
                !profile.customer.active->CustomerProfileState("Участие в лояльности не оформлено","Начисления и подарки недоступны до получения согласия.") {
                    CustomerAction("Оформить участие на кассе",onEnroll,enabled=!locked,modifier=Modifier.testTag("loyaltyEnroll"))
                }
                profile.programs.isEmpty()->Text("Для клиента пока нет активных программ.",fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                else->profile.programs.forEach {program->
                    val available=program.rewards>0
                    val selected=program.id in profile.selected
                    val applied=if(selected) runCatching {LoyaltyRules.allocation(cart.copy(loyalty=profile),cart.lines.mapNotNull {l->l.discount?.let {l.id to it}}.toMap()).gifts.any {it.programId==program.id}}.getOrDefault(false) else false
                    val ink=if(available) MaterialTheme.colorScheme.primary else if(isMposDarkTheme()) Color(0xFFE9A94F) else Color(0xFFB76315)
                    CustomerSection(Modifier.testTag("customerProgram:${program.id}")) {
                            CustomerProgramOverview(program)
                            if(available) {
                                CustomerAction(if(selected) "Не использовать" else "Использовать",{onGift(program.id,!selected)},
                                    Modifier.fillMaxWidth().testTag("loyaltyGift:${program.id}"),enabled=!locked,
                                    style=if(selected) ActionStyle.Secondary else ActionStyle.Primary)
                                if(selected) Text(if(applied) "Подарок применён к этому заказу." else "Добавьте в заказ товар, участвующий в акции.",
                                    fontSize=12.sp,lineHeight=18.sp,color=ink)
                            }
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val remove:@Composable (Modifier)->Unit={modifier->CustomerAction("Убрать клиента",onRemove,modifier.testTag("customerRemove"),!locked,ActionStyle.Danger)}
            val change:@Composable (Modifier)->Unit={modifier->CustomerAction("Сменить клиента",onChange,modifier,!locked,ActionStyle.Secondary)}
            val done:@Composable (Modifier)->Unit={modifier->CustomerAction("Готово",onDone,modifier.testTag("customerDone"),!locked && (error==null || profile.selected.isEmpty()))}
            if(maxWidth>=560.dp) Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {remove(Modifier.weight(1f));change(Modifier.weight(1f));done(Modifier.weight(1f))}
            else Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {change(Modifier.weight(1f));done(Modifier.weight(1f))}
                remove(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable private fun CustomerProfileState(title: String,detail: String,isError: Boolean=false,action: (@Composable ColumnScope.()->Unit)?=null) {
    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(14.dp),border=BorderStroke(1.dp,if(isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline),color=MaterialTheme.colorScheme.background) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Text(title,fontSize=14.sp,fontWeight=FontWeight.Bold)
            Text(detail,fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            action?.invoke(this)
        }
    }
}


// Presentation only: the gift entitlement still comes from the verified profile.
internal fun loyaltyProgramProgress(program: LoyaltyProgram): Float {
    if(program.rewards>0) return 1f
    if(program.required<=0) return 0f
    return (program.progress.toBigDecimalOrNull() ?: java.math.BigDecimal.ZERO)
        .divide(java.math.BigDecimal(program.required),6,java.math.RoundingMode.HALF_UP).toFloat().coerceIn(0f,1f)
}
