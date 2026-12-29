package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.workspace.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import java.math.BigDecimal
import java.util.UUID

data class WorkspaceSnapshot(val products: List<WorkspaceProduct>, val categories: List<CategoryEntity>,
    val graph: List<RecipeProduct>, val balances: Map<String,BigDecimal>, val cart: CurrentCart,
    val cartRevision: Long, val layout: List<LayoutItem>, val layoutRevision: Long,
    val parked: List<ParkedOrder> = emptyList(), val ordersRevision: Long = 0,val home: HomeLayout = HomeLayout(),val homeRevision: Long = 0,val completedReceiptId: String? = null,val sourceDiscounts: Map<String,com.mendelev.mpos.domain.sale.SaleDiscount> = emptyMap(),val sourceDelivery: com.mendelev.mpos.domain.sale.DeliveryCharge?=null,val archivedWebReceipts: Int=0)

internal data class ReceivedCostChange(val previousRevision: Long,val newRevision: Long,val unitCost: BigDecimal)

class WorkspaceRepository(private val db: CatalogDatabase, private val afterWrite: (() -> Unit)? = null) {
    private val dao=db.catalog();private val work=db.workspace()
    private fun emptyCart()=CurrentCart(sessionId=UUID.randomUUID().toString())
    suspend fun initialize() {
        CatalogRepository(db).initialize()
        db.withTransaction {
            val current=work.document("current")
            if(current==null) work.put(WorkspaceDocument("current",0,WorkspaceCodec.cart(emptyCart())))
            else {
                val cart=WorkspaceCodec.cart(current.payload)
                if(WorkspaceCodec.cartVersion(current.payload)==1) work.put(current.copy(payload=WorkspaceCodec.cart(cart.copy(
                    sessionId=UUID.randomUUID().toString(),createdAt=if(cart.lines.isEmpty()) 0 else System.currentTimeMillis()))))
            }
            if(work.document("layout")==null) work.put(WorkspaceDocument("layout",0,WorkspaceCodec.layout(emptyList())))
            if(work.document("home")==null) work.put(WorkspaceDocument("home",0,WorkspaceCodec.home(HomeLayout())))
            if(work.document("orders")==null) {
                if(work.documentsByPrefix("parked:").isNotEmpty()) throw CatalogFailure("workspace","Не найден журнал отложенных заказов")
                work.put(WorkspaceDocument("orders",0,"{\"version\":1}"))
            }
            refreshCatalogCarts()
        }
    }
    /** Called inside the catalogue transaction; paid split snapshots remain immutable. */
    suspend fun refreshCatalogCarts() = db.withTransaction {
        if(work.document("current")==null || work.document("orders")==null) return@withTransaction
        val state=snapshot()
        fun refreshed(cart: CurrentCart)=if(cart.lines.any {CartEngine.stale(it,state.products)})
            CartRevalidator.refresh(cart,state.products,state.graph) else cart
        if(SplitPaymentRepository(db).load()==null && SmartXCheckout(db).load()==null) {
            val next=refreshed(state.cart)
            if(next!=state.cart) work.put(WorkspaceDocument("current",state.cartRevision+1,WorkspaceCodec.cart(next)))
        }
        var changed=false
        state.parked.forEach {order->
            val next=refreshed(order.cart)
            if(next!=order.cart) {
                work.put(WorkspaceDocument("parked:${order.id}",order.revision+1,WorkspaceCodec.parked(order.copy(cart=next))))
                changed=true
            }
        }
        if(changed) advanceOrders(state)
    }
    /** Receiving changes only stock and costs. Advance only references that were current before the receipt. */
    internal suspend fun updateCurrentReceivingCosts(changes: Map<String,ReceivedCostChange>): Boolean {
        check(db.inTransaction())
        if(changes.isEmpty()) return false
        val doc=work.document("current") ?: return false
        val cart=WorkspaceCodec.cart(doc.payload)
        val linked=cart.lines.flatMap { it.references.entries }.groupBy({it.key},{it.value})
        val safeChanges=changes.filter { (id,change)->
            cart.graph.any {it.id==id && it is RecipeProduct.Simple} &&
                linked[id]?.all {it==change.previousRevision}==true
        }
        if(safeChanges.isEmpty() || SplitPaymentRepository(db).load()!=null || SmartXCheckout(db).load()!=null) return false
        val next=cart.copy(
            lines=cart.lines.map { line ->
                line.copy(references=line.references.mapValues { (id,revision)->safeChanges[id]?.newRevision ?: revision })
            },
            graph=cart.graph.map { product ->
                val change=safeChanges[product.id]
                if(product is RecipeProduct.Simple && change!=null) product.copy(cost=change.unitCost) else product
            }
        )
        work.put(doc.copy(revision=Math.addExact(doc.revision,1),payload=WorkspaceCodec.cart(next)))
        return true
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(): Flow<WorkspaceSnapshot> = flow {
        val reader=WorkspaceObservationReader(db)
        emitAll(db.invalidationTracker.createFlow(*WorkspaceObservationReader.TABLES).mapLatest {reader.read(it)}.filterNotNull().distinctUntilChanged())
    }
    suspend fun snapshot(): WorkspaceSnapshot = db.withTransaction {readSnapshot(readCatalog(),work.workspaceDocuments().associateBy {it.id},dao.allBalances())}
    /** Fresh source for all commands and financial transactions; never consults the observation cache. */
    internal suspend fun readCatalog(): WorkspaceCatalog {
        val entities=dao.allProducts().sortedWith(compareBy<ProductEntity> { it.name }.thenBy { it.id })
        val groups=dao.allModifierGroups().groupBy {it.ownerId};val options=dao.allModifierOptions().groupBy {it.ownerId to it.groupId}
        val batchIds=work.document(WebCandidateDatabase.BASIS)?.let {org.json.JSONObject(it.payload).getJSONArray("products").let {a->(0 until a.length()).map {a.getString(it)}.toSet()}}.orEmpty()
        val metadataRows=work.productMetadataDocuments()
        val localMetadata=work.documentsByPrefix(ProductDetailsCodec.PREFIX).associate {it.id.removePrefix(ProductDetailsCodec.PREFIX) to ProductDetailsCodec.decode(it.payload,it.id.removePrefix(ProductDetailsCodec.PREFIX))}
        val sourceMetadata=if(metadataRows.isNotEmpty()) metadataRows.associate {it.id.removePrefix(com.mendelev.mpos.domain.backup.WebProductMetadataDocuments.PREFIX) to com.mendelev.mpos.domain.backup.WebProductMetadataDocuments.read(it.payload,it.id.removePrefix(com.mendelev.mpos.domain.backup.WebProductMetadataDocuments.PREFIX))}
            else if(entities.isNotEmpty() && work.document(com.mendelev.mpos.domain.backup.WebSourceDocuments.KEY)!=null) {
                com.mendelev.mpos.domain.backup.WebSourceDocuments.decode(work.documentsByPrefix(com.mendelev.mpos.domain.backup.WebSourceDocuments.KEY).associate {it.id to it.payload})?.let {source->com.mendelev.mpos.domain.backup.WebCatalogMapping.map(source).products.associate {it.id to it.metadata}}.orEmpty()
            } else emptyMap()
        val products=entities.map { p -> WorkspaceProduct(p.id,p.name,p.categoryId ?: "",p.price,p.revision,p.unit,
            groups[p.id].orEmpty().map { g -> ModifierGroupInput(g.id,g.name,g.minimum.toString(),g.maximum.toString(),
                options[p.id to g.id].orEmpty().map { ModifierOptionInput(it.id,it.productId,it.posName,it.quantity,it.priceDelta) }) },p.photoId,localMetadata[p.id]?.sellingBasis ?: if(p.type=="composite" && p.id in batchIds) "recipe-batch" else "stock-unit",localMetadata[p.id]?.symbol ?: sourceMetadata[p.id]?.tileSymbol.orEmpty(),
            localMetadata[p.id]?.sku ?: sourceMetadata[p.id]?.takeIf { "sku" in it.presentFields }?.let { ProductDetailsCodec.imported(it.payload).sku }.orEmpty(),localMetadata[p.id]?.barcodes.orEmpty()) }
        val categories=dao.categorySnapshot()
        return WorkspaceCatalog(products,categories,recipeSnapshot(entities,dao.allComponents()))
    }
    internal suspend fun readSnapshot(catalog: WorkspaceCatalog,documents: Map<String,WorkspaceDocument>,balances: List<BalanceEntity>): WorkspaceSnapshot {
        val cart=documents["current"] ?: error("Рабочая зона не открыта")
        val layout=documents["layout"] ?: error("Раскладка не открыта")
        val book=documents["orders"] ?: error("Журнал заказов не открыт")
        WorkspaceCodec.registry(book.payload)
        val current=WorkspaceCodec.cart(cart.payload)
        if(current.sessionId.isBlank()) throw CatalogFailure("workspace","Требуется обновление формата заказа")
        val parked=documents.values.filter {it.id.startsWith("parked:")}.map {WorkspaceCodec.parked(it.id,it.revision,it.payload)}
            .sortedWith {a,b -> compareValues(b.pinSequence,a.pinSequence).takeIf {it!=0}
                ?: OrderRules.compareLabels(a.cart.details.label,b.cart.details.label).takeIf {it!=0} ?: b.parkedAt.compareTo(a.parkedAt)}
        val owners=listOf(current.sessionId)+parked.map {it.id}
        if(owners.distinct().size!=owners.size) throw CatalogFailure("orderOwner","Заказ имеет двух владельцев")
        val home=documents["home"] ?: error("Главный экран не открыт")
        val sourceDefaults=documents[WebOrderDefaults.KEY]
        val imported=sourceDefaults?.let {WebOrderDefaults.read(it.payload,current.sessionId)}
        return WorkspaceSnapshot(catalog.products,catalog.categories,catalog.graph,balances.associate { it.productId to it.quantity.toBigDecimal() },
            current,cart.revision,
            LayoutEngine.project(WorkspaceCodec.layout(layout.payload),catalog.products,catalog.categories.map { it.id }.toSet()+""),layout.revision,parked,book.revision,HomeEngine.project(WorkspaceCodec.home(home.payload),catalog.products,catalog.categories.map {it.id}),home.revision,SaleRepository(db).unacknowledged(),imported?.discounts.orEmpty().filterKeys {id->current.lines.any {it.id==id && !it.discountEdited}} + current.lines.mapNotNull {line->line.discount?.let {line.id to it}}.toMap(),(if(current.details.deliveryEdited) current.details.deliveryTariff else current.details.deliveryTariff ?: imported?.delivery)?.takeIf {current.details.type=="delivery"},sourceDefaults?.let {WebOrderDefaults.historyCount(it.payload)} ?: 0)
    }
    private suspend fun repeat(commandId: String, fp: String, legacyFp: String? = null): Boolean {
        val old=dao.result(commandId) ?: return false
        if(old.fingerprint!=fp && old.fingerprint!=legacyFp) throw CatalogFailure("conflict","Команда уже использована для другого изменения")
        return true
    }
    private suspend fun put(document: WorkspaceDocument) { work.put(document);afterWrite?.invoke() }
    private suspend fun record(action: String, target: String, command: String, fp: String) {
        val owner=dao.config()?.ownerId ?: error("Хранилище не открыто")
        dao.result(ResultEntity(command,fp,target))
        dao.audit(AuditEntity(UUID.randomUUID().toString(),command,owner,"workspace.$action",target,System.currentTimeMillis()))
    }
    private suspend fun write(id: String, payload: String, revision: Long, command: String, fp: String) {
        put(WorkspaceDocument(id,revision+1,payload));record(id,id,command,fp)
    }
    private fun requireCurrent(state: WorkspaceSnapshot,revision: Long?,owner: String) {
        if(state.cart.sessionId!=owner || revision!=null && revision!=state.cartRevision)
            throw CatalogFailure("conflict","Текущий заказ изменился. Повторите действие по обновлённому экрану")
    }
    private suspend fun advanceOrders(state: WorkspaceSnapshot) = put(WorkspaceDocument("orders",state.ordersRevision+1,"{\"version\":1}"))
    suspend fun cart(action: CartAction, commandId: String, expectedSessionId: String) = db.withTransaction {
        val intent=when(action) {
            is CartAction.Add -> listOf("add",action.productId,action.expectedProductRevision.toString(),CatalogRules.fingerprint(*action.selected.sorted().toTypedArray()),action.manualPrice,action.lineId)+listOfNotNull(action.weightGrams)
            is CartAction.Step -> listOf("step",action.lineId,action.delta.toString())
            is CartAction.SetQuantity -> listOf("quantity",action.lineId,action.quantity,action.expectedRevision.toString())
            is CartAction.SetOptions -> listOf("line.options.v1",action.lineId,action.quantity,action.comment,action.discountId,action.discount?.let {CatalogRules.fingerprint(it.type,it.value,it.name)},action.expectedRevision.toString())
            is CartAction.Remove -> listOf("remove",action.lineId)
            is CartAction.Clear -> listOf("clear",action.expectedRevision.toString())
            is CartAction.SetLoyalty -> listOf("loyalty",action.expectedRevision.toString(),action.selection?.let {LoyaltyCodec.encode(it).toString()})
            is CartAction.SetDetails -> listOf("details",action.expectedRevision.toString(),action.details.label,action.details.type,action.details.comment,action.details.address,action.details.phone) + if(action.details.customerName.isNotEmpty() || action.details.deliveryEdited || action.details.deliveryTariff!=null)
                listOf("details.extra.v1",action.details.customerName,action.details.deliveryEdited.toString(),action.details.deliveryTariff?.let {CatalogRules.fingerprint(it.id,it.name,it.fee,it.revision)}) else emptyList()
        }
        val legacy=CatalogRules.fingerprint("workspace.current",*intent.toTypedArray())
        val fp=CatalogRules.fingerprint("workspace.current.session",expectedSessionId,*intent.toTypedArray())
        if(repeat(commandId,fp,legacy)) return@withTransaction
        SplitPaymentRepository(db).requireNone()
        val state=snapshot()
        val expected=when(action) { is CartAction.SetQuantity -> action.expectedRevision;is CartAction.Clear -> action.expectedRevision;is CartAction.SetDetails -> action.expectedRevision;is CartAction.SetOptions -> action.expectedRevision;is CartAction.SetLoyalty -> action.expectedRevision;else -> null }
        requireCurrent(state,expected,expectedSessionId)
        val candidate=CartEngine.apply(state.cart,action,state.products,state.graph,state.balances,OrderReservations.total(state.parked.map {it.cart}))
        if(candidate.lines.isEmpty() && state.cart.lines.isNotEmpty()) OnlineOrderRepository(db).requireLocalRemovalAllowed(state.cart.sessionId)
        val next=if(action is CartAction.Clear || state.cart.lines.isNotEmpty() && candidate.lines.isEmpty()) emptyCart()
            else candidate.copy(createdAt=if(state.cart.lines.isEmpty() && candidate.lines.isNotEmpty()) System.currentTimeMillis() else candidate.createdAt)
        write("current",WorkspaceCodec.cart(next),state.cartRevision,commandId,fp)
    }
    suspend fun revalidate(expectedRevision: Long, expectedSessionId: String, previewToken: String, commandId: String) = db.withTransaction {
        val fp=CatalogRules.fingerprint("workspace.revalidate",expectedRevision,expectedSessionId,previewToken)
        if(repeat(commandId,fp)) return@withTransaction
        SplitPaymentRepository(db).requireNone()
        val state=snapshot();requireCurrent(state,expectedRevision,expectedSessionId)
        val preview=CartRevalidator.preview(state.cart,state.products,state.graph,state.balances,OrderReservations.total(state.parked.map {it.cart}))
        if(preview.token!=previewToken) throw CatalogFailure("conflict","Данные изменились. Откройте пересчёт и проверьте изменения заново")
        write("current",WorkspaceCodec.cart(preview.after),state.cartRevision,commandId,fp)
    }
    suspend fun park(expectedRevision: Long, expectedSessionId: String, label: String, commandId: String) = db.withTransaction {
        val fp=CatalogRules.fingerprint("workspace.park",expectedRevision,expectedSessionId,label)
        if(repeat(commandId,fp)) return@withTransaction
        SplitPaymentRepository(db).requireNone()
        val state=snapshot();requireCurrent(state,expectedRevision,expectedSessionId)
        if(state.cart.lines.isEmpty()) throw CatalogFailure("empty","Нельзя отложить пустой заказ")
        if(state.parked.size>=100) throw CatalogFailure("parked","Достигнут предел 100 отложенных заказов")
        val title=OrderRules.uniqueLabel(label,state.parked.map {it.cart.details.label})
        val order=ParkedOrder(state.cart.sessionId,state.ordersRevision+1,state.cart.copy(details=state.cart.details.copy(label=title)),System.currentTimeMillis())
        put(WorkspaceDocument("parked:${order.id}",order.revision,WorkspaceCodec.parked(order)))
        put(WorkspaceDocument("current",state.cartRevision+1,WorkspaceCodec.cart(emptyCart())))
        advanceOrders(state);record("park",order.id,commandId,fp)
    }
    /** One idempotent transaction: current remainder + independently owned parked cheque. */
    suspend fun splitOrder(quantities:Map<String,String>,newSession:String,label:String,currentRevision:Long,owner:String,commandId:String) =
        com.mendelev.mpos.core.operations.InstallationGate.write {db.withTransaction {
            val intent=quantities.toSortedMap().flatMap {(id,q)->listOf(id,q)}
            val fp=CatalogRules.fingerprint("workspace.splitOrder.v1",owner,currentRevision,newSession,label,*intent.toTypedArray())
            if(repeat(commandId,fp)) return@withTransaction
            SplitPaymentRepository(db).requireNone()
            val state=snapshot();requireCurrent(state,currentRevision,owner)
            if(state.completedReceiptId!=null) throw CatalogFailure("partition","Сначала завершите оплаченную продажу")
            if(OnlineOrderRepository(db).record(owner)?.cancelled==false) throw CatalogFailure("onlineOrder","Онлайн-заказ пока нельзя разделить на отдельные чеки")
            if(state.parked.size>=100) throw CatalogFailure("parked","Достигнут предел 100 отложенных заказов")
            if(state.parked.any {it.id==newSession} || db.sales().session(newSession)!=null || OnlineOrderRepository(db).record(newSession)!=null) throw CatalogFailure("conflict","Новый чек уже существует. Откройте разделение заново")
            val title=OrderRules.uniqueLabel(label,state.parked.map {it.cart.details.label}+state.cart.details.label)
            val divided=CartPartitionRules.divide(state.cart,quantities,newSession,title,state.sourceDiscounts,state.sourceDelivery)
            val order=ParkedOrder(newSession,Math.addExact(state.ordersRevision,1),divided.moved,System.currentTimeMillis())
            CheckoutRepository(db).invalidateUnpaidForPartition(owner)
            put(WorkspaceDocument("current",Math.addExact(state.cartRevision,1),WorkspaceCodec.cart(divided.current)))
            put(WorkspaceDocument("parked:$newSession",order.revision,WorkspaceCodec.parked(order)))
            advanceOrders(state);record("splitOrder",newSession,commandId,fp)
        }}
    suspend fun transfer(id: String,targetRevision: Long,currentRevision: Long,owner: String,commandId: String) = db.withTransaction {
        val fp=CatalogRules.fingerprint("workspace.transfer.v1",id,targetRevision,currentRevision,owner)
        if(repeat(commandId,fp)) return@withTransaction
        SplitPaymentRepository(db).requireNone()
        val state=snapshot();requireCurrent(state,currentRevision,owner)
        val target=state.parked.singleOrNull {it.id==id && it.revision==targetRevision} ?: throw CatalogFailure("conflict","Выбранный чек изменился")
        if(state.cart.lines.isEmpty()) throw CatalogFailure("empty","В текущем заказе нет товаров")
        OnlineOrderRepository(db).requireLocalRemovalAllowed(state.cart.sessionId)
        OnlineOrderRepository(db).requireLocalRemovalAllowed(target.cart.sessionId)
        val comment=listOf(target.cart.details.comment,state.cart.details.comment).filter {it.isNotBlank()}.distinct().joinToString("\n")
        val defaults=work.document(WebOrderDefaults.KEY)?.let {WebOrderDefaults.read(it.payload,target.cart.sessionId)}
        val targetLines=target.cart.lines.map {line->line.copy(discount=line.discount ?: defaults?.discounts?.get(line.id)?.takeUnless {line.discountEdited})}
        val lines=targetLines+state.cart.lines.map {line->line.copy(discount=line.discount ?: state.sourceDiscounts[line.id])}
        val combined=target.cart.copy(lines=lines.map {it.copy(id=UUID.randomUUID().toString())},details=OrderRules.details(target.cart.details.copy(comment=comment,deliveryTariff=target.cart.details.deliveryTariff ?: defaults?.delivery?.takeUnless {target.cart.details.deliveryEdited})))
        val next=CartRevalidator.refresh(combined,state.products,state.graph)
        val other=state.parked.filterNot {it.id==id}.map {it.cart}
        if(RecipeCalculator(state.graph).shortages(CartEngine.requests(next),state.balances,OrderReservations.total(other)).isNotEmpty()) throw CatalogFailure("stock","Недостаточно остатка для объединённого чека")
        put(WorkspaceDocument("current",state.cartRevision+1,WorkspaceCodec.cart(next)))
        work.delete("parked:$id");advanceOrders(state);record("transfer",id,commandId,fp)
    }
    suspend fun resume(id: String, parkedRevision: Long, currentRevision: Long, expectedSessionId: String,
        commandId: String, parkCurrentLabel: String? = null, replaceEmptyDetails: Boolean = false) = db.withTransaction {
        val fp=CatalogRules.fingerprint("workspace.resume",id,parkedRevision,currentRevision,expectedSessionId,parkCurrentLabel,replaceEmptyDetails)
        if(repeat(commandId,fp)) return@withTransaction
        SplitPaymentRepository(db).requireNone()
        val state=snapshot();requireCurrent(state,currentRevision,expectedSessionId)
        val target=state.parked.find {it.id==id && it.revision==parkedRevision} ?: throw CatalogFailure("conflict","Отложенный заказ изменился")
        if(state.cart.lines.isNotEmpty()) {
            if(parkCurrentLabel==null) throw CatalogFailure("currentNotEmpty","Сначала отложите текущий заказ или отмените открытие")
            val label=OrderRules.uniqueLabel(parkCurrentLabel,state.parked.filterNot {it.id==id}.map {it.cart.details.label})
            val parked=ParkedOrder(state.cart.sessionId,state.ordersRevision+1,state.cart.copy(details=state.cart.details.copy(label=label)),System.currentTimeMillis())
            put(WorkspaceDocument("parked:${parked.id}",parked.revision,WorkspaceCodec.parked(parked)))
        } else if(state.cart.details!=OrderDetails() && !replaceEmptyDetails)
            throw CatalogFailure("currentHasDetails","Подтвердите замену параметров пустого текущего заказа")
        put(WorkspaceDocument("current",state.cartRevision+1,WorkspaceCodec.cart(target.cart)))
        work.delete("parked:$id");afterWrite?.invoke()
        advanceOrders(state);record("resume",id,commandId,fp)
    }
    suspend fun setParkedPinned(id: String, expectedRevision: Long, pinned: Boolean, commandId: String) =
        com.mendelev.mpos.core.operations.InstallationGate.write { db.withTransaction {
            val fingerprint = CatalogRules.fingerprint("workspace.pinParked", id, expectedRevision, pinned)
            if (repeat(commandId, fingerprint)) return@withTransaction
            val state = snapshot()
            val order = state.parked.singleOrNull { it.id == id && it.revision == expectedRevision }
                ?: throw CatalogFailure("conflict", "Отложенный заказ изменился")
            val nextRevision = Math.addExact(state.ordersRevision, 1)
            val updated = order.copy(
                revision = Math.addExact(order.revision, 1),
                cart = order.cart.copy(pinSequence = if (pinned) nextRevision else null)
            )
            put(WorkspaceDocument("parked:$id", updated.revision, WorkspaceCodec.parked(updated)))
            advanceOrders(state)
            record("pinParked", id, commandId, fingerprint)
        } }
    suspend fun deleteParked(id: String, expectedRevision: Long, commandId: String) = db.withTransaction {
        OnlineOrderRepository(db).requireLocalRemovalAllowed(id)
        val fp=CatalogRules.fingerprint("workspace.deleteParked",id,expectedRevision)
        if(repeat(commandId,fp)) return@withTransaction
        val state=snapshot()
        if(state.parked.none {it.id==id && it.revision==expectedRevision}) throw CatalogFailure("conflict","Отложенный заказ изменился")
        work.delete("parked:$id");afterWrite?.invoke()
        advanceOrders(state);record("deleteParked",id,commandId,fp)
    }
    private suspend fun <T> layoutTransaction(block: suspend ()->T): T =
        com.mendelev.mpos.core.operations.InstallationGate.write {db.withTransaction {block()}}
    suspend fun home(action: HomeAction,expectedRevision: Long,commandId: String) = layoutTransaction {
        val intent=when(action) {
            is HomeAction.Add->listOf("add",action.type,action.id)
            is HomeAction.AddAt -> listOf("addAt",action.type,action.id,action.slot.toString())
            is HomeAction.CreateFolder -> listOf("createFolder",action.id,action.name,action.slot.toString())
            is HomeAction.RenameFolder -> listOf("renameFolder",action.id,action.name)
            is HomeAction.PutInFolder -> listOf("putInFolder",action.productId,action.folderId)
            is HomeAction.PlaceInFolder -> listOf("placeInFolder",action.productId,action.folderId,action.slot.toString())
            is HomeAction.TakeOutOfFolder -> listOf("takeOutOfFolder",action.productId,action.folderId)
            is HomeAction.RemoveFromFolder -> listOf("removeFromFolder",action.productId,action.folderId)
            is HomeAction.Move->listOf("move",action.type,action.id,action.slot.toString())
            is HomeAction.Place->listOf("place",action.type,action.id,action.slot.toString())
            is HomeAction.Remove->listOf("remove",action.type,action.id)
            is HomeAction.Reset->listOf("reset")
        }
        val fp=CatalogRules.fingerprint("workspace.home",expectedRevision,*intent.toTypedArray())
        if(repeat(commandId,fp)) return@layoutTransaction
        val state=snapshot()
        if(state.homeRevision!=expectedRevision) throw CatalogFailure("conflict","Главный экран изменился. Повторите по обновлённой раскладке")
        val next=HomeEngine.apply(state.home,state.products,state.categories.map {it.id},action)
        write("home",WorkspaceCodec.home(next),state.homeRevision,commandId,fp)
    }
    suspend fun layout(action: LayoutAction, expectedRevision: Long, commandId: String) = layoutTransaction {
        val intent=when(action) {
            is LayoutAction.SaveFolder -> listOf("folder",action.id,action.categoryId,action.name)+ (action.appearance?.validated()?.let {listOf("appearance",it.color,it.symbol,it.columns.toString(),it.tileHeight.toString())} ?: emptyList()) + (action.slot?.let { listOf("slot",it.toString()) } ?: emptyList())
            is LayoutAction.DeleteFolder -> listOf("deleteFolder",action.id)
            is LayoutAction.MoveProduct -> listOf("move",action.productId,action.folderId)
            is LayoutAction.ResetProduct -> listOf("reset",action.productId)
            is LayoutAction.Place -> listOf("place",action.type,action.id,action.slot.toString())
            is LayoutAction.Reorder -> listOf("reorder",action.type,action.id,action.index.toString())
            is LayoutAction.Step -> listOf("step",action.type,action.id,action.delta.toString())
        }
        val fp=CatalogRules.fingerprint("workspace.layout",expectedRevision,*intent.toTypedArray())
        if(repeat(commandId,fp)) return@layoutTransaction
        val state=snapshot()
        if(state.layoutRevision!=expectedRevision) throw CatalogFailure("conflict","Раскладка изменилась. Повторите по обновлённому экрану")
        val next=LayoutEngine.apply(state.layout,state.products,state.categories.map { it.id }.toSet()+"",action)
        write("layout",WorkspaceCodec.layout(next),state.layoutRevision,commandId,fp)
    }
}

/** Called inside catalog delete transactions, with the same database and serialization. */
suspend fun CatalogDatabase.requireNoWorkspaceProduct(id: String) {
    workspace().document("home")?.let {
        val home = WorkspaceCodec.home(it.payload)
        if(home.tiles.any {tile->tile.type=="product" && tile.id==id} || home.folders.any {folder->folder.tiles.any {tile->tile.id==id}})
            throw CatalogFailure("used","Товар размещён на главном экране")
    }
    workspace().document("current")?.let {
        if(WorkspaceCodec.cart(it.payload).lines.any { line -> id in line.references })
            throw CatalogFailure("used","Товар используется в текущем заказе")
    }
    workspace().documentsByPrefix("parked:").forEach {
        if(WorkspaceCodec.parked(it.id,it.revision,it.payload).cart.lines.any {line -> id in line.references})
            throw CatalogFailure("used","Товар используется в отложенном заказе")
    }
    workspace().document("layout")?.let {
        if(WorkspaceCodec.layout(it.payload).any { item -> item.type=="product" && item.id==id })
            throw CatalogFailure("used","Товар используется в сохранённой раскладке")
    }
}
suspend fun CatalogDatabase.requireNoWorkspaceCategory(id: String) {
    workspace().document("home")?.let {
        if(WorkspaceCodec.home(it.payload).tiles.any {tile->tile.type=="category" && tile.id==id})
            throw CatalogFailure("used","Категория размещена на главном экране")
    }
    workspace().document("layout")?.let {
        if(WorkspaceCodec.layout(it.payload).any { item -> item.type=="folder" && item.categoryId==id })
            throw CatalogFailure("used","Сначала удалите папки категории из раскладки")
    }
}
