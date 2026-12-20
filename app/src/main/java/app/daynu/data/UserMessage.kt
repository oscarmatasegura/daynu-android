package app.daynu.data

import android.content.Context
import androidx.annotation.StringRes
import java.io.IOException

internal class UserMessage(@StringRes val id: Int) : IllegalStateException()
internal class FileMessage(@StringRes val id: Int) : IOException()

internal fun failWithMessage(@StringRes id: Int): Nothing = throw UserMessage(id)

internal fun Exception.displayMessage(context: Context, @StringRes fallback: Int): String =
    context.getString(when (this) {
        is UserMessage -> id
        is FileMessage -> id
        else -> fallback
    })
