package com.mendelev.mpos.smartx

import com.mendelev.mpos.core.network.consumeResponse
import com.mendelev.mpos.domain.catalog.CatalogFailure
import com.mendelev.mpos.domain.catalog.CatalogRules
import com.mendelev.mpos.domain.sale.SaleMoney
import com.mendelev.mpos.domain.sale.SaleQuote
import com.mendelev.mpos.domain.workspace.CurrentCart
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class SmartXTarget(val ip: String, val register: String, val serial: String, val port: Int = DEFAULT_PORT) {
    init { require(isLanIp(ip) && port in 1..65535 && register.isNotBlank() && serial.isNotBlank()) }

    internal fun json(): JSONObject = JSONObject()
        .put("ip", ip).put("port", port).put("register", register).put("serial", serial)

    companion object {
        const val DEFAULT_PORT = 37015

        internal fun fromJson(json: JSONObject): SmartXTarget = SmartXTarget(
            json.getString("ip"), json.getString("register"), json.getString("serial"),
            if (json.has("port")) json.getInt("port") else DEFAULT_PORT
        )

        fun isLanIp(value: String): Boolean {
            val parts = value.split('.')
            if (parts.size != 4 || parts.any { !it.matches(Regex("0|[1-9][0-9]{0,2}")) }) return false
            val (a, b, _, d) = parts.map(String::toInt)
            return parts.all { it.toInt() in 0..255 } && d in 1..254 &&
                (a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168)
        }
    }
}

data class SmartXInfo(val target: SmartXTarget, val open: Boolean, val internal: Boolean,
    val openShiftNumber: Long? = null, val openedAt: String? = null, val closedAt: String? = null,
    val cashInShift: Long? = null, val foreignCashInShift: Map<String, Long?> = emptyMap()) {
    val cashByCurrency: Map<String, Long?> get() = mapOf("BYN" to cashInShift) + foreignCashInShift
}
internal data class SmartXTerminalStatus(
    val info: SmartXInfo,
    val details: JSONObject,
    val report: JSONObject? = null,
    val reportError: String? = null
)
data class SmartXEvidence(val uid: String, val receipt: String, val rrn: String?)
sealed interface SmartXResult {
    data class Confirmed(val evidence: SmartXEvidence, val zReport: String? = null) : SmartXResult
    data class Rejected(val code: Int) : SmartXResult
    data class Unknown(val code: Int? = null, val hasPaymentEvidence: Boolean = false, val detail: String? = null) : SmartXResult
}

internal object SmartXProtocol {
    const val TERMINAL_CASHIER = "Администратор"
    const val MAX_MINOR = 9_999_999_999_999L
    private const val PRODUCT_CODE_BASE = 1_000_000_000_000L
    private const val DELIVERY_CODE = "1"
    internal val preflightRejections = setOf(400,401,402,403,404,405,407,409,412,413,414,415,416,421,422,423,424,430,431,432,433,434,435,440,494,495)
    private fun money(minor: Long) = BigDecimal.valueOf(minor, 2).toPlainString()

    private fun items(cart: CurrentCart, quote: SaleQuote): JSONArray {
        fun invalid(message: String): Nothing = throw CatalogFailure("smartx", message)
        if (quote.total !in 1..MAX_MINOR) invalid("Сумма чека вне допустимого диапазона iKassa")
        val itemList = JSONArray()
        val amounts = quote.lines.associateBy { it.id }
        cart.lines.forEach { line ->
            val amount = line.quantity.toBigDecimal().stripTrailingZeros()
            val price = line.unitPrice.toBigDecimal()
            val calculated = amounts.getValue(line.id)
            if (amount < BigDecimal("0.001") || amount > BigDecimal("9999.999") || amount.scale() > 3 ||
                price > BigDecimal.valueOf(MAX_MINOR, 2) ||
                SaleMoney.minor(price * amount - BigDecimal.valueOf(calculated.discount, 2)) != calculated.net
            ) invalid("iKassa не может передать количество или скидку для «${line.name}» без изменения суммы")
            val title = (listOf(line.name) + line.options.map { it.name }).joinToString(" + ")
            // F20 rejects letters in plain item codes. Keep a stable 13-digit code derived from the product ID.
            val hash = CatalogRules.fingerprint(line.productId).take(15).toLong(16)
            val code = (PRODUCT_CODE_BASE + hash % (9 * PRODUCT_CODE_BASE)).toString()
            itemList.put(JSONObject().put("nameTitle", title).put("codeNumber", code).put("typeCode", "0")
                .put("price", price.toPlainString()).put("amount", amount.toPlainString())
                .also { if (calculated.discount > 0) it.put("discount", money(calculated.discount)) })
        }
        quote.delivery?.takeIf { it.fee > 0 }?.let {
            itemList.put(JSONObject().put("nameTitle", "Доставка").put("codeNumber", DELIVERY_CODE).put("typeCode", "3")
                .put("price", money(it.fee)).put("amount", "1"))
        }
        if (itemList.length() > 150) invalid("В чеке iKassa может быть до 150 позиций")
        return itemList
    }

