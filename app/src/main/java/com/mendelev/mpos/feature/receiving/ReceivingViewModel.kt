package com.mendelev.mpos.feature.receiving

import com.mendelev.mpos.core.access.AdminForms
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.warehouse.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

data class ReceivingUi(val snapshot: ReceivingSnapshot?=null,val form: ReceivingDraft?=null,val pending: Boolean=false,val blocked: Boolean=true,
    val unresolved: ReceivingCommand?=null,val message: String?=null,val preview: ReceivingPreview?=null,val canEdit: Boolean=false,val saving: Boolean=false,val autoError: String?=null,val suggestedAmounts: Set<String> = emptySet()) {
    val amountsToReview get()=suggestedAmounts+form?.lines.orEmpty().filter {it.scanAmountUnreviewed}.map {it.product.id}
    val saved get()=form?.let {d->snapshot?.records?.find {it.orderId==d.key}?.draft}
    val dirty get()=form!=saved
}
class ReceivingViewModel(private val access: ReceivingAccess,private val autoSaveEnabled: Boolean=true): ViewModel() {
    private val mutable=MutableStateFlow(ReceivingUi());val state=mutable.asStateFlow()
    private fun update(change: (ReceivingUi)->ReceivingUi) {mutable.update {change(it).copy(canEdit=true)}}
    private val writes=Mutex()
    private val feedback=com.mendelev.mpos.core.ui.TransientMessages(viewModelScope)
    val notices=feedback.state
    private var autoJob: Job?=null
    private var autoCommand: ReceivingCommand?=null
    private val suggestedPrices=mutableMapOf<String,java.math.BigDecimal>()
    fun scanNotice(message: String,isError: Boolean=false)=feedback.show(message,isError=isError)

