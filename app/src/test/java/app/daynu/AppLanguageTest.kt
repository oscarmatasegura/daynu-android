package app.daynu

import android.app.Application
import android.content.Context
import android.os.LocaleList
import android.app.LocaleManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import app.daynu.data.Progress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AppLanguageTest {
    @Test
    fun applicationLocalePersistsAndChangesResourcesAndFormats() {
        val app = RuntimeEnvironment.getApplication()
        for ((tag, expected) in listOf("en" to "Goals", "es" to "Metas", "ca" to "Metes")) {
            AppLanguage.set(app, tag)
            assertEquals(tag, AppLanguage.selected(app))
            assertEquals(expected, AppLanguage.context(app).getString(R.string.nav_goals))
        }
        val date = LocalDate.of(2026, 2, 13)
        assertTrue(localizedDate(app, date).contains("febrer"))
        assertEquals("2026-02-13", date.toString())
        AppLanguage.set(app, "")
        assertEquals(LocaleList.getEmptyLocaleList(), app.getSystemService(LocaleManager::class.java).applicationLocales)
    }

    @Test
    @Config(sdk = [32], qualifiers = "fr-rFR")
    fun oldAndroidPersistsSelectionAndFallsBackToEnglish() {
        val app = RuntimeEnvironment.getApplication()
        assertEquals("en", AppLanguage.effective(app).language)
        AppLanguage.set(app, "ca")
        val localized = AppLanguage.context(app)
        assertEquals("ca", AppLanguage.selected(localized))
        assertEquals("1 fet · 2 cancel·lats", progressLabel(localized, Progress(1, 0, 2, 0)))
        AppLanguage.set(app, "")
        assertEquals("Goals", AppLanguage.context(app).getString(R.string.nav_goals))
    }

    @Test
    fun migratesOldPreferenceWithoutOverwritingAnExplicitSystemChoice() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("daynu_language", Context.MODE_PRIVATE)
        AppLanguage.set(app, "")
        prefs.edit().putString("language", "es").commit()
        AppLanguage.migrate(app)
        assertEquals("es", AppLanguage.selected(app))
        assertFalse(prefs.contains("language"))
        AppLanguage.set(app, "ca")
        prefs.edit().putString("language", "en").commit()
        AppLanguage.migrate(app)
        assertEquals("ca", AppLanguage.selected(app))
    }
}