    fun sale(operation: String, cart: CurrentCart, quote: SaleQuote, method: String = "card", given: Long? = null): JSONObject {
        val itemList = items(cart, quote)
        require(method in setOf("cash", "card"))
        if (method == "cash" && (given == null || given !in quote.total..MAX_MINOR))
            throw CatalogFailure("smartx", "Проверьте сумму наличных для iKassa")
        return JSONObject().put("operationId", operation).put("cashier", TERMINAL_CASHIER).put("itemList", itemList)
            .put("currency", "BYN").put("cash", if (method == "cash") money(checkNotNull(given)) else "0")
            .put("cashless", if (method == "card") money(quote.total) else "0").put("certificate", "0")
            .put("payment_method", if (method == "card") "INTERNAL" else null).put("printCheque", true)
    }

    fun refund(operation: String, cart: CurrentCart, quote: SaleQuote, cash: Long, card: Long, rrn: String?): JSONObject {
        require(cash >= 0 && card >= 0 && cash + card == quote.total)
        val payload = JSONObject().put("operationId", operation).put("cashier", TERMINAL_CASHIER)
            .put("itemList", items(cart, quote)).put("cash", money(cash)).put("cashless", money(card))
            .put("other", "0").put("oplati", "0").put("printCheque", true)
        if (card > 0) {
            if (rrn.isNullOrBlank()) throw CatalogFailure("smartx", "Введите RRN с банковского чека продажи")
            payload.put("rrn", rrn).put("payment_method", "INTERNAL")
        }
        return payload
    }

    fun refundResult(http: Int, json: JSONObject, register: String, operation: String, cash: Long, card: Long,
        status: Boolean): SmartXResult {
        val code = json.optInt("resultCode")
        val header = json.optJSONObject("header")
        val unknown = SmartXResult.Unknown(code.takeIf { it > 0 }, json.hasPaymentEvidence(), json.failureDetail())
        if (json.has("registerNumberSKO") && json.optString("registerNumberSKO") != register) return unknown
        if (status) {
            if (http != 200 || json.optString("operationId") != operation || json.optString("operationType") != "Refund" ||
                header?.optString("currency") != "BYN" || json.has("resultCode") && code != 200) return unknown
            if (json.opt("isSucceed") == false && !json.hasPaymentEvidence() && header.nonblank("chequeNumber") == null)
                return SmartXResult.Rejected(440)
            if (json.opt("isSucceed") != true) return unknown
        } else {
            if (http !in listOf(200, 400) || json.optString("type") != "MONEY_BACK") return unknown
            if ((code in preflightRejections || code in setOf(418, 420, 425)) && !json.hasPaymentEvidence())
                return SmartXResult.Rejected(code)
            if (http != 200 || code != 200 || json.optString("registerNumberSKO") != register) return unknown
        }
        val uid = json.nonblank("uid") ?: return unknown
        val number = (if (status) header?.nonblank("chequeNumber") else json.nonblank("numberCheck")) ?: return unknown
        val payments = json.optJSONArray("payments") ?: return unknown
        val expected = buildMap {
            if (cash > 0) put("Cash", cash)
            if (card > 0) put("Cashless", card)
        }
        if (payments.length() != expected.size || json.optString("total").minor() != cash + card) return unknown
        val seen = mutableSetOf<String>()
        for (index in 0 until payments.length()) {
            val part = payments.optJSONObject(index) ?: return unknown
            val type = part.optString("type")
            if (!seen.add(type) || type !in expected || part.optString("sum").minor() != expected[type]) return unknown
        }
        return SmartXResult.Confirmed(SmartXEvidence(uid, number, json.nonblank("rrn")))
    }

