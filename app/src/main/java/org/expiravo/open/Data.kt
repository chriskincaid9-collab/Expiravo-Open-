package org.expiravo.open

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate
import java.time.ZoneId
import java.time.Instant
import java.util.UUID
import org.json.JSONObject

const val LOCAL = "local"
val UK: ZoneId = ZoneId.of("Europe/London")
fun today(): String = LocalDate.now(UK).toString()
fun uid(): String = UUID.randomUUID().toString()
fun validDate(s: String): Boolean = runCatching { LocalDate.parse(s).toString() == s }.getOrDefault(false)

@Entity(primaryKeys = ["workspace","id"])
data class Batch(val workspace: String, val id: String, val barcode: String, val name: String,
    val expiry: String, val checkDate: String, val dateType: String, val quantity: Int,
    val location: String, val status: String = "Pending", val revision: Int = 0)
@Entity(primaryKeys = ["workspace","barcode"])
data class Product(val workspace: String, val barcode: String, val name: String)
@Entity(primaryKeys = ["workspace","id"])
data class Audit(val workspace: String, val id: String, val batchId: String, val name: String,
    val action: String, val actor: String, val at: String, val note: String)
@Entity(primaryKeys = ["workspace","id"])
data class Pending(val workspace: String, val id: String, val created: String, val payload: String)

@Dao interface DiaryDao {
    @Query("SELECT * FROM Batch WHERE workspace=:w ORDER BY checkDate, name") fun batches(w:String): Flow<List<Batch>>
    @Query("SELECT * FROM Product WHERE workspace=:w ORDER BY name") fun products(w:String): Flow<List<Product>>
    @Query("SELECT * FROM Audit WHERE workspace=:w ORDER BY at DESC") fun audits(w:String): Flow<List<Audit>>
    @Query("SELECT * FROM Pending WHERE workspace=:w ORDER BY created,id") fun pendingFlow(w:String): Flow<List<Pending>>
    @Query("SELECT * FROM Pending WHERE workspace=:w ORDER BY created,id") suspend fun pending(w:String): List<Pending>
    @Query("SELECT * FROM Batch WHERE workspace=:w AND id=:id") suspend fun batch(w:String,id:String): Batch?
    @Query("SELECT * FROM Product WHERE workspace=:w AND barcode=:barcode") suspend fun product(w:String,barcode:String): Product?
    @Query("SELECT COUNT(*) FROM Batch WHERE status='Pending' AND checkDate<=:date") suspend fun dueCount(date:String): Int
    @Query("SELECT * FROM Batch WHERE workspace=:w") suspend fun allBatches(w:String):List<Batch>
    @Query("SELECT * FROM Product WHERE workspace=:w") suspend fun allProducts(w:String):List<Product>
    @Query("SELECT * FROM Audit WHERE workspace=:w") suspend fun allAudits(w:String):List<Audit>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun putBatch(item:Batch)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun putProduct(item:Product)
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun putAudit(item:Audit)
    @Insert(onConflict=OnConflictStrategy.ABORT) suspend fun queue(item:Pending)
    @Query("DELETE FROM Pending WHERE workspace=:w AND id=:id") suspend fun removePending(w:String,id:String)
    @Query("DELETE FROM Batch WHERE workspace=:w") suspend fun clearBatches(w:String)
    @Query("DELETE FROM Product WHERE workspace=:w") suspend fun clearProducts(w:String)
    @Query("DELETE FROM Audit WHERE workspace=:w") suspend fun clearAudits(w:String)
}
@Database(entities=[Batch::class,Product::class,Audit::class,Pending::class], version=1, exportSchema=false)
abstract class DiaryDb: RoomDatabase() {
    abstract fun diary():DiaryDao
    companion object {
        @Volatile private var instance:DiaryDb?=null
        fun get(c:Context):DiaryDb=instance?:synchronized(this){instance?:Room.databaseBuilder(c.applicationContext,DiaryDb::class.java,"expiravo-open.db").build().also{instance=it}}
    }
}
fun Batch.json()=JSONObject().put("id",id).put("barcode",barcode).put("name",name).put("expiry",expiry)
    .put("checkDate",checkDate).put("dateType",dateType).put("quantity",quantity).put("location",location).put("status",status).put("revision",revision)
fun JSONObject.toBatch(w:String)=Batch(w,getString("id"),getString("barcode"),getString("name"),getString("expiry"),getString("checkDate"),getString("dateType"),getInt("quantity"),getString("location"),getString("status"),getInt("revision"))
fun Audit.json()=JSONObject().put("id",id).put("batchId",batchId).put("name",name).put("action",action).put("actor",actor).put("at",at).put("note",note)
fun JSONObject.toAudit(w:String)=Audit(w,getString("id"),getString("batchId"),getString("name"),getString("action"),getString("actor"),getString("at"),getString("note"))
fun nextBatch(b:Batch, action:String):Batch {
    require(b.status=="Pending")
    require(action in listOf("Checked","Removed","Other action"))
    return if(action=="Checked" && b.checkDate<b.expiry) b.copy(checkDate=b.expiry,revision=b.revision+1)
    else b.copy(status=action,revision=b.revision+1)
}
class DiaryRepository(val db:DiaryDb) {
    val dao=db.diary()
    suspend fun add(b:Batch,actor:String) = db.withTransaction {
        require(b.name.isNotBlank() && b.name.length<=200 && b.quantity in 1..100000 && b.barcode.length<=64 && b.location.length<=120)
        require(validDate(b.expiry)&&validDate(b.checkDate)&&b.checkDate<=b.expiry)
        require(b.dateType in listOf("Use by","Best before","Other check"))
        val id=uid();val at=Instant.now().toString()
        dao.putBatch(b)
        if(b.barcode.isNotBlank())dao.putProduct(Product(b.workspace,b.barcode,b.name))
        dao.putAudit(Audit(b.workspace,id,b.id,b.name,"Recorded",actor,at,""))
        if(b.workspace!=LOCAL)dao.queue(Pending(b.workspace,id,at,JSONObject().put("id",id).put("kind","add").put("batch",b.json()).toString()))
        Unit
    }
    suspend fun action(w:String,batchId:String,action:String,note:String,actor:String)=db.withTransaction{
        val b=dao.batch(w,batchId)?:error("Batch not found")
        require(note.length<=1000)
        val updated=nextBatch(b,action);val id=uid();val at=Instant.now().toString()
        dao.putBatch(updated)
        dao.putAudit(Audit(w,id,b.id,b.name,action,actor,at,note))
        if(w!=LOCAL)dao.queue(Pending(w,id,at,JSONObject().put("id",id).put("kind","action").put("batchId",batchId).put("revision",b.revision).put("action",action).put("note",note).toString()))
        Unit
    }
}
