/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

//! A password manager filling an input element, which counts as the user changing its value.

use crate::dom::element_visibility::is_being_rendered;
use crate::dom::entry_node::EntryNode;
use crate::dom::node::NodeCell;
use crate::editing::history::forget_steps_for;
use crate::html::focus::is_visible_for_focus;
use crate::html::form_owner::form_owner;
use crate::html::html_input_element::is_mutable;
use crate::html::input_interaction::UserInputValue;
use crate::html::input_interaction::commit_pending_changes;
use crate::html::input_interaction::user_interaction_did_change_input_value;
use crate::html::input_state;
use crate::html::text_control::INPUT_HAS_UNCOMMITTED_CHANGES;
use crate::html::text_control::relevant_value;
use crate::html::text_control::set_value_was_last_changed_by_user_edit;
use crate::html::text_control::text_control_core;

/// Whether the user can see `input`, an input element, and could change it.
#[unsafe(no_mangle)]
pub extern "C" fn rust_html_input_may_autofill(input: EntryNode<'_>) -> bool {
    let (mut main_thread, input) = input.enter();
    is_mutable(&main_thread, input)
        && is_being_rendered(&mut main_thread, input)
        && is_visible_for_focus(&mut main_thread, input)
}

/// The keyword of the state of the type attribute of `input`, an input element, as the raw word of an interned string
/// that the caller owns.
#[unsafe(no_mangle)]
pub extern "C" fn rust_html_input_type_keyword(input: EntryNode<'_>) -> usize {
    let (_, input) = input.enter();
    input_state::type_keyword(input).into_raw()
}

/// The form owner of `input`, an input element, or null.
#[unsafe(no_mangle)]
pub extern "C" fn rust_html_input_form_owner(input: EntryNode<'_>) -> *const NodeCell {
    let (_, input) = input.enter();
    form_owner(input).map_or(core::ptr::null(), |form| form.cell() as *const NodeCell)
}

/// Sets the value of `input`, an input element, as a password manager does, and fires the events of that.
///
/// # Safety
///
/// `value` must be the raw word of a live string.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rust_html_input_autofill(input: EntryNode<'_>, value: usize) {
    let (mut main_thread, input) = input.enter();
    // SAFETY: Guaranteed by the caller.
    let value = unsafe { ak::Utf16String::from_raw_borrowed(value) };

    // INTEROP: Browsers forget the undo history of a text control that they fill.
    forget_steps_for(&mut main_thread, input);

    let old_value = relevant_value(&mut main_thread, input);
    // NB: Only a file input refuses a value, and none is filled.
    if input_state::set_value(&mut main_thread, input, value).is_err()
        || relevant_value(&mut main_thread, input) == old_value
    {
        return;
    }
    set_value_was_last_changed_by_user_edit(&mut main_thread, input, true);

    // https://html.spec.whatwg.org/multipage/input.html#common-input-element-events
    // NB: Filling a field changes its value and commits the change at once.
    text_control_core(&input).set(INPUT_HAS_UNCOMMITTED_CHANGES, true);
    user_interaction_did_change_input_value(&mut main_thread, input, UserInputValue::NotTyped);
    commit_pending_changes(&mut main_thread, input);
}
