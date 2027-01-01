package org.jarsi.betascout

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Only the private notification target interprets a token. Even a stale
 * tap brings the normal task forward, without changing its destination. */
class ScanRequestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val runs = (application as BetaScoutApp).scanRuns
        intent.data?.lastPathSegment?.let { runs.taps.offer(it, runs) }
        startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setClass(this, MainActivity::class.java)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                ),
        )
        finish()
    }
}