    private fun String.minor() = toBigDecimalOrNull()?.let { runCatching { it.movePointRight(2).longValueExact() }.getOrNull() }

    private fun JSONObject.hasExactPayment(amount: Long, method: String, given: Long?, status: Boolean = false,
        cardAmount: Long? = null): Boolean {
        val payments = optJSONArray("payments") ?: return false
        if (optString("total").minor() != amount) return false
        if (cardAmount != null) {
            val cash = amount - cardAmount
            if (payments.length() != 2 || cardAmount <= 0 || cash <= 0 || given == null || given < cash) return false
            val parts = (0 until payments.length()).map { payments.optJSONObject(it) ?: return false }
            val cardPart = parts.singleOrNull { it.optString("type") == "Cashless" } ?: return false
            val cashPart = parts.singleOrNull { it.optString("type") == "Cash" } ?: return false
            val paidCash = cashPart.optString("sum").minor()
            return cardPart.optString("sum").minor() == cardAmount && (paidCash == cash || paidCash == given) &&
                (status && !has("change") || optString("change").minor() == given - cash)
        }
        if (payments.length() != 1) return false
        // OPERATION_ID can list just the payment method. SALE must carry the paid amount.
        if (status && payments.opt(0) is String) return when (method) {
            "card" -> payments.opt(0) == "Cashless"
            "cash" -> payments.opt(0) == "Cash"
            else -> false
        }
        val part = payments.optJSONObject(0) ?: return false
        val sum = part.optString("sum").minor() ?: return false
        return when (method) {
            "cash" -> part.optString("type") == "Cash" && (sum == amount || sum == given)
            "card" -> part.optString("type") == "Cashless" && sum == amount
            else -> false
        }
    }

    private fun JSONObject.nonblank(key: String) = if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    private fun JSONObject.failureDetail(): String? =
        nonblank("messageDetail")
            ?.take(2048)
            ?.replace(Regex("""(?:[0-9][ -]?){12,19}"""), "[номер скрыт]")
            ?.replace(Regex("""[\p{Cc}\p{Cf}]+"""), " ")
            ?.trim()
            ?.take(400)
            ?.takeIf { it.isNotBlank() }

    fun saleResult(http: Int, json: JSONObject, register: String, amount: Long, method: String = "card", given: Long? = null,
        cardAmount: Long? = null): SmartXResult {
        val code = json.optInt("resultCode", -1)
        val unknown = SmartXResult.Unknown(
            code.takeIf { it > 0 },
            hasPaymentEvidence = code == 200 || json.hasPaymentEvidence() || json.opt("isSucceed") == true ||
                json.optJSONObject("header")?.nonblank("chequeNumber")?.let { it != "0" } == true,
            detail = if (code == 200) null else json.failureDetail()
        )
        if (http !in listOf(200, 400) || json.optString("type") != "SALE") return unknown
        if (code == 440) return if (json.cancelledWithoutPayment()) SmartXResult.Rejected(code)
            else unknown.copy(hasPaymentEvidence = true)
        if (code in preflightRejections && !unknown.hasPaymentEvidence) return SmartXResult.Rejected(code)
        if (http != 200 || code != 200 || json.optString("registerNumberSKO") != register ||
            !json.hasExactPayment(amount, method, given, cardAmount = cardAmount))
            return unknown
        val uid = json.nonblank("uid") ?: return unknown
        val receipt = json.nonblank("numberCheck") ?: return unknown
        val rrn = json.nonblank("rrn") ?: json.optJSONArray("payments")?.let { payments ->
            (0 until payments.length()).firstNotNullOfOrNull { index ->
                payments.optJSONObject(index)?.takeIf { it.optString("type") == "Cashless" }?.nonblank("ref")
            }
        }
        return SmartXResult.Confirmed(SmartXEvidence(uid, receipt, rrn))
    }

    private fun JSONObject.hasPaymentEvidence(): Boolean =
        nonblank("uid") != null || nonblank("numberCheck") != null || nonblank("rrn") != null ||
            optJSONArray("payments")?.length()?.let { it > 0 } == true

