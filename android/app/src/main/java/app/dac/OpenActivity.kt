package app.dac

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle

/**
 * Where a file opened or shared from another app comes in. It has no screen: it hands the file
 * to Checksum's own window, opening it if there isn't one, and is gone.
 *
 * Why not straight to [MainActivity]: the other app starts whatever takes its file inside its own
 * window. A copy of the app there is a second one, and when that copy passed the file on, Android
 * gave it back to the very copy that was closing, so the file was dropped and nothing opened.
 */
class OpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = fileIn(intent)
        if (uri != null && savedInstanceState == null) {
            val go = Intent(Intent.ACTION_VIEW).setClass(this, MainActivity::class.java).setDataAndType(uri, intent.type)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            // (the right to read the file goes with it; from an app that doesn't let it be passed
            // on, it's still tried without)
            runCatching { startActivity(Intent(go).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }.onFailure { runCatching { startActivity(go) } }
        }
        finish()
    }

    private fun fileIn(intent: Intent?): Uri? = when (intent?.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND ->
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
        else -> null
    }
}
