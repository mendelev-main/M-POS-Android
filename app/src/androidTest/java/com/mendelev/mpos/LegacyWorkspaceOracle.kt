package com.mendelev.mpos
import androidx.room.withTransaction
import com.mendelev.mpos.data.local.*
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.workspace.*

/** Test-only pre-A07 reader; synthetic databases, never used by production commands. */
internal suspend fun CatalogDatabase.legacyWorkspaceOracle(): WorkspaceSnapshot = withTransaction {
    val db=this@legacyWorkspaceOracle;val dao=db.catalog();val work=db.workspace()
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
            sku=localMetadata[p.id]?.sku ?: sourceMetadata[p.id]?.let { metadata ->
                if("sku" in metadata.presentFields) ProductDetailsCodec.imported(metadata.payload).sku else ""
            }.orEmpty()) }
        val categories=dao.categorySnapshot()
        val cart=work.document("current") ?: error("Рабочая зона не открыта")
        val layout=work.document("layout") ?: error("Раскладка не открыта")
        val book=work.document("orders") ?: error("Журнал заказов не открыт")
        WorkspaceCodec.registry(book.payload)
        val current=WorkspaceCodec.cart(cart.payload)
        if(current.sessionId.isBlank()) throw CatalogFailure("workspace","Требуется обновление формата заказа")
        val parked=work.documentsByPrefix("parked:").map {WorkspaceCodec.parked(it.id,it.revision,it.payload)}
            .sortedWith {a,b -> OrderRules.compareLabels(a.cart.details.label,b.cart.details.label).takeIf {it!=0} ?: b.parkedAt.compareTo(a.parkedAt)}
        val owners=listOf(current.sessionId)+parked.map {it.id}
        if(owners.distinct().size!=owners.size) throw CatalogFailure("orderOwner","Заказ имеет двух владельцев")
        val home=work.document("home") ?: error("Главный экран не открыт")
        val sourceDefaults=work.document(WebOrderDefaults.KEY)
        val imported=sourceDefaults?.let {WebOrderDefaults.read(it.payload,current.sessionId)}
        WorkspaceSnapshot(products,categories,recipeSnapshot(entities,dao.allComponents()),dao.allBalances().associate { it.productId to it.quantity.toBigDecimal() },
            current,cart.revision,
            LayoutEngine.project(WorkspaceCodec.layout(layout.payload),products,categories.map { it.id }.toSet()+""),layout.revision,parked,book.revision,HomeEngine.project(WorkspaceCodec.home(home.payload),products,categories.map {it.id}),home.revision,SaleRepository(db).unacknowledged(),imported?.discounts.orEmpty().filterKeys {id->current.lines.any {it.id==id && !it.discountEdited}} + current.lines.mapNotNull {line->line.discount?.let {line.id to it}}.toMap(),(if(current.details.deliveryEdited) current.details.deliveryTariff else current.details.deliveryTariff ?: imported?.delivery)?.takeIf {current.details.type=="delivery"},sourceDefaults?.let {WebOrderDefaults.historyCount(it.payload)} ?: 0)
    }