    fun reviewAmount(id: String) {
        if(!available() || id !in state.value.amountsToReview) return
        update {it.copy(suggestedAmounts=it.suggestedAmounts-id,message=null)}
        if(state.value.form?.lines?.any {it.product.id==id && it.scanAmountUnreviewed}==true)
            change {d->d.copy(lines=d.lines.map {if(it.product.id==id) it.copy(scanAmountUnreviewed=false) else it})}
    }
    private fun amountsReviewed(): Boolean {
        val ui=state.value
        val review=ui.amountsToReview
        if(ui.form?.lines.orEmpty().none {it.product.id in review}) return true
        update {it.copy(preview=null,message=null)}
        feedback.show("Нужно проверить все строки сумм",isError=true)
        return false
    }
    fun amount(id: String,value: String) {
        if(!available()) return
        val before=state.value.form?.lines?.find {it.product.id==id} ?: return
        if(value==before.total) return
        suggestedPrices.remove(id)
        update {it.copy(suggestedAmounts=it.suggestedAmounts-id)}
        line(id) {it.copy(total=value,priceMode="total",unitPrice="",scanAmountUnreviewed=false)}
    }
    private suspend fun flushAuto(): Boolean = writes.withLock {
        while(true) {
            val ui=state.value;val s=ui.snapshot ?: return@withLock false
            val c=autoCommand ?: run {
                val d=ui.form ?: return@withLock true
                if(d==ui.saved) return@withLock true
                ReceivingCommand(UUID.randomUUID().toString(),s.ownerId,d.key,s.records.find {it.orderId==d.key}?.revision ?: 0,d)
            }
            autoCommand=c
            withContext(Dispatchers.IO) {access.outcome(c) ?: access.commit(c)}
            update {current->
                val record=ReceivingRecord(c.orderId,Math.addExact(c.revision,1),c.draft)
                current.copy(snapshot=current.snapshot?.let {it.copy(records=it.records.filterNot {r->r.orderId==c.orderId}+record)},autoError=null)
            }
            autoCommand=null
        }
        @Suppress("UNREACHABLE_CODE") true
    }
    private fun autosave() {
        if(!autoSaveEnabled || autoJob?.isActive==true) return
        autoJob=viewModelScope.launch {
            update {it.copy(saving=true)}
            try {flushAuto()}
            catch(e:CancellationException) {throw e}
            catch(_:Exception) {update {it.copy(autoError="Не удалось автоматически сохранить приёмку. Ввод остаётся в приложении; повторите сохранение.")}}
            finally {update {it.copy(saving=false)}}
        }
    }
    fun retryAutosave()=autosave()
    private fun afterAutosave(action: ()->Unit) {
        if(!available()) return
        update {it.copy(pending=true)}
        viewModelScope.launch {
            var done=false
            try {flushAuto();done=true}
            catch(e:CancellationException) {throw e}
            catch(_:Exception) {update {it.copy(autoError="Не удалось сохранить приёмку. Повторите сохранение.")}}
            finally {update {it.copy(pending=false)}}
            if(done) action()
        }
    }
    init {refresh()}
    private fun available()=!state.value.pending && !state.value.blocked && state.value.unresolved==null
    fun refresh() {
        if(state.value.pending || state.value.saving || state.value.unresolved!=null || state.value.dirty) return
        update {it.copy(pending=true,preview=null,message=null)}
        viewModelScope.launch {
            try {val s=withContext(Dispatchers.IO) {access.snapshot()}
                val current=state.value.form
                val saved=current?.let {d->s.records.find {r->r.orderId==d.key}?.draft}
                val next=saved?.let {synchronizeOrder(it,s)}?.let {d->d.copy(lines=d.lines.map(::editableLine))}
                update {it.copy(snapshot=s,form=next,blocked=false)}
            }
            catch(e:CancellationException) {throw e}
            catch(_:Exception) {update {it.copy(blocked=true,message="Не удалось прочитать приёмки. Данные не сброшены")}}
            finally {update {it.copy(pending=false)}}
            if(state.value.dirty && !state.value.blocked) autosave()
        }
    }
    private fun synchronizeOrder(d: ReceivingDraft,s: ReceivingSnapshot): ReceivingDraft {
        val order=d.order ?: return d
        val latest=s.orders.find {it.id==order.id} ?: return d
        if(latest.status!="pending") return d
        val ids=latest.source.lines.map {it.productId}.toSet()
        if(latest==order && d.lines.all {it.product.id in ids || it.outsideOrder}) return d
        val rebased=ReceivingRules.synchronizeOrder(d,latest,s.products)
        val added=ReceivingRules.open(d.id,latest,s.products).lines.filter {line->d.lines.none {it.product.id==line.product.id}}.associateBy {it.product.id}
        val next=rebased.copy(lines=rebased.lines.map {line->
            val fresh=added[line.product.id] ?: return@map line
            if(d.scanCounting) return@map fresh.copy(quantity="0")
            val price=ReceivingAmountDefaults.cost(fresh.product) ?: return@map fresh
            suggestedPrices[fresh.product.id]=price
            fresh.copy(total=ReceivingAmountDefaults.amount(fresh,price).orEmpty())
        })
        val retainedIds=next.lines.map {it.product.id}.toSet()
        suggestedPrices.keys.retainAll(retainedIds)
        update {it.copy(suggestedAmounts=(it.suggestedAmounts+added.keys.filter {id->!d.scanCounting && id in suggestedPrices}).intersect(retainedIds))}
        return next
    }
    private fun editableLine(line: ReceivingLine): ReceivingLine {
        val total=ReceivingRules.priceMode(line,"total")
        val normalized=PurchaseDraftRules.editableUnit(total.purchaseLine())
        return total.copy(quantity=normalized.quantity,unit=normalized.unit,packSize=normalized.packSize,contentUnit=normalized.contentUnit)
    }

