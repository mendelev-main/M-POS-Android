package com.mendelev.mpos.data.local

import com.mendelev.mpos.domain.catalog.ProductDetails
import com.mendelev.mpos.domain.backup.*
import org.json.JSONArray
import org.json.JSONObject

internal fun dynamicPriceFields(rule: com.mendelev.mpos.domain.catalog.DynamicPrice)=JSONObject()
    .put("limit",rule.limit).put("desired",rule.desired)
internal fun readDynamicPrice(j: JSONObject)=com.mendelev.mpos.domain.catalog.DynamicPrice(j.getString("limit"),j.getString("desired"))

object ProductDetailsCodec {
    const val PREFIX="catalog-product:"
    fun owns(id: String)=id.startsWith(PREFIX)
    fun fields(value: ProductDetails)=JSONObject().put("sku",value.sku).put("note",value.note).put("symbol",value.symbol)
        .put("sellingBasis",value.sellingBasis).put("recipeYieldManual",value.recipeYieldManual).put("purchaseContentUnit",value.purchaseContentUnit).apply {
            value.dynamicPrice?.let {put("dynamicPrice",dynamicPriceFields(it))}
            if(value.barcodes.isNotEmpty()) put("barcodes",JSONArray(value.barcodes))
            if(value.minimumStockSamples.isNotEmpty()) put("minimumStockSamples",JSONArray(value.minimumStockSamples))
            value.description?.let {put("description",it)};value.onlineOrder?.let {put("onlineOrder",it)};value.onlineMenu?.let {put("onlineMenu",it)};value.alwaysAvailableOnline?.let {put("alwaysAvailableOnline",it)}
        }
    fun value(j: JSONObject): ProductDetails {
        if(!j.isNull("recipeYieldManual")) require(j.get("recipeYieldManual") is Boolean)
        listOf("onlineOrder","onlineMenu","alwaysAvailableOnline").forEach {if(!j.isNull(it)) require(j.get(it) is Boolean)}
        return ProductDetails(j.getString("sku"),j.getString("note"),j.getString("symbol"),
        if(j.isNull("sellingBasis")) null else j.getString("sellingBasis"),
        if(j.isNull("recipeYieldManual")) null else j.getBoolean("recipeYieldManual"),
        if(j.isNull("purchaseContentUnit")) null else j.getString("purchaseContentUnit"),
        if(j.isNull("description")) null else j.getString("description"),
        if(j.isNull("onlineOrder")) null else j.getBoolean("onlineOrder"),
        if(j.isNull("onlineMenu")) null else j.getBoolean("onlineMenu"),
        if(j.isNull("alwaysAvailableOnline")) null else j.getBoolean("alwaysAvailableOnline"),
        if(j.isNull("minimumStockSamples")) emptyList() else j.getJSONArray("minimumStockSamples").let {a->
            require(a.length()<=3)
            List(a.length()) {i->a.getString(i)}
        },if(j.isNull("barcodes")) emptyList() else j.getJSONArray("barcodes").let {a->
            require(a.length()<=100)
            List(a.length()) {i->a.getString(i)}
        },j.optJSONObject("dynamicPrice")?.let(::readDynamicPrice))
    }
    fun encode(id: String,value: ProductDetails)=fields(value).put("version",if(value.dynamicPrice!=null) 9 else if(value.barcodes.isNotEmpty()) 8 else if(value.minimumStockSamples.isNotEmpty()) 7 else if(value.alwaysAvailableOnline!=null) 4 else if(value.description!=null || value.onlineOrder!=null || value.onlineMenu!=null) 3 else if(value.sellingBasis!=null || value.recipeYieldManual!=null || value.purchaseContentUnit!=null) 2 else 1).put("productId",id).toString()
    // Versions 5 and 6 included removed print-menu fields. Keep reading the shared catalog fields.
    fun decode(raw: String,id: String): ProductDetails {
        val j=JSONObject(raw);val version=j.getInt("version");require(version in 1..9 && j.getString("productId")==id)
        val row=value(j);require(row.validated()==row)
        require(version>=2 || row.sellingBasis==null && row.recipeYieldManual==null && row.purchaseContentUnit==null)
        require(version>=3 || row.description==null && row.onlineOrder==null && row.onlineMenu==null)
        require(version>=4 || row.alwaysAvailableOnline==null)
        require(version>=7 || row.minimumStockSamples.isEmpty())
        require(version>=8 || row.barcodes.isEmpty())
        require(version>=9 || row.dynamicPrice==null)
        return row
    }
    fun imported(raw: String): ProductDetails {
        val values=JSONObject(raw).getJSONObject("values")
        fun text(key: String)=if(values.has(key) && !values.isNull(key)) values.getString(key) else ""
        return ProductDetails(text("sku"),text("internalNote"),text("tileSymbol"),recipeYieldManual=if(values.isNull("recipeYieldManual")) null else values.getBoolean("recipeYieldManual"),
            description=if(values.isNull("description")) null else text("description"),onlineOrder=if(values.isNull("availableOnline")) null else values.getBoolean("availableOnline"),onlineMenu=if(values.isNull("availableInOnlineMenu")) null else values.getBoolean("availableInOnlineMenu"))
    }
}
internal suspend fun CatalogDatabase.productDetails(id: String): ProductDetails {
    workspace().document(ProductDetailsCodec.PREFIX+id)?.let {return ProductDetailsCodec.decode(it.payload,id)}
    workspace().document(WebProductMetadataDocuments.PREFIX+id)?.let {return ProductDetailsCodec.imported(WebProductMetadataDocuments.read(it.payload,id).payload)}
    if(workspace().document(WebSourceDocuments.KEY)!=null) {
        WebSourceDocuments.decode(workspace().documentsByPrefix(WebSourceDocuments.KEY).associate {it.id to it.payload})?.let {source->
            WebCatalogMapping.map(source).products.find {it.id==id}?.let {return ProductDetailsCodec.imported(it.metadata.payload)}
        }
    }
    return ProductDetails()
}