    // A cancelled operation can still carry a payment row with a zero amount.
    private fun JSONObject.cancelledWithoutPayment(): Boolean {
        if (opt("isSucceed") == true || nonblank("uid") != null || nonblank("rrn") != null ||
            nonblank("numberCheck")?.let { it != "0" } == true ||
            optJSONObject("header")?.nonblank("chequeNumber")?.let { it != "0" } == true) return false
        if (isNull("payments")) return true
        val payments = optJSONArray("payments") ?: return false
        return (0 until payments.length()).all { index ->
            val row = payments.optJSONObject(index) ?: return@all false
            row.optString("sum").minor() == 0L && row.nonblank("ref") == null && row.nonblank("rrn") == null
        }
    }

    fun statusResult(http: Int, json: JSONObject, operation: String, amount: Long, method: String = "card", given: Long? = null,
        cardAmount: Long? = null): SmartXResult {
        val code = json.optInt("resultCode").takeIf { it > 0 }
        val header = json.optJSONObject("header")
        val failed = json.opt("isSucceed") == false
        val matchingSale = json.optString("operationId") == operation && json.optString("operationType") == "Sale"
        val unknown = SmartXResult.Unknown(
            code,
            hasPaymentEvidence = !json.cancelledWithoutPayment(),
            detail = json.failureDetail()
        )
        // Never allow an unrelated or malformed response to authorize a fresh sale.
        if (http !in listOf(200, 400) ||
            json.nonblank("uuid") != null && !matchingSale ||
            !json.isNull("isSucceed") && json.opt("isSucceed") !is Boolean ||
            json.nonblank("operationId")?.let { it != operation } == true ||
            json.nonblank("operationType")?.let { it != "Sale" } == true ||
            json.nonblank("type")?.let { it !in setOf("OPERATION_ID", "SALE") } == true ||
            header?.nonblank("currency")?.let { it != "BYN" } == true ||
            !json.isNull("total") && json.optString("total").minor() !in listOf(0L, amount)
        ) return unknown.copy(code = null)
        // A cancelled bank operation may have no fiscal header or a zero total.
        val failedSale = matchingSale && failed && (code == null || code in setOf(200, 399))
        if ((code == 440 || failedSale) && !unknown.hasPaymentEvidence) {
            return SmartXResult.Rejected(440)
        }
        if (http != 200 || !matchingSale ||
            header?.optString("currency") != "BYN" || (json.has("resultCode") && code != 200)
        ) return unknown
        if (json.opt("isSucceed") != true || !json.hasExactPayment(amount, method, given, status = true, cardAmount = cardAmount))
            return unknown
        val uid = json.nonblank("uid") ?: return unknown
        val receipt = header.nonblank("chequeNumber") ?: return unknown
        val payments = json.getJSONArray("payments")
        val rrn = (0 until payments.length()).firstNotNullOfOrNull { payments.optJSONObject(it)?.nonblank("ref") }
        return SmartXResult.Confirmed(SmartXEvidence(uid, receipt, rrn))
    }

    fun problem(code: Int, operation: String): String = when (code) {
        400, 412 -> "Откройте действующую смену в iKassa"
        401, 405 -> "Авторизуйтесь в iKassa на терминале"
        423, 424 -> "Включите встроенную оплату картой в iKassa"
        440 -> "Оплата отменена на терминале"
        410 -> "В iKassa есть незавершённая продажа. Проверьте её на терминале."
        499 -> "На терминале уже выполняется операция. Дождитесь её завершения."
        494 -> "iKassa · $operation · 494. Терминал сообщает, что экран заблокирован. Разбудите и разблокируйте экран терминала."
        495 -> "iKassa · $operation · 495. Терминал сообщает, что iKassa не на переднем плане. Откройте экран продажи в iKassa и закройте окна поверх него."
        else -> "iKassa отклонила операцию (код $code)"
    }
}

data class SmartXExchange(val request: String, val http: Int? = null, val response: String? = null, val command: String = "SALE")

internal fun smartXDiagnosticResponse(response: JSONObject): String {
    val visible = setOf("dateTime", "messageTitle", "messageDetail", "numberCheck", "registerNumberSKO",
        "resultCode", "type", "uid", "uuid", "isPrintSuccess", "total", "change", "remain", "payments", "sum",
        "operationId", "operationType", "isSucceed", "header", "currency", "chequeNumber",
        "shift_status", "version_code_apk", "coreVersion", "bankShiftRequired", "printCheque")
    fun redact(value: Any?): Any? = when (value) {
        is JSONObject -> JSONObject().apply {
            value.keys().forEach { key -> put(key, if (key in visible) redact(value.get(key)) else "[скрыто]") }
        }
        is JSONArray -> JSONArray().apply { (0 until value.length()).forEach { put(redact(value.get(it))) } }
        is String -> value.replace(Regex("""(?:[0-9][ -]?){12,19}"""), "[номер скрыт]")
        else -> value
    }
    return (redact(response) as JSONObject).toString(2)
}

