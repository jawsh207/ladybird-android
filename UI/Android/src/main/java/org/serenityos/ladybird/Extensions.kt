/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.content.Context
import android.graphics.Bitmap
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** An extension, as the Hub last told of its toolbar button: what it shows for any tab. */
class ExtensionButton(
    val id: String,
    val name: String,
    val badge: String,
    val enabled: Boolean,
    val hasOptionsPage: Boolean,
    val runsInIncognito: Boolean,
    val icon: Bitmap?,
)

/**
 * The popup of an extension's button: a page of the extension in a sheet over the tab that it was opened for. The Hub
 * made its view and says when its page is ready to be seen and how big it wants to be; the sheet takes the width of the
 * screen and as much of the height as the page wants, up to most of the screen.
 */
class ExtensionPopup(
    private val context: Context,
    val viewId: Long,
    private val extensionName: String,
    private val isPrivate: Boolean,
    height: Int,
    private val dialogBuilder: () -> MaterialAlertDialogBuilder,
    private val onExternalUrlFailed: (String) -> Unit,
    private val onDismissed: (ExtensionPopup) -> Unit,
) {
    private val density = context.resources.displayMetrics.density
    private val maximumHeight = (context.resources.displayMetrics.heightPixels * 0.75f).toInt()
    private val dialog = BottomSheetDialog(context)
    private val webView = WebView(context)
    private var dismissed = false
    /** The dialogs of the page that are open, by the WebViewImplementation.QUESTION_* kind of what they ask. */
    private val questions = mutableMapOf<Int, AlertDialog>()
    private var messageCount = 0
    private var blocksMessages = false

    init {
        val padding = (16 * density).toInt()
        val header = TextView(context).apply {
            text = extensionName
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(padding, padding, padding, padding / 2)
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pageHeight(height)))
        }
        webView.client = PopupClient()
        webView.isIncognito = isPrivate
        webView.presize(context.resources.displayMetrics.widthPixels, pageHeight(height))
        webView.initialize(isPrivate, viewId)
        webView.impl.setVisible(true)
        dialog.setContentView(content)
        // The sheet is a window of its own, which names the incognito page's site.
        if (isPrivate)
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        // NB: The sheet takes a drag on the page as one of its own, which would close it as the user scrolls the popup.
        dialog.behavior.isDraggable = false
        dialog.setOnDismissListener { finish() }
    }

    private fun pageHeight(height: Int) = (height * density).toInt().coerceIn((120 * density).toInt(), maximumHeight)

    /** The page asks for another height, in CSS pixels. The sheet keeps the width of the screen. */
    fun resize(height: Int) {
        val params = webView.layoutParams ?: return
        params.height = pageHeight(height)
        webView.layoutParams = params
    }

    fun show() {
        if (!dismissed)
            dialog.show()
    }

    fun dismiss() {
        if (dialog.isShowing)
            dialog.dismiss()
        else
            finish()
    }

    private fun finish() {
        if (dismissed)
            return
        dismissed = true
        questions.values.toList().forEach { it.dismiss() }
        webView.dispose()
        onDismissed(this)
    }

    /** Shows what the page asks the user, which waits for [answer]: it's called once the dialog closes, however it does. */
    private fun ask(question: Int, title: String?, answer: (WebViewImplementation) -> Unit, build: MaterialAlertDialogBuilder.() -> Unit) {
        val asked = dialogBuilder().setTitle(title).apply(build).create()
        // The dialog is a window of its own, as the sheet is.
        if (isPrivate)
            asked.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        questions[question] = asked
        asked.setOnDismissListener {
            // The page took the question back if the dialog isn't there any more.
            if (questions[question] === asked) {
                questions.remove(question)
                webView.impl.takeIf { it.isInitialized }?.let(answer)
            }
        }
        asked.show()
    }

    /**
     * Shows a message of the page or of a frame in it, with [input] below. From the second one on, a box stops it from
     * showing more, as they would keep the user from closing the popup.
     */
    private fun showMessage(origin: String, message: String, input: View?, answer: (WebViewImplementation) -> Unit, build: MaterialAlertDialogBuilder.() -> Unit) {
        if (blocksMessages) {
            answer(webView.impl)
            return
        }
        val stop = if (++messageCount > 1) CheckBox(context).apply { text = context.getString(R.string.block_more_dialogs) } else null
        val answerAndStop = { impl: WebViewImplementation ->
            if (stop?.isChecked == true)
                blocksMessages = true
            answer(impl)
        }
        ask(WebViewImplementation.QUESTION_DIALOG, titleFor(origin), answerAndStop) {
            setMessage(message)
            if (input != null || stop != null) {
                setView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((20 * density).toInt(), (8 * density).toInt(), (20 * density).toInt(), 0)
                    listOfNotNull(input, stop).forEach { addView(it) }
                })
            }
            build()
        }
    }

    /** Only the extension's own pages speak in its name. A frame of another site is named as in a tab. */
    private fun titleFor(origin: String): String {
        val isExtension = origin.substringBefore("://").endsWith("-extension")
        if (isExtension && webView.impl.documentUrl.startsWith("$origin/"))
            return extensionName
        val host = if (origin == "null") "" else BrowserStore.hostOf(origin)
        return if (host.isEmpty()) context.getString(R.string.unnamed_page_dialog_title) else context.getString(R.string.page_dialog_title, host)
    }

    /** The popup's page can ask the user something and close itself. What else a page can ask a tab for is refused. */
    private inner class PopupClient : WebViewClient {
        override fun onLoadStart(url: String, isRedirect: Boolean) {}
        override fun onLoadFinish(url: String, isErrorPage: Boolean) {}
        override fun onUrlChange(url: String) {}
        override fun onTitleChange(title: String) {}
        override fun onFaviconChange(favicon: Bitmap) {}
        override fun onNavigationButtonsStateChanged(back: Boolean, forward: Boolean) {}
        override fun onThemeColorChange(color: Int) {}
        override fun onPullToRefresh(progress: Float) {}
        override fun onPullToRefreshEnd(refresh: Boolean) {}
        override fun onExternalUrlFailed(url: String) = this@ExtensionPopup.onExternalUrlFailed(url)
        override fun onNewWebView(activate: Boolean, pageIndex: Long): String? = null
        override fun onCloseRequested() = dismiss()
        override fun onActivateRequested() {}
        override fun onContextMenu(kind: Int, url: String?, x: Int, y: Int, hasImage: Boolean) {}

        override fun onRequestAlert(origin: String, message: String) = showMessage(origin, message, null, { it.alertClosed() }) {
            setPositiveButton(android.R.string.ok, null)
        }

        override fun onRequestConfirm(origin: String, message: String) {
            var accepted = false
            showMessage(origin, message, null, { it.confirmClosed(accepted) }) {
                setPositiveButton(android.R.string.ok) { _, _ -> accepted = true }
                setNegativeButton(android.R.string.cancel, null)
            }
        }

        override fun onRequestPrompt(origin: String, message: String, default: String) {
            var response: String? = null
            val input = EditText(context).apply { setText(default) }
            showMessage(origin, message, input, { it.promptClosed(response) }) {
                setPositiveButton(android.R.string.ok) { _, _ -> response = input.text.toString() }
                setNegativeButton(android.R.string.cancel, null)
            }
        }

        override fun onRequestSelectDropdown(labels: Array<String>, ids: IntArray, enabled: BooleanArray, selectedIndex: Int) {
            var chosen = -1
            val adapter = object : ArrayAdapter<String>(context, android.R.layout.simple_list_item_single_choice, labels) {
                override fun isEnabled(position: Int) = enabled[position]
                override fun areAllItemsEnabled() = false
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                    super.getView(position, convertView, parent).apply { alpha = if (enabled[position] || ids[position] < 0) 1f else 0.4f }
            }
            ask(WebViewImplementation.QUESTION_SELECT_DROPDOWN, null, { it.selectDropdownClosed(chosen) }) {
                setSingleChoiceItems(adapter, selectedIndex) { dialog, which ->
                    if (enabled[which]) {
                        chosen = ids[which]
                        dialog.dismiss()
                    }
                }
            }
        }

        override fun onRequestFilePicker(types: Array<String>, multiple: Boolean) = webView.impl.filePickerClosed(emptyArray(), IntArray(0))
        override fun onRequestColorPicker(color: Int) = webView.impl.colorPickerClosed(null)
        override fun onRequestDatePicker(type: String, value: String, minimum: String, maximum: String) = webView.impl.datePickerClosed(null)
        override fun onRequestPermission(answerId: Long, permission: Int, origin: String, systemDenied: Boolean) =
            webView.impl.answerPermissionRequest(answerId, WebViewImplementation.PROMPT_DISMISSED)
        override fun onCancelPermissionPrompt(answerId: Long) {}
        override fun onWithdrawQuestion(question: Int) {
            questions.remove(question)?.dismiss()
        }
        override fun onRequestPasskeyChoice(answerId: Long, kind: Int, rpId: String, options: Array<String>) =
            webView.impl.answerPasskeyChoice(answerId, -1)

        override fun onDismissPasskeyPrompt() {}
        override fun onWebContentCrashed() = dismiss()
        override fun onDiscardRequested() {}
        override fun onFindInPageResult(currentIndex: Int, totalMatches: Int) {}
        override fun onFullscreenWindow(enter: Boolean) {}
        override fun onFullScreenshot(requestId: Long, path: String?) {}
        override fun onSearchText(text: String) {}
        override fun onPageContent(requestId: Long, url: String?, manifestUrl: String?, title: String?, html: String?) {}
        override fun onTranslationStateChange(state: Tab.TranslationState) {}
    }
}
