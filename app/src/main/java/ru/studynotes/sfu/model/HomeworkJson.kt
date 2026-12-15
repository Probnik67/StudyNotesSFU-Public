package ru.studynotes.sfu.model

import org.json.JSONObject
import java.time.*

object HomeworkJson {
    fun decode(o: JSONObject): Homework = Homework(
                    id = o.getString("id"), lessonId = o.getString("lessonId"), subject = o.getString("subject"),
                    assignedDate = LocalDate.parse(o.getString("assignedDate")), dueDate = if (o.optString("bindingMode") == "NO_DEADLINE" || (o.optString("bindingMode") == "NEXT_LESSON" && (o.isNull("targetLessonId") || o.optString("targetLessonId").isBlank()))) null else o.optString("dueDate").takeIf { it.isNotBlank() && it != "null" }?.let { LocalDate.parse(it) },
                    text = o.optString("text"), createdAt = LocalDateTime.parse(o.optString("createdAt", LocalDateTime.now().toString())),
                    completed = o.optBoolean("completed", false), important = o.optBoolean("important", false),
                    bindingMode = runCatching { HomeworkBindingMode.valueOf(o.optString("bindingMode", "MANUAL")) }.getOrDefault(HomeworkBindingMode.MANUAL),
                    sourceSubgroup = o.optInt("sourceSubgroup", 0).takeIf { it in 1..2 },
                    sourceKind = o.optString("sourceKind").takeIf { it.isNotBlank() && it != "null" },
                    sourceStart = o.optString("sourceStart").takeIf { it.isNotBlank() && it != "null" }?.let { runCatching { LocalTime.parse(it) }.getOrNull() },
                    targetLessonId = o.optString("targetLessonId").takeIf { it.isNotBlank() && it != "null" }
                )
}
