package org.expiravo.open

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import java.time.ZonedDateTime
import java.time.Duration
import java.time.LocalTime
import java.util.concurrent.TimeUnit

class ReminderWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params){
    override suspend fun doWork():Result{
        val c=applicationContext
        return try{
            val count=DiaryDb.get(c).diary().dueCount(today())
            if(count>0 && (Build.VERSION.SDK_INT<33 || ContextCompat.checkSelfPermission(c,Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)){
                val nm=c.getSystemService(NotificationManager::class.java)
                nm.createNotificationChannel(NotificationChannel("expiry","Expiry reminders",NotificationManager.IMPORTANCE_DEFAULT))
                val intent=PendingIntent.getActivity(c,0,Intent(c,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                nm.notify(100,NotificationCompat.Builder(c,"expiry").setSmallIcon(R.drawable.ic_expiravo).setContentTitle("Expiravo: daily date checks").setContentText("There are checks due in saved workspaces. Open your diary.").setContentIntent(intent).setAutoCancel(true).build())
            }
            schedule(c,ExistingWorkPolicy.APPEND_OR_REPLACE);Result.success()
        }catch(e:Exception){Result.retry()}
    }
    companion object {
        fun schedule(c:Context,policy:ExistingWorkPolicy=ExistingWorkPolicy.KEEP){
            val now=ZonedDateTime.now(UK)
            var next=now.toLocalDate().atTime(LocalTime.of(7,0)).atZone(UK)
            if(!next.isAfter(now))next=next.plusDays(1)
            val delay=Duration.between(now,next).toMillis()
            val work=OneTimeWorkRequestBuilder<ReminderWorker>().setInitialDelay(delay,TimeUnit.MILLISECONDS).build()
            WorkManager.getInstance(c).enqueueUniqueWork("daily-date-checks",policy,work)
        }
        fun cancel(c:Context)=WorkManager.getInstance(c).cancelUniqueWork("daily-date-checks")
    }
}
