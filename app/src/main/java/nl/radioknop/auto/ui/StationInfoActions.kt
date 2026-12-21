package nl.radioknop.auto.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import java.net.URI
import java.util.Locale

internal const val RADIOKNOP_WEBSITE_URL = "https://www.radioknop.nl"
internal const val RADIOKNOP_TELEGRAM_URL = "https://t.me/radioknop"
internal const val RADIOKNOP_GITHUB_URL = "https://github.com/radioknop/radioknop-android-auto"

private val NON_HTTP_SCHEME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

internal fun parseSafeWebsiteUri(rawUrl: String): Uri? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return null

    val candidate = when {
        trimmed.contains("://") -> trimmed
        NON_HTTP_SCHEME_REGEX.containsMatchIn(trimmed) -> return null
        else -> "https://$trimmed"
    }

    val parsed = try {
        URI(candidate)
    } catch (_: Exception) {
        return null
    }

    val scheme = parsed.scheme?.lowercase(Locale.ROOT)
    if (scheme != "http" && scheme != "https") return null
    val host = parsed.host?.trim()
    if (host.isNullOrEmpty()) return null

    return Uri.parse(candidate)
}

internal fun copyToClipboard(
    context: Context,
    label: String,
    text: String,
    copiedMessage: String
) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, copiedMessage, Toast.LENGTH_SHORT).show()
    }
}

internal fun openWebsiteInBrowser(context: Context, rawUrl: String): Boolean {
    val uri = parseSafeWebsiteUri(rawUrl) ?: return false
    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