    fun open(id: String,scanCounting: Boolean=false) {
        if(!available()) return
        if(state.value.dirty || autoCommand!=null) {if(autoSaveEnabled) afterAutosave {open(id,scanCounting)};return}
        val s=state.value.snapshot ?: return
        val existing=s.records.find {it.orderId==id}?.draft
        if(existing!=null) {
            suggestedPrices.clear()
            try {
                val updated=synchronizeOrder(existing,s)
                val normalized=updated.copy(lines=updated.lines.map(::editableLine))
                update {it.copy(form=normalized,preview=null,message=null,suggestedAmounts=suggestedPrices.keys.toSet())}
                if(normalized!=existing) autosave()
            } catch(_:CatalogFailure) {
                update {it.copy(form=existing,preview=null,suggestedAmounts=emptySet(),message="В старом черновике незавершённая цена. Укажите сумму строки; исходный ввод сохранён.")}
            }
            return
        }
        val o=s.orders.find {it.id==id} ?: return
        try {
            suggestedPrices.clear()
            val opened=ReceivingRules.open(UUID.randomUUID().toString(),o,s.products).copy(working=autoSaveEnabled,scanCounting=scanCounting)
            val d=opened.copy(lines=opened.lines.map(::editableLine).map {original->
                if(scanCounting) return@map original.copy(quantity="0")
                val line=original
                val price=ReceivingAmountDefaults.cost(line.product)
                if(price==null) line else {suggestedPrices[line.product.id]=price;line.copy(total=ReceivingAmountDefaults.amount(line,price).orEmpty())}
            })
            update {it.copy(form=d,preview=null,message=null,suggestedAmounts=if(scanCounting) emptySet() else suggestedPrices.keys.toSet())};save()
        } catch(e:CatalogFailure) {update {it.copy(message=e.message)}}
    }
    fun standalone(key: String=ReceivingRules.STANDALONE) {
        if(!available()) return
        if(state.value.dirty || autoCommand!=null) {if(autoSaveEnabled) afterAutosave {standalone(key)};return}
        val s=state.value.snapshot ?: return
        suggestedPrices.clear()
        require(ReceivingRules.isStandaloneKey(key))
        val saved=s.records.find {it.orderId==key}?.draft
        val separate=key!=ReceivingRules.STANDALONE
        val id=if(separate) ReceivingRules.standaloneId(key) else UUID.randomUUID().toString()
        update {it.copy(form=saved?.let {d->d.copy(lines=d.lines.map(::editableLine))} ?: ReceivingDraft(id,null,lines=emptyList(),
            working=autoSaveEnabled,separateStandalone=separate),preview=null,message=null,suggestedAmounts=emptySet())}
        if(saved==null) save()
    }
    fun supplier(id: String) {
        val s=state.value.snapshot ?: return
        if(state.value.form?.order!=null) return
        change {it.copy(supplier=s.suppliers.find {p->p.id==id})}
    }
    fun add(id: String) {
        if(state.value.form?.order!=null) return
        val p=state.value.snapshot?.products?.find {it.id==id} ?: return
        change {d->if(d.lines.any {it.product.id==id}) d else d.copy(lines=d.lines+ReceivingLine(p,"",p.unit,"",p.unit))}
    }
    fun remove(id: String) {
        val draft=state.value.form ?: return
        if(!available() || (draft.order!=null && draft.lines.none {it.product.id==id && it.outsideOrder})) return
        suggestedPrices.remove(id)
        update {it.copy(suggestedAmounts=it.suggestedAmounts-id)}
        change {it.copy(lines=it.lines.filterNot {l->l.product.id==id})}
    }

    fun beginScanCounting(reset: Boolean): Boolean {
        val draft=state.value.form ?: return false
        if(!available() || draft.order==null || state.value.preview!=null) return false
        if(draft.scanCounting) return true
        if(reset) {
            suggestedPrices.clear()
            update {it.copy(suggestedAmounts=emptySet())}
        }
        change {d->
            val lines=if(reset) d.lines.map {it.copy(quantity="0",total="",priceMode="total",unitPrice="",scanAmountUnreviewed=false)} else d.lines
            d.copy(scanCounting=true,lines=lines)
        }
        return true
    }

