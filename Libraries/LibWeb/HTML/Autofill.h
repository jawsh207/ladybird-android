/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#pragma once

#include <AK/Optional.h>
#include <AK/Utf16FlyString.h>
#include <AK/Vector.h>
#include <LibWeb/Export.h>
#include <LibWeb/Forward.h>
#include <LibWebCommon/HTML/AutofillForm.h>

namespace Web::HTML {

// Returns the keyword of the state of the type attribute.
WEB_API Utf16FlyString input_type_keyword(HTMLInputElement const&);

// The fields that a password manager fills along with the control, if it is one that a password manager fills.
WEB_API Optional<AutofillForm> autofill_form_of_focused_element(DOM::Element&);

// The fields of the form for a password manager to save, if there is a password among them.
WEB_API Optional<AutofillForm> autofill_form_to_save(HTMLFormElement&);

// Sets the fields of the document to the values, as if the user had entered them.
WEB_API void autofill(DOM::Document&, ReadonlySpan<AutofillValue>);

}
