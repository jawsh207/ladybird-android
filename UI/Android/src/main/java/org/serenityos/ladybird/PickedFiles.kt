/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

package org.serenityos.ladybird

import android.content.ContentResolver
import android.content.Context
import android.net.Uri

/** The files that the user picks in another app, which answers with their addresses. */
object PickedFiles {
    /**
     * Whether another app provides the file at [uri]. Android opens a file: address as this app would, so that the app
     * that was asked for a file could name one of the browser's own. The same goes for the browser's own providers.
     */
    fun isFromAnotherApp(context: Context, uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT)
            return false
        // The authority can start with the user that the provider runs as, such as "10@".
        val authority = uri.authority?.substringAfterLast('@') ?: return false
        return context.packageManager.resolveContentProvider(authority, 0)?.packageName != context.packageName
    }

    /** Throws unless another app provides the file at [uri], which is returned otherwise. */
    fun require(context: Context, uri: Uri): Uri {
        if (!isFromAnotherApp(context, uri))
            throw SecurityException("The file isn't one of another app")
        return uri
    }
}