    fun addScannedQuantity(product: ReceivingProduct, increment: String, allowExtra: Boolean): Boolean {
        val draft=state.value.form ?: return false
        if(!available() || state.value.preview!=null) return false
        val existing=draft.lines.find {it.product.id==product.id}
        if(existing==null && draft.order!=null && !allowExtra) return false
        val receivingLine=existing ?: receivingScanLine(product,draft.order!=null)
        val quantity=try {receivingScanQuantity(receivingLine,increment)} catch(e: CatalogFailure) {
            scanNotice(e.message ?: "Проверьте количество",true)
            return false
        }
        if(existing!=null) {
            val cost=ReceivingAmountDefaults.cost(existing.product)
            val previousQuantity=existing.quantity.trim().replace(',','.').toBigDecimalOrNull()
            if(cost!=null && (existing.total.isBlank() || previousQuantity?.signum()==0))
                suggestedPrices[product.id]=cost
            line(product.id) {it.copy(quantity=quantity,scanAmountUnreviewed=true)}
        } else {
            val next=receivingLine.copy(quantity=quantity,scanAmountUnreviewed=true)
            val cost=ReceivingAmountDefaults.cost(product)
            val suggested=cost?.let {ReceivingAmountDefaults.amount(next,it)}
            if(cost!=null) suggestedPrices[product.id]=cost
            if(suggested!=null) update {it.copy(suggestedAmounts=it.suggestedAmounts+product.id)}
            change {it.copy(lines=it.lines+next.copy(total=suggested.orEmpty()))}
        }
        return true
    }
    fun change(edit: (ReceivingDraft)->ReceivingDraft) {if(available()) {update {it.copy(form=it.form?.let(edit)?.let {d->if(autoSaveEnabled) d.copy(working=true) else d},preview=null,message=null)};autosave()}}
    fun line(id: String,edit: (ReceivingLine)->ReceivingLine) {
        if(!available()) return
        val before=state.value.form?.lines?.find {it.product.id==id} ?: return
        val edited=edit(before)
        if(edited.total!=before.total) {suggestedPrices.remove(id);update {it.copy(suggestedAmounts=it.suggestedAmounts-id)}}
        val price=suggestedPrices[id]
        val next=if(price!=null && edited.total==before.total && edited.priceMode=="total") {
            val total=ReceivingAmountDefaults.amount(edited,price).orEmpty()
            if(total!=before.total) update {it.copy(suggestedAmounts=it.suggestedAmounts+id)}
            edited.copy(total=total)
        } else if(edited.priceMode=="total" && edited.quantity.trim().replace(',','.').toBigDecimalOrNull()?.signum()==0) edited.copy(total="0") else edited
        change {d->d.copy(lines=d.lines.map {if(it.product.id==id) next else it})}
    }
    fun priceMode(id: String,next: String) {
        try {line(id) {ReceivingRules.priceMode(it,next)}}
        catch(e:CatalogFailure) {update {it.copy(message=e.message)}}
    }
    fun unit(id: String,next: String) {
        try {line(id) {ReceivingRules.switchUnit(it,next)}}
        catch(e:CatalogFailure) {update {it.copy(message=e.message)}}
    }
    fun discard() {if(!state.value.pending && state.value.unresolved==null) update {it.copy(form=it.saved,preview=null,message=null)}}
    fun close() {if(!state.value.pending && state.value.unresolved==null && !state.value.dirty) update {it.copy(form=null,preview=null,message=null)}}
    fun saveAndExit() {if(autoSaveEnabled) afterAutosave {close()} else saveThen {close()}}
    fun next() {if(!available() || !amountsReviewed()) return;if(autoSaveEnabled) {afterAutosave {preparePreview()};return};if(state.value.dirty) saveThen {preview()} else preview()}
    private fun saveThen(after: ()->Unit) {
        if(!available()) return
        val expected=state.value.form ?: return
        save()
        viewModelScope.launch {
            val result=state.first {!it.pending}
            if(!result.blocked && result.unresolved==null && result.form==expected && result.saved==expected) after()
        }
    }
    fun save() {
        if(!available()) return
        if(autoSaveEnabled) {autosave();return}
        val ui=state.value;val s=ui.snapshot ?: return;val d=ui.form ?: return
        try {ReceivingRules.validate(d)} catch(e:CatalogFailure) {update {it.copy(message=e.message)};return}
        submit(ReceivingCommand(UUID.randomUUID().toString(),s.ownerId,d.key,s.records.find {it.orderId==d.key}?.revision ?: 0,d))
    }
    fun clear() {
        if(!available()) return
        val s=state.value.snapshot ?: return;val d=state.value.form ?: return
        val record=s.records.find {it.orderId==d.key}
        if(record?.draft==null) {update {it.copy(form=null,preview=null,message=null)};return}
        submit(ReceivingCommand(UUID.randomUUID().toString(),s.ownerId,d.key,record.revision,null))
    }
    fun retry() {if(!state.value.pending) state.value.unresolved?.let(::submit)}
    private fun submit(c: ReceivingCommand) {
        update {it.copy(pending=true,unresolved=c,preview=null,message=null)}
        viewModelScope.launch {
            try {withContext(Dispatchers.IO) {access.outcome(c) ?: access.commit(c)};saved(c)}
            catch(e:CancellationException) {throw e}
            catch(e:Exception) {
                try {if(withContext(Dispatchers.IO) {access.outcome(c)}!=null) saved(c)
                    else update {it.copy(unresolved=null,message=if(e is CatalogFailure) e.message else "Черновик не сохранён. Ввод сохранён")}}
                catch(e2:CancellationException) {throw e2}
                catch(_:Exception) {update {it.copy(blocked=true,unresolved=c,message="Результат неизвестен. Проверьте ту же команду")}}
            } finally {update {it.copy(pending=false)}}
        }
    }
    private suspend fun saved(c: ReceivingCommand) {
        update {ui->val record=ReceivingRecord(c.orderId,Math.addExact(c.revision,1),c.draft)
            ui.copy(form=c.draft,snapshot=ui.snapshot?.let {s->s.copy(records=s.records.filterNot {it.orderId==c.orderId}+record)},unresolved=null,blocked=true,message="Черновик сохранён")}
        try {val s=withContext(Dispatchers.IO) {access.snapshot()};update {it.copy(snapshot=s,form=s.records.find {r->r.orderId==c.orderId}?.draft,blocked=false,message=if(c.draft==null) "Черновик удалён. Склад не менялся" else "Черновик сохранён. Склад и себестоимость не менялись")}}
        catch(e:CancellationException) {throw e}
        catch(_:Exception) {update {it.copy(message="Изменение сохранено. Не удалось перечитать приёмки; повторите чтение")}}
    }
    private fun preparePreview() {
        if(!available()) return
        val d=state.value.form ?: return
        update {it.copy(pending=true,message=null)}
        viewModelScope.launch {
            var ready=false
            try {
                val s=withContext(Dispatchers.IO) {access.snapshot()}
                val saved=state.value.snapshot?.records?.find {it.orderId==d.key}
                if(s.records.find {it.orderId==d.key}?.revision!=saved?.revision) throw CatalogFailure("conflict","Черновик изменился в другом окне")
                val o=d.order?.let {s.orders.find {it.id==d.key} ?: throw CatalogFailure("receiving","Заказ недоступен")}
                val rebased=ReceivingRules.rebase(if(o!=null) synchronizeOrder(d,s) else d,o,s.products).let {r->if(d.order!=null || d.supplier==null) r else r.copy(supplier=s.suppliers.find {it.id==d.supplier.id} ?: throw CatalogFailure("supplier","Поставщик недоступен"))}
                ReceivingRules.validate(rebased.copy(working=false))
                update {it.copy(snapshot=s,form=rebased)}
                flushAuto();ready=true
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {update {it.copy(message=if(e is CatalogFailure) e.message else "Не удалось подготовить приёмку. Ввод сохранён")}}
            finally {update {it.copy(pending=false)}}
            if(ready) preview()
        }
    }
    fun dismissPreview() {if(!state.value.pending) update {it.copy(preview=null)}}
    fun rebase()=query(true)
    fun preview()=query(false)
    private fun query(rebase: Boolean) {
        if(!available() || !rebase && !amountsReviewed()) return
        val ui=state.value;val d=ui.form ?: return
        update {it.copy(pending=true,preview=null,message=null)}
        viewModelScope.launch {
            try {
                val s=withContext(Dispatchers.IO) {access.snapshot()}
                val expected=ui.snapshot!!.records.find {it.orderId==d.key}?.revision ?: 0
                if((s.records.find {it.orderId==d.key}?.revision ?: 0)!=expected) throw CatalogFailure("conflict","Черновик изменился в другом окне. Ввод сохранён; перечитайте его явно")
                val o=if(d.order!=null) s.orders.find {it.id==d.key} ?: throw CatalogFailure("receiving","Заказ недоступен") else null
                if(rebase) {
                    val next=ReceivingRules.rebase(if(o!=null) synchronizeOrder(d,s) else d,o,s.products).let {rebased->if(d.order!=null || d.supplier==null) rebased else rebased.copy(supplier=s.suppliers.find {it.id==d.supplier.id} ?: throw CatalogFailure("supplier","Поставщик недоступен. Выберите другого или Без поставщика"))}
                    update {it.copy(snapshot=s,form=next,message="Основание обновлено. Введённые факты сохранены; сохраните черновик")}
                } else {
                    if(d.supplier!=null && s.suppliers.find {it.id==d.supplier.id}!=d.supplier) throw CatalogFailure("conflict","Поставщик изменился. Обновите основание перед расчётом")
                    val result=ReceivingPostingRules.preview(d,o,s.products)
                    update {it.copy(preview=result)}
                }
            } catch(e:CancellationException) {throw e}
            catch(e:Exception) {update {it.copy(message=if(e is CatalogFailure) e.message else "Не удалось рассчитать приёмку. Ввод сохранён")}}
            finally {update {it.copy(pending=false)}}
        }
    }
}
