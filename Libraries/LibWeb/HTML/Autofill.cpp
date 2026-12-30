/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#include <AK/AnyOf.h>
#include <AK/Array.h>
#include <AK/CharacterTypes.h>
#include <LibGC/Root.h>
#include <LibWeb/DOM/Document.h>
#include <LibWeb/DOM/RustFFI.h>
#include <LibWeb/DOM/ShadowRoot.h>
#include <LibWeb/HTML/AttributeNames.h>
#include <LibWeb/HTML/Autofill.h>
#include <LibWeb/HTML/FormAssociatedTextControlElement.h>
#include <LibWeb/HTML/FormAssociatedTextControlElementInlines.h>
#include <LibWeb/HTML/HTMLElementInlines.h>
#include <LibWeb/HTML/HTMLFormElement.h>
#include <LibWeb/HTML/HTMLFormElementInlines.h>
#include <LibWeb/HTML/HTMLInputElement.h>
#include <LibWeb/HTML/LocalNavigable.h>
#include <LibWeb/Page/Page.h>

namespace Web::HTML {

Utf16FlyString input_type_keyword(HTMLInputElement const& input)
{
    return Utf16FlyString::adopt_raw(DOM::RustFFI::rust_html_input_type_keyword(&input));
}

static HTMLFormElement* form_owner(HTMLInputElement const& input)
{
    return static_cast<HTMLFormElement*>(const_cast<DOM::Node*>(DOM::RustFFI::rust_html_input_form_owner(&input)));
}

static bool is_autofill_field(HTMLInputElement const& input)
{
    using enum InputTypeState;
    return first_is_one_of(input_type_state(input), Text, Telephone, URL, Email, Password, Number);
}

static Utf16String limited(Utf16String text)
{
    if (text.length_in_code_units() <= maximum_autofill_text_length)
        return text;
    return {};
}

static Optional<AutofillField> autofill_field_for(HTMLInputElement& input)
{
    // A field that the user can't see is none that a password manager should fill, or they couldn't tell that it did.
    if (!is_autofill_field(input) || !DOM::RustFFI::rust_html_input_may_autofill(&input))
        return {};
    auto navigable = input.document().navigable();
    if (!navigable)
        return {};
    CSSPixelRect bounds;
    DOM::RustFFI::rust_dom_element_bounding_client_rect(&input, &bounds);
    if (bounds.is_empty())
        return {};

    return AutofillField {
        .id = input.unique_id(),
        .type = input_type_keyword(input).to_utf16_string(),
        .name = limited(input.get_attribute_value(AttributeNames::name)),
        .html_id = limited(input.get_attribute_value(AttributeNames::id)),
        .autocomplete = limited(input.get_attribute_value(AttributeNames::autocomplete)),
        .placeholder = limited(input.get_attribute_value(AttributeNames::placeholder)),
        .value = limited(text_control_relevant_value(input)),
        .is_focused = input.document().focused_area().ptr() == &input,
        .rect = input.document().page().enclosing_device_rect(navigable->to_page_rect(bounds)),
    };
}

static AutofillForm autofill_form_for(DOM::Document& document, HTMLFormElement* form)
{
    GC::RootVector<GC::Ref<HTMLInputElement>> inputs;
    auto add = [&](DOM::Node& node) {
        if (auto* input = as_if<HTMLInputElement>(node); input && form_owner(*input) == form && is_autofill_field(*input))
            inputs.append(*input);
    };

    if (form) {
        for (auto const& element : form_submittable_elements(*form))
            add(*element);
    } else {
        document.for_each_shadow_including_inclusive_descendant([&](DOM::Node& node) {
            add(node);
            return inputs.size() < maximum_autofill_fields ? TraversalDecision::Continue : TraversalDecision::Break;
        });
    }

    AutofillForm result { .document_id = document.id(), .fields = {} };
    for (auto const& input : inputs) {
        if (result.fields.size() >= maximum_autofill_fields)
            break;
        if (auto field = autofill_field_for(*input); field.has_value())
            result.fields.append(field.release_value());
    }
    return result;
}

Optional<AutofillForm> autofill_form_of_focused_element(DOM::Element& element)
{
    auto* input = as_if<HTMLInputElement>(element);
    if (!input || !is_autofill_field(*input) || !element.document().is_fully_active())
        return {};
    auto form = autofill_form_for(element.document(), form_owner(*input));
    if (!any_of(form.fields, [](auto const& field) { return field.is_focused; }))
        return {};
    return form;
}

// Whether the field says it holds an address or a payment card, which a password manager may keep as well. A name or a
// country alone, as in a comment or a contact form, doesn't make an address.
static bool is_address_or_card_field(AutofillField const& field)
{
    static constexpr Array tokens { "street-address"sv, "address-line1"sv, "postal-code"sv, "cc-number"sv };
    auto autocomplete = field.autocomplete.to_utf8_but_should_be_ported_to_utf16();
    for (auto token : autocomplete.bytes_as_string_view().split_view_if([](char c) { return is_ascii_space(c); })) {
        if (any_of(tokens, [&](auto name) { return token.equals_ignoring_ascii_case(name); }))
            return true;
    }
    return false;
}

Optional<AutofillForm> autofill_form_to_save(HTMLFormElement& form_element)
{
    if (!form_element.document().is_fully_active())
        return {};
    auto form = autofill_form_for(form_element.document(), &form_element);
    auto has_value_to_keep = any_of(form.fields, [](auto const& field) {
        return !field.value.is_empty() && (field.type == "password"sv || is_address_or_card_field(field));
    });
    if (!has_value_to_keep)
        return {};
    return form;
}

void autofill(DOM::Document& document, ReadonlySpan<AutofillValue> values)
{
    for (auto const& value : values) {
        // NB: Each value runs scripts of the page, which can do anything, so each field is looked up and checked anew.
        if (!document.is_fully_active())
            return;
        auto* input = as_if<HTMLInputElement>(DOM::Node::from_unique_id(value.field_id));
        if (!input || !input->is_connected() || &input->document() != &document)
            continue;
        if (!is_autofill_field(*input) || !DOM::RustFFI::rust_html_input_may_autofill(input))
            continue;
        GC::Root<HTMLInputElement> root { *input };
        DOM::RustFFI::rust_html_input_autofill(input, value.value.raw_identity());
    }
}

}
