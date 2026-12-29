package org.expiravo.open

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val green=Color(0xFF11624C)
private val palette=lightColorScheme(primary=green,onPrimary=Color.White,background=Color(0xFFF1F7F3),surface=Color.White,onSurface=Color(0xFF182D27))
class MainActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);setContent{MaterialTheme(colorScheme=palette){DiaryScreen()}}}
}
private data class Entry(val barcode:String="",val name:String="",val expiry:String=today(),val check:String=today(),val type:String="Use by",val qty:String="1",val location:String="")
private fun dateLabel(s:String)=runCatching{LocalDate.parse(s).format(DateTimeFormatter.ofPattern("dd MMM yyyy",Locale.UK))}.getOrDefault(s)

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun DiaryScreen(){
    val context=LocalContext.current
    val repo=remember{DiaryRepository(DiaryDb.get(context))}
    val prefs=remember{context.getSharedPreferences("settings",Context.MODE_PRIVATE)}
    val scope=rememberCoroutineScope()
    var localName by remember{mutableStateOf(prefs.getString("staffName","")?:"")}
    var session by remember{mutableStateOf<SharedSession?>(null)}
    var tab by remember{mutableStateOf("Checks")}
    var search by remember{mutableStateOf("")}
    var filter by remember{mutableStateOf("Due")}
    var message by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var entry by remember{mutableStateOf<Entry?>(null)}
    var actionBatch by remember{mutableStateOf<Batch?>(null)}
    var settings by remember{mutableStateOf(false)}
    var staffDialog by remember{mutableStateOf(false)}
    var discardDialog by remember{mutableStateOf(false)}
    var restoreDialog by remember{mutableStateOf(false)}
    var alerts by remember{mutableStateOf(prefs.getBoolean("alerts",false))}
    val shared=session
    val w=if(shared==null)LOCAL else workspaceFor(shared.base,shared.userId)
    val actor=shared?.name?:localName.trim()
    val observedBatches by remember(w){repo.dao.batches(w)}.collectAsState(initial=emptyList())
    val batches=observedBatches.filter{it.workspace==w}
    val observedProducts by remember(w){repo.dao.products(w)}.collectAsState(initial=emptyList())
    val products=observedProducts.filter{it.workspace==w}
    val observedAudit by remember(w){repo.dao.audits(w)}.collectAsState(initial=emptyList())
    val audit=observedAudit.filter{it.workspace==w}
    val observedPending by remember(w){repo.dao.pendingFlow(w)}.collectAsState(initial=emptyList())
    val pending=observedPending.filter{it.workspace==w}
    val due=batches.filter{it.status=="Pending"&&it.checkDate<=today()}
    val overdue=due.count{it.checkDate<today()}
    val todayDue=due.size-overdue
    val upcoming=batches.count{it.status=="Pending"&&it.checkDate>today()}
    val completed=batches.count{it.status!="Pending"}
    fun runTask(block:suspend ()->Unit){
        if(busy)return
        busy=true;message=""
        scope.launch{try{block()}catch(e:Exception){message=e.message?:"Operation failed. Please retry."}finally{busy=false}}
    }
    fun sync(){val s=session?:return;runTask{syncShared(repo,s);message="Shared diary synchronised."}}
    fun find(code:String){
        if(code.isBlank())return
        runTask{
            val cached=repo.dao.product(w,code)
            val found=cached?.name?:runCatching{lookupOff(code)}.getOrNull()
            if(entry?.barcode==code)entry=entry?.copy(name=found?:entry!!.name)
            message=if(found!=null)"Product recognised. Confirm its details." else "Not recognised or offline. Enter the name manually."
        }
    }
    val scanner=rememberLauncherForActivityResult(ScanContract()){result->
        val code=result.contents
        if(!code.isNullOrBlank()){entry=(entry?:Entry()).copy(barcode=code);find(code)}
    }
    fun startScan(){if(actor.isBlank()){settings=true;message="Enter your staff name first.";return}
        entry=Entry();scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.ONE_D_CODE_TYPES).setPrompt("Align the product barcode").setBeepEnabled(true).setOrientationLocked(false))
    }
    val notificationPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        alerts=granted;prefs.edit().putBoolean("alerts",granted).apply()
        if(granted)ReminderWorker.schedule(context) else message="Notification permission was denied."
    }
    fun toggleAlerts(){
        if(alerts){ReminderWorker.cancel(context);alerts=false;prefs.edit().putBoolean("alerts",false).apply()}
        else if(Build.VERSION.SDK_INT>=33&&ContextCompat.checkSelfPermission(context,Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else{alerts=true;prefs.edit().putBoolean("alerts",true).apply();ReminderWorker.schedule(context)}
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->
        if(uri!=null)runTask{
            val all=repo.dao.allBatches(LOCAL);val a=repo.dao.allAudits(LOCAL);val p=repo.dao.allProducts(LOCAL)
            val data=JSONObject().put("schema",1).put("batches",JSONArray().apply{all.forEach{put(it.json())}})
                .put("audit",JSONArray().apply{a.forEach{put(it.json())}})
                .put("products",JSONArray().apply{p.forEach{put(JSONObject().put("barcode",it.barcode).put("name",it.name))}})
            withContext(Dispatchers.IO){context.contentResolver.openOutputStream(uri)?.use{it.write(data.toString(2).toByteArray())}?:error("Unable to open file")}
            message="Local backup exported. Keep it private; it includes staff names and notes."
        }
    }
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)runTask{
            val data=withContext(Dispatchers.IO){
                val bytes=context.contentResolver.openInputStream(uri)?.use{val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192);while(true){val n=it.read(buffer);if(n<0)break;out.write(buffer,0,n);require(out.size()<=5_000_000){"Backup exceeds 5 MB."}};out.toByteArray()}?:error("Unable to open backup")
                require(bytes.size<=5_000_000){"Backup exceeds 5 MB."}
                JSONObject(bytes.toString(Charsets.UTF_8))
            }
            require(data.getInt("schema")==1){"Unsupported backup format"}
            val b=data.getJSONArray("batches");val a=data.getJSONArray("audit");val p=data.getJSONArray("products")
            repo.db.withTransaction {
                require(repo.dao.allBatches(LOCAL).isEmpty()&&repo.dao.allAudits(LOCAL).isEmpty()&&repo.dao.allProducts(LOCAL).isEmpty()){"Restore only into an empty offline diary; existing records were not changed."}
                for(i in 0 until b.length()){
                    val item=b.getJSONObject(i).toBatch(LOCAL)
                    require(item.id.isNotBlank()&&item.name.isNotBlank()&&validDate(item.expiry)&&validDate(item.checkDate)&&item.checkDate<=item.expiry&&item.quantity in 1..100000&&item.revision>=0&&item.status in listOf("Pending","Checked","Removed","Other action")&&item.dateType in listOf("Use by","Best before","Other check")){"Invalid batch in backup"}
                    require(repo.dao.batch(LOCAL,item.id)==null){"Duplicate batch ID"}
                    repo.dao.putBatch(item)
                }
                for(i in 0 until p.length()){val item=p.getJSONObject(i);val code=item.getString("barcode");val label=item.getString("name");require(code.isNotBlank()&&label.isNotBlank());repo.dao.putProduct(Product(LOCAL,code,label))}
                for(i in 0 until a.length()){val item=a.getJSONObject(i).toAudit(LOCAL);require(item.id.isNotBlank()&&item.actor.isNotBlank());java.time.Instant.parse(item.at);repo.dao.putAudit(item)}
            }
            message="Local backup restored."
        }
    }
    Scaffold(containerColor=palette.background,topBar={
        TopAppBar(title={Column{Text("Expiravo",fontWeight=FontWeight.Bold,color=green);Text(if(shared==null)"Offline diary" else "Shared diary · ${shared.role}",style=MaterialTheme.typography.labelMedium)}},
            actions={if(shared!=null)IconButton(onClick={sync()},enabled=!busy){Icon(Icons.Default.Refresh,"Synchronise")};IconButton(onClick={settings=true}){Icon(Icons.Default.Settings,"Settings")}},colors=TopAppBarDefaults.topAppBarColors(containerColor=palette.background))
    },bottomBar={
        NavigationBar(containerColor=Color.White){listOf("Checks" to Icons.Default.CheckCircle,"Products" to Icons.Default.Inventory2,"Overview" to Icons.Default.Dashboard).forEach{(label,icon)->
            NavigationBarItem(selected=tab==label,onClick={tab=label;search=""},icon={Icon(icon,null)},label={Text(label)})
        }}
    }){padding->
        LazyColumn(Modifier.fillMaxSize().padding(padding),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item{
                Text(when(tab){"Checks"->"Daily date checks";"Products"->"Product library";else->"Management overview"},style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
                Text(if(actor.isBlank())"Set your staff name to get started." else "Staff: $actor",style=MaterialTheme.typography.bodyMedium)
                if(shared!=null)Text("${pending.size} pending changes · Sync when connected",style=MaterialTheme.typography.labelMedium)
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(message.isNotBlank())Surface(color=Color(0xFFD9EDE2),shape=MaterialTheme.shapes.medium,modifier=Modifier.fillMaxWidth()){Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically){Text(message,Modifier.weight(1f));IconButton(onClick={message=""}){Icon(Icons.Default.Close,"Dismiss")}}}
            }
            if(tab=="Checks"||tab=="Overview"){
                item{Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){Metric("Overdue",overdue,Color(0xFF9B2626),Modifier.weight(1f));Metric("Due today",todayDue,Color(0xFF9B5C00),Modifier.weight(1f))}}
                item{Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){Metric("Upcoming",upcoming,green,Modifier.weight(1f));Metric("Completed",completed,green,Modifier.weight(1f))}}
            }
            if(tab=="Checks"||tab=="Products"){
                item{
                    Button(onClick={startScan()},enabled=!busy,modifier=Modifier.fillMaxWidth().height(54.dp)){Icon(Icons.Default.QrCodeScanner,null);Spacer(Modifier.width(8.dp));Text("Scan product")}
                    OutlinedButton(onClick={if(actor.isBlank())settings=true else entry=Entry()},enabled=!busy,modifier=Modifier.fillMaxWidth()){Text("+ Add manually")}
                    OutlinedTextField(search,{search=it},label={Text("Search products")},singleLine=true,modifier=Modifier.fillMaxWidth())
                }
            }
            if(tab=="Checks"){
                item{Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){listOf("Due","Overdue","Upcoming").forEach{f->FilterChip(selected=filter==f,onClick={filter=f},label={Text(f)})}};Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){listOf("Today","Completed","All").forEach{f->FilterChip(selected=filter==f,onClick={filter=f},label={Text(f)})}}}
                val shown=batches.filter{b->(b.name+" "+b.barcode+" "+b.location).contains(search,true)&&when(filter){"Due"->b.status=="Pending"&&b.checkDate<=today();"Overdue"->b.status=="Pending"&&b.checkDate<today();"Today"->b.status=="Pending"&&b.checkDate==today();"Upcoming"->b.status=="Pending"&&b.checkDate>today();"Completed"->b.status!="Pending";else->true}}
                if(shown.isEmpty())item{Text("No matching checks. Scan or add a product to get started.",Modifier.padding(12.dp))}
                items(shown,key={it.id}){b->BatchCard(b,!busy&&actor.isNotBlank()){actionBatch=b}}
            }else if(tab=="Products"){
                val shown=products.filter{(it.name+" "+it.barcode).contains(search,true)}
                if(shown.isEmpty())item{Text("No saved products yet. Barcode products are remembered automatically.")}
                items(shown,key={it.barcode}){p->Card(Modifier.fillMaxWidth()){Column(Modifier.padding(16.dp)){Text(p.name,fontWeight=FontWeight.Bold);Text(p.barcode);OutlinedButton(onClick={if(actor.isBlank())settings=true else entry=Entry(barcode=p.barcode,name=p.name)},enabled=!busy){Text("Add batch")}}}}
            }else{
                if(shared?.role=="admin")item{OutlinedButton(onClick={staffDialog=true},enabled=!busy){Text("Create staff account")}}
                item{Text("Upcoming checks",style=MaterialTheme.typography.titleLarge)}
                items(batches.filter{it.status=="Pending"}.take(30),key={"up"+it.id}){b->BatchCard(b,!busy&&actor.isNotBlank()){actionBatch=b}}
                item{Text("Audit history",style=MaterialTheme.typography.titleLarge)}
                if(audit.isEmpty())item{Text("No activity yet.")}
                items(audit,key={it.id}){a->Card(Modifier.fillMaxWidth()){Column(Modifier.padding(14.dp)){Text(a.name,fontWeight=FontWeight.Bold);Text("${a.action} · ${a.actor}");Text(a.at,style=MaterialTheme.typography.bodySmall);if(a.note.isNotBlank())Text(a.note)}}}
            }
        }
    }
    entry?.let{e->
        AlertDialog(onDismissRequest={if(!busy)entry=null},title={Text("Record a batch")},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedTextField(e.barcode,{entry=e.copy(barcode=it)},label={Text("Barcode (optional)")},singleLine=true)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){OutlinedButton(onClick={find(e.barcode)},enabled=!busy){Text("Find")};OutlinedButton(onClick={scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.ONE_D_CODE_TYPES))},enabled=!busy){Text("Scan")}}
                if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
                OutlinedTextField(e.name,{entry=e.copy(name=it)},label={Text("Product name")},singleLine=true)
                listOf("Use by","Best before","Other check").forEach{t->Row(verticalAlignment=Alignment.CenterVertically){RadioButton(selected=e.type==t,onClick={entry=e.copy(type=t)});Text(t)}}
                DateField("Expiry date",e.expiry){entry=e.copy(expiry=it,check=it)}
                DateField("Check date",e.check){entry=e.copy(check=it)}
                OutlinedTextField(e.qty,{entry=e.copy(qty=it)},label={Text("Quantity")},singleLine=true)
                OutlinedTextField(e.location,{entry=e.copy(location=it)},label={Text("Shelf / location")})
            }
        },confirmButton={Button(onClick={
            runTask{
                val qty=e.qty.toIntOrNull()?:error("Quantity must be a whole number.")
                repo.add(Batch(w,uid(),e.barcode.trim(),e.name.trim(),e.expiry,e.check,e.type,qty,e.location.trim()),actor)
                entry=null;message="Batch saved on device."
                if(shared!=null)runCatching{syncShared(repo,shared)}.onSuccess{message="Batch saved and synced."}.onFailure{message="Saved offline. Sync when connected: ${it.message}"}
            }
        },enabled=!busy&&e.name.isNotBlank()&&validDate(e.expiry)&&validDate(e.check)&&e.check<=e.expiry&&e.qty.toIntOrNull()?.let{it in 1..100000}==true){Text("Save batch")}},dismissButton={TextButton(onClick={entry=null},enabled=!busy){Text("Cancel")}})
    }
    actionBatch?.let{b->
        var note by remember(b.id){mutableStateOf("")}
        AlertDialog(onDismissRequest={if(!busy)actionBatch=null},title={Text(b.name)},text={Column{
            Text("${b.dateType} · ${dateLabel(b.expiry)}");OutlinedTextField(note,{note=it},label={Text("Action note (optional)")})
            if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
            listOf("Checked","Removed","Other action").forEach{a->Button(onClick={runTask{
                repo.action(w,b.id,a,note,actor);actionBatch=null;message="Check recorded."
                if(shared!=null)runCatching{syncShared(repo,shared)}.onSuccess{message="Check recorded and synced."}.onFailure{message="Recorded offline; sync when connected: ${it.message}"}
            }},enabled=!busy,modifier=Modifier.fillMaxWidth()){Text(a)}}
        }},confirmButton={TextButton(onClick={actionBatch=null},enabled=!busy){Text("Close")}})
    }
    if(settings){
        var name by remember{mutableStateOf(localName)}
        var base by remember{mutableStateOf(prefs.getString("server","")?:"")}
        var user by remember{mutableStateOf("")}
        var password by remember{mutableStateOf("")}
        AlertDialog(onDismissRequest={if(!busy)settings=false},title={Text("Settings & staff")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Offline mode",fontWeight=FontWeight.Bold);Text("Local staff names are self-reported, not verified accounts.");Text("Barcode lookup: Open Food Facts (openfoodfacts.org), ODbL.",style=MaterialTheme.typography.bodySmall)
            OutlinedTextField(name,{name=it},label={Text("Staff name")},singleLine=true)
            OutlinedButton(onClick={localName=name.trim();prefs.edit().putString("staffName",localName).apply();settings=false},enabled=name.isNotBlank()&&!busy){Text("Save staff name")}
            Row(verticalAlignment=Alignment.CenterVertically){Text("Daily reminder (around 7am UK)",Modifier.weight(1f));Switch(checked=alerts,onCheckedChange={toggleAlerts()})}
            if(shared==null){
                OutlinedButton(onClick={export.launch("expiravo-backup.json")},enabled=!busy){Text("Export local backup")}
                OutlinedButton(onClick={restoreDialog=true},enabled=!busy){Text("Restore local backup")}
                HorizontalDivider();Text("Optional shared workspace",fontWeight=FontWeight.Bold);Text("Connect to your own HTTPS server. Local diary stays separate.")
                OutlinedTextField(base,{base=it},label={Text("HTTPS server URL")},singleLine=true)
                OutlinedTextField(user,{user=it},label={Text("Staff username")},singleLine=true)
                OutlinedTextField(password,{password=it},label={Text("Password")},visualTransformation=PasswordVisualTransformation(),singleLine=true)
                Button(onClick={runTask{
                    val s=loginShared(base,user,password);password="";session=s;prefs.edit().putString("server",s.base).apply()
                    runCatching{syncShared(repo,s)}.onFailure{message="Signed in; sync pending: ${it.message}"}
                    settings=false
                }},enabled=!busy&&base.isNotBlank()&&user.isNotBlank()&&password.isNotBlank()){Text("Sign in to shared diary")}
            }else{
                Text("Signed in as ${shared.name}.")
                if(pending.isNotEmpty())OutlinedButton(onClick={discardDialog=true},enabled=!busy){Text("Resolve sync conflict") }
                OutlinedButton(onClick={runTask{runCatching{logoutShared(shared)};session=null;settings=false;message="Signed out. Unsynced records remain on this device."}},enabled=!busy){Text("Sign out")}
            }
            if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
        }},confirmButton={TextButton(onClick={settings=false},enabled=!busy){Text("Done")}})
    }
    if(restoreDialog)AlertDialog(onDismissRequest={restoreDialog=false},title={Text("Restore backup")},text={Text("Restoration is allowed only into an empty offline diary. Backups may contain private staff names and notes.")},confirmButton={Button(onClick={restoreDialog=false;restore.launch(arrayOf("application/json","application/octet-stream"))}){Text("Choose backup")}},dismissButton={TextButton(onClick={restoreDialog=false}){Text("Cancel")}})
    if(discardDialog&&shared!=null)AlertDialog(onDismissRequest={discardDialog=false},title={Text("Discard unsynced changes?")},text={Text("This replaces your local shared cache with the server's records. Unsynced checks and batches may be permanently lost. Already synced records and the separate offline diary are not affected.")},confirmButton={Button(onClick={discardDialog=false;runTask{syncShared(repo,shared,discardPending=true);message="Server diary restored."}}){Text("Discard and refresh")}},dismissButton={TextButton(onClick={discardDialog=false}){Text("Cancel")}})
    if(staffDialog&&shared?.role=="admin"){
        var username by remember{mutableStateOf("")};var staffName by remember{mutableStateOf("")};var password by remember{mutableStateOf("")}
        AlertDialog(onDismissRequest={if(!busy)staffDialog=false},title={Text("Create staff account")},text={Column{
            OutlinedTextField(username,{username=it},label={Text("Username")});OutlinedTextField(staffName,{staffName=it},label={Text("Name")});OutlinedTextField(password,{password=it},label={Text("Password (at least 12 characters)")},visualTransformation=PasswordVisualTransformation())
            if(message.isNotBlank())Text(message)
        }},confirmButton={Button(onClick={runTask{addStaff(shared,username,staffName,password);staffDialog=false;message="Staff account created."}},enabled=!busy&&username.isNotBlank()&&staffName.isNotBlank()&&password.length>=12){Text("Create")}},dismissButton={TextButton(onClick={staffDialog=false},enabled=!busy){Text("Cancel")}})
    }
}
@Composable private fun Metric(label:String,value:Int,color:Color,modifier:Modifier=Modifier){
    Card(modifier,colors=CardDefaults.cardColors(containerColor=Color.White)){Column(Modifier.padding(16.dp)){Text(label,color=color,fontWeight=FontWeight.Medium);Text(value.toString(),style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Bold)}}
}
@Composable private fun BatchCard(b:Batch,enabled:Boolean,action:()->Unit){
    Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=Color.White)){Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
        Text(b.name,fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleMedium)
        Text("${b.dateType}: ${dateLabel(b.expiry)} · ${b.quantity} units")
        Text("Check: ${dateLabel(b.checkDate)} · ${b.location.ifBlank{"Unspecified shelf"}}")
        Text(if(b.status!="Pending")b.status else if(b.checkDate<today())"Overdue" else if(b.checkDate==today())"Due today" else "Upcoming",fontWeight=FontWeight.Medium,color=if(b.checkDate<today()&&b.status=="Pending")Color(0xFF9B2626) else green)
        if(b.status=="Pending")OutlinedButton(onClick=action,enabled=enabled){Text("Record check")}
    }}
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun DateField(label:String,value:String,onChange:(String)->Unit){
    var open by remember{mutableStateOf(false)}
    OutlinedButton(onClick={open=true},modifier=Modifier.fillMaxWidth()){Icon(Icons.Default.DateRange,null);Spacer(Modifier.width(8.dp));Text("$label: ${dateLabel(value)}")}
    if(open){
        val millis=LocalDate.parse(value).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        val state=rememberDatePickerState(initialSelectedDateMillis=millis)
        DatePickerDialog(onDismissRequest={open=false},confirmButton={TextButton(onClick={state.selectedDateMillis?.let{onChange(java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneOffset.UTC).toLocalDate().toString())};open=false}){Text("OK")}},dismissButton={TextButton(onClick={open=false}){Text("Cancel")}}){DatePicker(state=state)}
    }
}
