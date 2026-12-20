package app.daynu

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale
import java.time.LocalTime
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.daynu.data.Progress

internal fun progressLabel(context: Context, score: Progress): String {
    if (score.total == 0) return context.getString(R.string.widget_no_goals)
    if (score.cancelled + score.removed + score.notDone == 0) {
        return context.getString(R.string.today_progress, score.done, score.total)
    }
    return listOf(
        score.done to R.plurals.progress_done,
        score.pending to R.plurals.progress_pending,
        score.cancelled to R.plurals.progress_cancelled,
        score.removed to R.plurals.progress_removed,
        score.notDone to R.plurals.progress_not_done,
    ).filter { (count, _) -> count > 0 }.joinToString(" · ") { (count, resource) ->
        context.resources.getQuantityString(resource, count, count)
    }
}

internal fun localizedDate(context: Context, date: LocalDate, style: FormatStyle = FormatStyle.FULL): String =
    date.format(DateTimeFormatter.ofLocalizedDate(style).withLocale(AppLanguage.effective(context)))

internal fun localizedInstant(context: Context, millis: Long, zone: ZoneId): String {
    val time = Instant.ofEpochMilli(millis).atZone(zone)
    return context.getString(R.string.localized_date_time,
        localizedDate(context, time.toLocalDate(), FormatStyle.MEDIUM), localizedTime(context, time.toLocalTime()))
}

@Composable
internal fun periodName(kind: String): String =
    stringResource(if (kind == "Semana") R.string.period_week else R.string.period_month)

internal fun localizedTime(context: Context, time: LocalTime): String {
    val locale = AppLanguage.effective(context)
    val skeleton = if (DateFormat.is24HourFormat(context)) "Hm" else "hm"
    return time.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale))
}

internal object AppLanguage {
    val supported = setOf("en", "es", "ca")

    private fun prefs(context: Context) = context.getSharedPreferences("daynu_language", Context.MODE_PRIVATE)

    fun selected(context: Context): String {
        if (Build.VERSION.SDK_INT >= 33) {
            val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
            return if (locales.isEmpty) "" else locales[0].language.takeIf(supported::contains).orEmpty()
        }
        return prefs(context).getString("language", "")?.takeIf(supported::contains).orEmpty()
    }

    fun effective(context: Context, selection: String = selected(context)): Locale {
        if (selection in supported) return Locale.forLanguageTag(selection)
        val locales = if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java).systemLocales
        } else {
            context.applicationContext.resources.configuration.locales
        }
        return (0 until locales.size()).map { locales[it] }.firstOrNull { it.language in supported } ?: Locale.ENGLISH
    }

    fun context(context: Context): Context {
        val locale = effective(context)
        val current = context.resources.configuration
        if (current.locales[0] == locale) return context
        val config = Configuration(current).apply { setLocale(locale) }
        return context.createConfigurationContext(config)
    }

    fun set(context: Context, selection: String) {
        require(selection.isEmpty() || selection in supported)
        if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java).applicationLocales =
                LocaleList.forLanguageTags(selection)
        } else {
            prefs(context).edit().putString("language", selection).apply()
        }
    }

    fun migrate(context: Context) {
        if (Build.VERSION.SDK_INT < 33) return
        val prefs = prefs(context)
        if (!prefs.contains("language")) return
        val previous = prefs.getString("language", "").orEmpty()
        if (selected(context).isEmpty() && previous in supported) set(context, previous)
        prefs.edit().remove("language").apply()
    }
}
