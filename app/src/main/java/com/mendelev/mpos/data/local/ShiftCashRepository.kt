package com.mendelev.mpos.data.local

import androidx.room.withTransaction
import com.mendelev.mpos.core.operations.InstallationGate
import com.mendelev.mpos.domain.catalog.*
import com.mendelev.mpos.domain.shift.*
import com.mendelev.mpos.smartx.SmartXTarget
import org.json.*
import java.time.Clock
import java.util.UUID

object ShiftCashCodec {
    const val KEY="shift_cash"
    fun encode(rows: List<ShiftCashMovement>)=JSONObject().put("version",1).put("items",JSONArray(rows.map {m->val c=m.command;JSONObject().put("id",m.id).put("commandId",c.commandId).put("shiftId",c.shiftId).put("revision",c.revision).put("actorId",c.actorId).put("type",c.type).put("amount",c.amount).put("note",c.note).put("at",m.at).put("before",m.before).put("after",m.after)})).toString()
    fun decode(raw: String): List<ShiftCashMovement> =try {decodeObject(JSONObject(raw))}
        catch(_:Exception) {throw CatalogFailure("cashFormat","Не удалось прочитать движения наличных. Данные не сброшены")}
    internal fun decodeObject(j: JSONObject): List<ShiftCashMovement> =try {
        require(j.get("version") is Number && j.get("version").toString()=="1");val a=j.getJSONArray("items")
        fun long(o: JSONObject,k: String): Long {require(o.get(k) is Number);return o.get(k).toString().toLong()}
        (0 until a.length()).map {i->val m=a.getJSONObject(i);ShiftCashMovement(m.getString("id"),ShiftCashCommand(m.getString("commandId"),m.getString("shiftId"),long(m,"revision"),m.getString("actorId"),m.getString("type"),long(m,"amount"),m.getString("note")),long(m,"at"),long(m,"before"),long(m,"after")).also(ShiftCashRules::validate)}.also {rows->require(rows.map {it.id}.distinct().size==rows.size && rows.map {it.command.commandId}.distinct().size==rows.size)}
    } catch(_:Exception) {throw CatalogFailure("cashFormat","Не удалось прочитать движения наличных. Данные не сброшены")}
    suspend fun all(db: CatalogDatabase): List<ShiftCashMovement> = ShiftCashRecordStore(db).all()
}
interface ShiftCashAccess {
    suspend fun history(id: String): List<ShiftCashMovement>
    suspend fun outcome(c: ShiftCashCommand): String?
    suspend fun commit(c: ShiftCashCommand): String
}
class ShiftCashRepository(private val db: CatalogDatabase,private val clock: Clock=Clock.systemDefaultZone(),private val afterWrite: (() -> Unit)?=null,private val afterCommit: (() -> Unit)?=null,
    private val terminalTarget: ()->SmartXTarget?={null}): ShiftCashAccess {
    override suspend fun history(id: String)=db.withTransaction {ShiftCashRecordStore(db).inShifts(listOf(id)).sortedWith(compareByDescending<ShiftCashMovement> {it.at}.thenByDescending {it.id})}
    override suspend fun outcome(c: ShiftCashCommand): String? = db.withTransaction {c.validate();db.catalog().result(c.commandId)?.let {if(it.fingerprint!=c.fingerprint()) throw CatalogFailure("conflict","Команда уже использована для другой операции");check(ShiftCashRecordStore(db).movement(it.resultId)?.command==c) {"Не найден сохранённый результат наличных"};it.resultId}}
    override suspend fun commit(c: ShiftCashCommand): String {
        val target = terminalTarget()
        if (target == null) return commitLocal(c)
        outcome(c)?.let { return it }
        val kind = if(c.type=="deposit") RegisterKind.DEPOSIT else RegisterKind.WITHDRAW
        return SmartXRegister(db,ShiftRepository(db,clock),this)
            .start(RegisterCommand(kind,c.commandId,c.revision,c.shiftId,c.actorId,c.amount,note=c.note),target)
    }
    internal fun movement(c: ShiftCashCommand,s: ShiftSnapshot): ShiftCashMovement {
        c.validate()
        val active=s.active
        if(s.revision!=c.revision || active?.id!=c.shiftId) throw CatalogFailure("conflict","Смена изменилась. Откройте операцию заново")
        if(active.actorId!=c.actorId) throw CatalogFailure("owner","Недопустимый оператор наличных")
        val at=clock.millis();require(at>=active.openedAt)
        return ShiftCashMovement(UUID.randomUUID().toString(),c,at,s.currentCash,ShiftCashRules.after(s.currentCash,c.type,c.amount)).also(ShiftCashRules::validate)
    }
    internal suspend fun commitLocal(c: ShiftCashCommand,attempt: RegisterAttempt?=null): String {
        c.validate()
        val id=InstallationGate.write {db.withTransaction {
            outcome(c)?.let {return@withTransaction it}
            SmartXRegisterStore(db).consume(attempt,c.commandId)
            val s=ShiftRepository(db,clock).snapshot()
            SplitPaymentRepository(db).requireNone()
            val m=movement(c,s)
            ShiftCashRecordStore(db).append(m) {afterWrite?.invoke()}
            db.shifts().register(ShiftRegisterEntity(revision=Math.addExact(s.revision,1),lastShiftId=c.shiftId));afterWrite?.invoke()
            db.catalog().result(ResultEntity(c.commandId,c.fingerprint(),m.id));afterWrite?.invoke()
            db.catalog().audit(AuditEntity(UUID.randomUUID().toString(),c.commandId,c.actorId,"shift.cash.${c.type}",m.id,m.at));afterWrite?.invoke()
            m.id
        }}
        afterCommit?.invoke();return id
    }
}
