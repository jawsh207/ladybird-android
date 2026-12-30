/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#include <LibWeb/CSS/ComputedValues.h>
#include <LibWeb/CSS/Keyword.h>
#include <LibWeb/CSS/StyleValues/RustStyleValueHandle.h>
#include <LibWeb/DOM/Document.h>
#include <LibWeb/HTML/HTMLElement.h>
#include <LibWeb/HTML/LocalNavigable.h>
#include <LibWeb/Page/Page.h>

namespace Web::HTML {

// The UI pulls down to refresh a page that is at its top, so one that turned that off never counts as being there.
void LocalNavigable::report_whether_scrolled_to_top(bool even_if_unchanged)
{
    if (!is_top_level_traversable())
        return;
    bool scrolled_to_top = m_viewport_scroll_offset.y() < 1 && !m_page_keeps_overscroll;
    if (!even_if_unchanged && scrolled_to_top == m_reported_scrolled_to_top)
        return;
    m_reported_scrolled_to_top = scrolled_to_top;
    page().client().page_did_change_scrolled_to_top(scrolled_to_top);
}

// https://drafts.csswg.org/css-overscroll-1/#propdef-overscroll-behavior
// INTEROP: The body's value counts as well, as in Chrome: YouTube turns off pull to refresh for its Shorts with it.
void LocalNavigable::note_whether_page_keeps_overscroll(DOM::Document const& document)
{
    if (!is_top_level_traversable())
        return;
    auto keeps_overscroll = [](DOM::Element const* element) {
        if (!element)
            return false;
        auto style = element->computed_style();
        if (!style)
            return false;
        auto value = style->computed_style_value(CSS::PropertyID::OverscrollBehaviorY);
        return value && !(value->tag == CSS::StyleValueFFI::StyleValueData::Tag::Keyword && value->keyword.keyword == to_underlying(CSS::Keyword::Auto));
    };
    m_page_keeps_overscroll = keeps_overscroll(document.document_element()) || keeps_overscroll(document.body());
    report_whether_scrolled_to_top(false);
}

void LocalNavigable::will_hand_off_navigation_to_external_software(Utf16String const& navigation_id)
{
    m_navigations_handed_off_to_external_software.set(navigation_id);
}

bool LocalNavigable::take_navigation_handed_off_to_external_software(Utf16String const& navigation_id)
{
    return m_navigations_handed_off_to_external_software.remove(navigation_id);
}

}
