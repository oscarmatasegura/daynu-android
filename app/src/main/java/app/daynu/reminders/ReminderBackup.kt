package app.daynu.reminders

import org.json.JSONObject

internal fun ReminderSettings.toBackup() = JSONObject()
    .put("newDay", newDay).put("pending", pending).put("hours", hours)
    .put("quietStart", quietStart).put("quietEnd", quietEnd).put("tone", tone.name).put("titles", titles)
    .put("sharedGoalStart", sharedGoalStart)

internal fun reminderSettingsFromBackup(json: JSONObject): ReminderSettings = ReminderSettings(
    enabled = false,
    newDay = json.getBoolean("newDay"), pending = json.getBoolean("pending"),
    hours = json.getInt("hours").also { require(it in 1..4) },
    quietStart = json.getInt("quietStart").also { require(it in 0..1439) },
    quietEnd = json.getInt("quietEnd").also { require(it in 0..1439) },
    tone = Tone.valueOf(json.getString("tone")), titles = json.getBoolean("titles"),
    sharedGoalStart = json.optBoolean("sharedGoalStart", true)
)
