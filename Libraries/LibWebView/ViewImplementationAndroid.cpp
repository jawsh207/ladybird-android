/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

// What the Android port added to a view. It's built on every platform.

#include <LibWebView/CanonicalDocument.h>
#include <LibWebView/CanonicalNavigable.h>
#include <LibWebView/ViewImplementation.h>
#include <LibWebView/WebContentPage.h>

namespace WebView {

void ViewImplementation::request_page_content(u64 request_id)
{
    page().request_page_content(request_id);
}

void ViewImplementation::autofill(Web::HTML::CrossProcessId document_id, Vector<Web::HTML::AutofillValue> values)
{
    RefPtr<WebContentPage> host;
    traversable().for_each_in_inclusive_subtree([&](CanonicalNavigable const& navigable) {
        auto document = navigable.document_with_id(document_id);
        if (!document || &navigable.active_document() != document.ptr())
            return IterationDecision::Continue;
        host = document->host();
        return IterationDecision::Break;
    });
    if (host && host->is_open())
        host->async_autofill(document_id, move(values));
}

}
