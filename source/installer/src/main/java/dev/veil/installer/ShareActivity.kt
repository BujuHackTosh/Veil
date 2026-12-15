package dev.veil.installer

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** The share menu's "Share to TV": passes the shared text to the companion and gets out of the way. */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = listOfNotNull(intent.getStringExtra(Intent.EXTRA_SUBJECT), intent.getStringExtra(Intent.EXTRA_TEXT))
            .joinToString(" ").take(2000)
        startActivity(
            Intent(this, CompanionActivity::class.java)
                .putExtra(CompanionActivity.EXTRA_SHARE, text)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }
}
