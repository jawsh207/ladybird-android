/**
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import org.serenityos.ladybird.databinding.ActivityCrashReportBinding

/**
 * Shows the whole report of a crash (CrashReports.kt), which the user can share with whichever app they choose. It has a
 * process of its own, so that it opens when the browser's can't start.
 */
class CrashReportActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        AppCompatDelegate.setDefaultNightMode(
            when (BrowserStore.themeOf(newBase)) {
                WebViewImplementation.COLOR_SCHEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
                WebViewImplementation.COLOR_SCHEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val kind = CrashReports.Kind.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_KIND) } ?: CrashReports.Kind.App
        // The files that the report comes from can be gone by the time Android makes the activity again.
        val report = savedInstanceState?.getString(STATE_REPORT)
            ?: CrashReports.write(this, kind, intent.getLongExtra(EXTRA_TIME, 0), intent.getStringExtra(EXTRA_SETTINGS).orEmpty())

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val binding = ActivityCrashReportBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        binding.reportFailedStart.isVisible = kind == CrashReports.Kind.Start
        binding.reportText.text = report
        binding.reportBack.setOnClickListener { finish() }
        binding.reportShare.setOnClickListener {
            val share = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "Vedalia crash report")
                .putExtra(Intent.EXTRA_TEXT, report)
            startActivity(Intent.createChooser(share, null))
        }
        val browserIsClosed = intent.getBooleanExtra(EXTRA_BROWSER_IS_CLOSED, false)
        binding.reportGithub.setOnClickListener { openIssue(report, browserIsClosed) }
        binding.reportSafeStart.isVisible = intent.getBooleanExtra(EXTRA_OFFERS_SAFE_START, false)
        binding.reportSafeStartText.text = getString(R.string.safe_start_text,
            listOf(R.string.settings, R.string.developer_tools, R.string.rendering).joinToString(" › ") { getString(it) })
        binding.reportSafeStartButton.setOnClickListener {
            SafeStart.choose(this)
            startActivity(packageManager.getLaunchIntentForPackage(packageName))
            finish()
        }
        // From a crashed page or a start that went well, the browser is still behind this screen.
        binding.reportOpenApp.isVisible = browserIsClosed
        binding.reportOpenApp.setOnClickListener {
            startActivity(packageManager.getLaunchIntentForPackage(packageName))
            finish()
        }
        this.report = report
    }

    private var report: String? = null

    /** Opens GitHub's form for a new issue, which is only sent once the user does so there. */
    private fun openIssue(report: String, browserIsClosed: Boolean) {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(CrashReports.issueAddress(report))).addCategory(Intent.CATEGORY_BROWSABLE)
        val intent = if (browserIsClosed) otherBrowser(view) else view
        try {
            startActivity(intent ?: throw ActivityNotFoundException())
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.no_app_for_link, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Has another browser open [view], as Vedalia can't when it doesn't start. Where it's the default browser, Android
     * offers no other one by itself. Null if there's none.
     */
    private fun otherBrowser(view: Intent): Intent? {
        // Any site rather than GitHub's, whose own app needn't be one that opens the form.
        val anySite = Intent(Intent.ACTION_VIEW, Uri.parse("https://")).addCategory(Intent.CATEGORY_BROWSABLE)
        val browsers = packageManager.queryIntentActivities(anySite, PackageManager.MATCH_ALL)
            .map { it.activityInfo }
            .filter { it.packageName != packageName && it.exported }
            .distinctBy { it.packageName }
            .map { Intent(view).setClassName(it.packageName, it.name) }
        if (browsers.size <= 1)
            return browsers.firstOrNull()
        return Intent.createChooser(browsers.first(), null)
            .putExtra(Intent.EXTRA_INITIAL_INTENTS, browsers.drop(1).toTypedArray())
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_REPORT, report)
    }

    companion object {
        const val EXTRA_KIND = "kind"
        const val EXTRA_TIME = "time"
        const val EXTRA_BROWSER_IS_CLOSED = "browserIsClosed"
        const val EXTRA_SETTINGS = "settings"
        const val EXTRA_OFFERS_SAFE_START = "offersSafeStart"
        private const val STATE_REPORT = "report"
    }
}
