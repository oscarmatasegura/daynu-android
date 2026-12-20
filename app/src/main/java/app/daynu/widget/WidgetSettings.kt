package app.daynu.widget

import androidx.compose.ui.res.stringResource
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.daynu.*
import app.daynu.R
import app.daynu.data.WidgetOption
import kotlinx.coroutines.launch

class WidgetSettings : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppLanguage.context(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        setResult(RESULT_CANCELED)
        if (AppWidgetManager.getInstance(this).getAppWidgetInfo(id)?.provider != ComponentName(this, DaynuReceiver::class.java)) {
            finish(); return
        }
        lifecycleScope.launch {
            val previous = repository.dao.widgetTitles(id) ?: (repository.dao.prefs()?.showTitles == true)
            setContent {
                var titles by remember { mutableStateOf(previous) }
                app.daynu.DaynuTheme {
                    Surface(Modifier.fillMaxSize()) {
                        Column(Modifier.systemBarsPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Brand(); SectionTitle(stringResource(R.string.widget_yours))
                            Text(stringResource(R.string.widget_setup_help))
                            SheetCard {
                                Toggle(stringResource(R.string.settings_widget_titles), titles) { titles = it }
                                Text(
                                    stringResource(if (titles) R.string.widget_preview_visible else R.string.widget_preview_private),
                                    color = if (titles) Gold else Muted
                                )
                            }
                            app.daynu.DaynuPrimaryButton(onClick = { lifecycleScope.launch {
                                repository.dao.put(WidgetOption(id, titles))
                                refreshWidget(this@WidgetSettings, id, clearTitles = previous && !titles)
                                setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,id)); finish()
                            } }) { Text(stringResource(R.string.widget_save)) }
                        }
                    }
                }
            }
        }
    }
}

