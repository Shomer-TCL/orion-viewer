package universe.constellation.orion.viewer.android

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Browser
import android.text.Spannable
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import universe.constellation.orion.viewer.R
import universe.constellation.orion.viewer.log
import universe.constellation.orion.viewer.prefs.OrionApplication

/** A resource URL span that supplies the fallback at the point of activation. */
private class HelpUrlSpan(private val target: String) : URLSpan(target) {
    override fun onClick(widget: View) {
        val context = widget.context
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target))
            .putExtra(Browser.EXTRA_APPLICATION_ID, context.packageName)
        context.launchLinkOrCopy(intent, target)
    }
}

/** Opens [url] in another app, or copies it when there is none. */
fun Context.openLinkOrCopy(url: String) {
    launchLinkOrCopy(Intent(Intent.ACTION_VIEW, Uri.parse(url)), url)
}

private fun Context.launchLinkOrCopy(intent: Intent, url: String) {
    try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        onNoLinkHandler(url, e)
    }
}

private fun Context.onNoLinkHandler(url: String?, e: Exception) {
    log("No handler for $url", e)
    (applicationContext as? OrionApplication)?.analytics?.error(e, "help screen link: $url")
    val message = if (url != null) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("link", url))
        getString(R.string.link_no_handler) + "\n" + getString(R.string.link_copied)
    } else {
        getString(R.string.link_no_handler)
    }
    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}

/** Installs the fallback on resource URLs without replacing standard link movement. */
fun View.useSafeLinks() {
    if (this is TextView && movementMethod is LinkMovementMethod) {
        val content = text as? Spanned ?: return
        if (content.getSpans(0, content.length, URLSpan::class.java).isEmpty()) return
        // Reuse the actual widget buffer; setting text again after replacement may auto-link it.
        val buffer = content as? Spannable ?: run {
            setText(content, TextView.BufferType.SPANNABLE)
            text as? Spannable ?: return
        }
        for (span in buffer.getSpans(0, buffer.length, URLSpan::class.java)) {
            if (span is HelpUrlSpan) continue
            val start = buffer.getSpanStart(span)
            val end = buffer.getSpanEnd(span)
            val flags = buffer.getSpanFlags(span)
            buffer.removeSpan(span)
            buffer.setSpan(HelpUrlSpan(span.url), start, end, flags)
        }
    } else if (this is ViewGroup) {
        for (i in 0 until childCount) getChildAt(i).useSafeLinks()
    }
}
