package ru.studynotes.sfu.notifications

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
import org.json.JSONObject
import ru.studynotes.sfu.MainActivity
import ru.studynotes.sfu.model.Homework
import java.io.File
import java.time.*
import java.util.concurrent.TimeUnit

class HomeworkNotificationWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val id = inputData.getString("id") ?: return Result.failure()
        val date = inputData.getString("date") ?: return Result.failure()
        val stage = inputData.getString("stage") ?: return Result.failure()
        val ctx = applicationContext
        val h = try {
            val array = JSONObject(String(android.util.AtomicFile(File(ctx.filesDir, "state.json")).readFully(), Charsets.UTF_8)).getJSONArray("homeworks")
            (0 until array.length()).map { array.getJSONObject(it) }.firstOrNull { it.optString("id") == id }
        } catch (_: Exception) { return Result.retry() }
        if (h == null || h.optBoolean("completed") || h.optString("dueDate") != date) return Result.success()
        val due = LocalDate.parse(date)
        val now = LocalDateTime.now()
        val planned = reminderTime(due, stage)
        if (now.isBefore(planned)) return Result.retry()
        if (now.toLocalDate().isAfter(due) || (stage == "eve" && !now.toLocalDate().isBefore(due))) return Result.success()
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return Result.success()
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return Result.success()
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Домашние задания", NotificationManager.IMPORTANCE_DEFAULT))
        val key = key(id, date, stage)
        synchronized(lock) {
            val prefs = ctx.getSharedPreferences("homework_reminders_sent", Context.MODE_PRIVATE)
            if (prefs.getBoolean(key, false)) return Result.success()
            // Persist before delivery: a process restart must not repeat an alert.
            if (!prefs.edit().putBoolean(key, true).commit()) return Result.retry()
            val intent = Intent(ctx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = PendingIntent.getActivity(ctx, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_agenda)
                .setContentTitle(if (stage == "eve") "Завтра сдавать ДЗ" else "Сегодня сдавать ДЗ")
                .setContentText(h.optString("subject"))
                .setStyle(NotificationCompat.BigTextStyle().bigText(h.optString("subject") + ": " + h.optString("text")))
                .setContentIntent(pi).setAutoCancel(true).setOnlyAlertOnce(true).build()
            nm.notify(key, 1, notification)
        }
        return Result.success()
    }

    companion object {
        private const val CHANNEL = "homework_deadlines"
        private val lock = Any()
        private fun key(id: String, date: String, stage: String) = "homework_${id}_${date}_${stage}"
        private fun reminderTime(date: LocalDate, stage: String): LocalDateTime =
            if (stage == "eve") date.minusDays(1).atTime(19, 0) else date.atTime(7, 0)

        fun schedule(context: Context, homeworks: List<Homework>) {
            val wm = WorkManager.getInstance(context)
            val prefs = context.getSharedPreferences("homework_reminders_sent", Context.MODE_PRIVATE)
            val now = LocalDateTime.now()
            val desired = mutableSetOf<String>()
            homeworks.filter { !it.completed }.forEach { h ->
                val due = h.dueDate ?: return@forEach
                if (due.isBefore(now.toLocalDate())) return@forEach
                for (stage in listOf("eve", "day")) {
                    val time = reminderTime(due, stage)
                    if (stage == "eve" && !now.toLocalDate().isBefore(due)) continue
                    if (time.isBefore(now) && now.toLocalDate() != time.toLocalDate()) continue
                    val key = key(h.id, due.toString(), stage)
                    if (prefs.getBoolean(key, false)) continue
                    desired.add(key)
                    val request = OneTimeWorkRequestBuilder<HomeworkNotificationWorker>()
                        .setInitialDelay(Duration.between(now, time).toMillis().coerceAtLeast(0), TimeUnit.MILLISECONDS)
                        .setInputData(workDataOf("id" to h.id, "date" to due.toString(), "stage" to stage))
                        .build()
                    wm.enqueueUniqueWork(key, ExistingWorkPolicy.KEEP, request)
                }
            }
            val scheduled = context.getSharedPreferences("homework_reminders_scheduled", Context.MODE_PRIVATE)
            val previous = scheduled.getStringSet("keys", emptySet()).orEmpty().toSet()
            (previous - desired).forEach { wm.cancelUniqueWork(it) }
            scheduled.edit().putStringSet("keys", desired).apply()
        }
    }
}