interface SmartXTerminal {
    suspend fun cheque(target: SmartXTarget, command: String, payload: JSONObject): Pair<Int, JSONObject> =
        throw CatalogFailure("smartx", "Терминал не поддерживает оплату по частям")

    suspend fun info(ip: String, port: Int): SmartXInfo
    suspend fun sale(target: SmartXTarget, payload: JSONObject, amount: Long, method: String, given: Long?,
        observe: ((SmartXExchange) -> Unit)? = null): SmartXResult
    suspend fun status(target: SmartXTarget, operation: String, amount: Long, method: String, given: Long?,
        observe: ((SmartXExchange) -> Unit)? = null): SmartXResult
}

object SmartXHttp : SmartXTerminal {
    override suspend fun cheque(target: SmartXTarget, command: String, payload: JSONObject) =
        call(target.ip, target.port, command, payload, if (command in setOf("CHEQUE_PAYMENT", "SALE", "MONEY_BACK")) 100L else 8L)

    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).protocols(listOf(Protocol.HTTP_1_1))
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(4, TimeUnit.SECONDS).readTimeout(100, TimeUnit.SECONDS).build()

    internal suspend fun call(ip: String, port: Int, operation: String, json: JSONObject, timeout: Long): Pair<Int, JSONObject> {
        require(SmartXTarget.isLanIp(ip) && port in 1..65535)
        val bytes = json.toString().encodeToByteArray()
        val payload = object : RequestBody() {
            override fun contentType() = "application/json".toMediaType()
            override fun contentLength() = bytes.size.toLong()
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
        }
        val request = Request.Builder().url("http://$ip:$port/v1").header("INTENT_OPERATION_TYPE", operation)
            .post(payload).build()
        val trace = coroutineContext[SmartXOpenTrace]
        val entry = trace?.begin(operation, json)
        return client.newCall(request).apply { this.timeout().timeout(timeout, TimeUnit.SECONDS) }
            .consumeResponse { response ->
                var parsed: JSONObject? = null
                try {
                    val body = response.body?.source() ?: throw IllegalStateException("Нет ответа iKassa")
                    require(!body.request(128L * 1024)) { "Ответ iKassa слишком большой" }
                    val jsonResponse = JSONObject(body.readUtf8())
                    parsed = jsonResponse
                    response.code to jsonResponse
                } finally {
                    if (entry != null) trace?.finish(entry, response.code, parsed)
                }
            }
    }

    suspend fun authorize(ip: String, port: Int, pin: String?) {
        val body = JSONObject().put("pin", pin).put("rememberPin", false).put("returnToken", false)
        val (http, json) = call(ip, port, "AUTH", body, 8)
        val code = json.optInt("resultCode", http)
        if (http != 200 || code != 200 || json.optString("type") != "AUTH") {
            if (code == 494 || code == 495) throw CatalogFailure("smartx", SmartXProtocol.problem(code, "AUTH"))
            throw CatalogFailure("smartx", if (pin == null) "Требуется PIN СКО. Авторизуйте iKassa в сетевых настройках."
                else "iKassa не подтвердила авторизацию (код $code)")
        }
    }

    private suspend fun infoResponse(ip: String, port: Int, authorizeIfNeeded: Boolean): JSONObject {
        var (http, json) = call(ip, port, "OTHER_INFO", JSONObject(), 8)
        if (authorizeIfNeeded && json.optInt("resultCode", http) == 401) {
            authorize(ip, port, null)
            val retried = call(ip, port, "OTHER_INFO", JSONObject(), 8)
            http = retried.first
            json = retried.second
        }
        val code = json.optInt("resultCode", http)
        if (http != 200 || code != 200 || json.optString("type") != "OTHER_INFO")
            throw CatalogFailure("smartx", SmartXProtocol.problem(code, "OTHER_INFO"))
        return json
    }

    override suspend fun info(ip: String, port: Int): SmartXInfo =
        parseInfo(ip, port, infoResponse(ip, port, authorizeIfNeeded = true))

    private fun parseInfo(ip: String, port: Int, json: JSONObject): SmartXInfo {
        val methods = json.getJSONArray("list_payment_method")
        return SmartXInfo(SmartXTarget(ip, json.getString("registerNumberSKO"), json.getString("serialNumberSKO"), port),
            json.getBoolean("shift_status"), (0 until methods.length()).any { methods.getString(it) == "INTERNAL" },
            json.optLong("number_shift").takeIf { it > 0 },
            json.optString("date_open_shift").takeIf { it.isNotBlank() && it != "null" },
            json.optString("date_last_close_shift").takeIf { it.isNotBlank() && it != "null" },
            json.cashBalance("cash_in_shift"),
            listOf("USD", "EUR", "RUB").filterNot { json.isNull("${it.lowercase()}_cash_in_shift") }
                .associateWith { json.cashBalance("${it.lowercase()}_cash_in_shift") })
    }

    internal suspend fun terminalStatus(target: SmartXTarget): SmartXTerminalStatus {
        val details = infoResponse(target.ip, target.port, authorizeIfNeeded = false)
        val info = parseInfo(target.ip, target.port, details)
        if (info.target != target) throw CatalogFailure("smartx", "По этому адресу отвечает другое СКО")
        if (!info.open) return SmartXTerminalStatus(info, details)
        return try {
            val (http, report) = call(target.ip, target.port, "X_REPORT", JSONObject().put("printCheque", false), 8)
            val code = report.optInt("resultCode", http)
            if (http != 200 || code != 200 || report.optString("type") != "X_REPORT")
                throw CatalogFailure("smartx", SmartXProtocol.problem(code, "X_REPORT"))
            val reportOpenedAt = report.optString("dateOpenShift")
            val matchesShift = info.openedAt?.let { openedAt ->
                openedAt == reportOpenedAt || runCatching {
                    java.time.OffsetDateTime.parse(openedAt).isEqual(java.time.OffsetDateTime.parse(reportOpenedAt))
                }.getOrDefault(false)
            } ?: true
            if (report.optString("registerNumberSKO") != target.register || !matchesShift)
                throw CatalogFailure("smartx", "Смена на F20 изменилась. Обновите данные терминала")
            SmartXTerminalStatus(info, details, report)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: CatalogFailure) {
            SmartXTerminalStatus(info, details, reportError = e.message)
        } catch (_: Exception) {
            SmartXTerminalStatus(info, details, reportError = "Не удалось получить X-отчёт от F20")
        }
    }

    private fun JSONObject.cashBalance(key: String): Long? = optString(key).toBigDecimalOrNull()
        ?.let { runCatching { it.movePointRight(2).longValueExact() }.getOrNull() }
        ?.takeIf { it in 0..9_999_999_999_999L }

    override suspend fun sale(target: SmartXTarget, payload: JSONObject, amount: Long, method: String, given: Long?,
        observe: ((SmartXExchange) -> Unit)?): SmartXResult {
        val trace = observe?.let { SmartXExchange(payload.toString(2)) }
        if (trace != null) observe?.invoke(trace)
        val (http, json) = call(target.ip, target.port, "SALE", payload, 100)
        if (trace != null) {
            val response = runCatching { smartXDiagnosticResponse(json) }.getOrNull()
            observe?.invoke(trace.copy(http = http, response = response))
        }
        return SmartXProtocol.saleResult(http, json, target.register, amount, method, given)
    }

    override suspend fun status(target: SmartXTarget, operation: String, amount: Long, method: String, given: Long?,
        observe: ((SmartXExchange) -> Unit)?): SmartXResult {
        if (info(target.ip, target.port).target != target) throw CatalogFailure("smartx", "По этому адресу отвечает другое СКО")
        val payload = JSONObject().put("operationId", operation)
        val trace = observe?.let { SmartXExchange(payload.toString(2), command = "OPERATION_ID") }
        if (trace != null) observe?.invoke(trace)
        val (http, json) = call(target.ip, target.port, "OPERATION_ID", payload, 8)
        if (trace != null) observe?.invoke(trace.copy(http = http, response = runCatching { smartXDiagnosticResponse(json) }.getOrNull()))
        return SmartXProtocol.statusResult(http, json, operation, amount, method, given)
    }
}
