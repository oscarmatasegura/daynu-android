package app.daynu

import kotlinx.coroutines.launch
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import app.daynu.widget.requestRefresh
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import androidx.room.Room
import app.daynu.data.*

class DaynuApp : Application() {
    internal val socialClient by lazy {
        if (app.daynu.social.SocialConfig.enabled) {
            app.daynu.social.SocialClient(this)
        } else null
    }
    private val fontScale = MutableStateFlow(1f)
    val widgetFontScale = fontScale.asStateFlow()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        fontScale.value = newConfig.fontScale
        requestRefresh(this)
        app.daynu.reminders.requestReminderCheck(this, force = true)
    }

    override fun onCreate() {
        super.onCreate()
        AppLanguage.migrate(this)
        fontScale.value = resources.configuration.fontScale
        val started = System.currentTimeMillis()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            java.io.File(cacheDir, "captures").listFiles()?.filter { it.lastModified() < started - 86_400_000L }
                ?.forEach { it.delete() }
            listOf(filesDir, cacheDir).forEach { directory ->
                directory.listFiles()?.filter {
                    (it.name.startsWith("daynu-export-") || it.name.startsWith("daynu-restore-") ||
                        it.name.startsWith("daynu-image-")) && it.lastModified() < started - 86_400_000L
                }?.forEach { it.deleteRecursively() }
            }
            spaceManager.cleanupOrphanPhotos(started)
        }
    }
    val spaceManager by lazy { AccountSpaceManager(this) }
    val repo: Repository get() = spaceManager.activeRepository()
}
val Context.spaceManager: AccountSpaceManager get() = (applicationContext as DaynuApp).spaceManager
val Context.repository: Repository get() = (applicationContext as DaynuApp).repo

