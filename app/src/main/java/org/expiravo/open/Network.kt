package org.expiravo.open

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.security.MessageDigest

data class SharedSession(val base:String,val token:String,val name:String,val role:String,val userId:String)
fun workspaceFor(base:String,userId:String):String="shared:"+MessageDigest.getInstance("SHA-256").digest((base+"\n"+userId).toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
fun normalizedBase(s:String):String {
    val url=URL(s.trim().trimEnd('/'))
    require(url.protocol=="https" && url.host.isNotBlank() && url.userInfo==null && url.query==null && url.ref==null){"Enter a valid HTTPS server URL."}
    return url.toString().trimEnd('/')
}
private suspend fun request(url:String, body:JSONObject?=null, token:String?=null, agent:String="ExpiravoOpen/0.1 (retail expiry diary)"):JSONObject=withContext(Dispatchers.IO){
    val c=URL(url).openConnection() as HttpURLConnection
    c.connectTimeout=10000;c.readTimeout=15000;c.instanceFollowRedirects=false
    c.setRequestProperty("Accept","application/json");c.setRequestProperty("User-Agent",agent)
    if(token!=null)c.setRequestProperty("Authorization","Bearer "+token)
    try {
        if(body!=null){c.requestMethod="POST";c.doOutput=true;c.setRequestProperty("Content-Type","application/json");c.outputStream.use{it.write(body.toString().toByteArray(Charsets.UTF_8))}}
        val status=c.responseCode
        val stream=if(status in 200..299)c.inputStream else c.errorStream
        val result=stream?.bufferedReader()?.use{it.readText()}?.let{runCatching{JSONObject(it)}.getOrNull()}?:JSONObject()
        if(status !in 200..299)error(result.optString("error","Request failed ($status)"))
        result
    } finally {c.disconnect()}
}
suspend fun lookupOff(barcode:String):String?{
    if(!barcode.matches(Regex("[0-9]{8,14}")))return null
    val result=request("https://world.openfoodfacts.org/api/v2/product/"+URLEncoder.encode(barcode,"UTF-8")+".json?fields=product_name,product_name_en")
    val p=result.optJSONObject("product")?:return null
    return p.optString("product_name_en").ifBlank{p.optString("product_name")}.take(200).takeIf{it.isNotBlank()}
}
suspend fun loginShared(base:String,user:String,password:String):SharedSession{
    val b=normalizedBase(base)
    val reply=request("$b/login",JSONObject().put("username",user).put("password",password))
    return SharedSession(b,reply.getString("token"),reply.getString("name"),reply.getString("role"),reply.getString("userId"))
}
suspend fun syncShared(repo:DiaryRepository,session:SharedSession,discardPending:Boolean=false){
    val w=workspaceFor(session.base,session.userId)
    // A snapshot is applied only after every submitted operation is accepted.
    // A concurrent conflict keeps local changes pending rather than silently losing them.
    val pending=repo.dao.pending(w)
    val ops=JSONArray();if(!discardPending)pending.forEach{ops.put(JSONObject(it.payload))}
    val response=request("${session.base}/sync",JSONObject().put("operations",ops),session.token)
    val batches=response.getJSONArray("batches"); val products=response.getJSONArray("products");val audits=response.getJSONArray("audits")
    repo.db.withTransaction{
        repo.dao.clearBatches(w);repo.dao.clearProducts(w);repo.dao.clearAudits(w)
        for(i in 0 until batches.length())repo.dao.putBatch(batches.getJSONObject(i).toBatch(w))
        for(i in 0 until products.length()){val p=products.getJSONObject(i);repo.dao.putProduct(Product(w,p.getString("barcode"),p.getString("name")))}
        for(i in 0 until audits.length())repo.dao.putAudit(audits.getJSONObject(i).toAudit(w))
        pending.forEach{repo.dao.removePending(w,it.id)}
        // All mutations and sync calls in the UI are serialised.
        check(repo.dao.pending(w).isEmpty()){"New local changes arrived during sync; retry."}
    }
}
suspend fun addStaff(session:SharedSession,username:String,name:String,password:String){
    request("${session.base}/staff",JSONObject().put("username",username).put("name",name).put("password",password),session.token)
}
suspend fun logoutShared(session:SharedSession){request("${session.base}/logout",JSONObject(),session.token)}
