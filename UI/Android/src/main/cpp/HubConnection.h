/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#pragma once

#include <Hub/HubClientEndpoint.h>
#include <Hub/HubServerEndpoint.h>
#include <Hub/HubClientDefaults.h>
#include <LibIPC/ConnectionToServer.h>

#include "PendingReplies.h"

namespace Ladybird {

// The Android UI's end of its connection to the Hub, the process that holds the browser's state and runs its helper
// processes. Messages the UI doesn't act on fall through to HubClientDefaults.
class HubConnection final
    : public IPC::ConnectionToServer<HubClientEndpoint, HubServerEndpoint, HubClientDefaults> {
    C_OBJECT_ABSTRACT(HubConnection)

public:
    explicit HubConnection(NonnullOwnPtr<IPC::Transport>);
    virtual ~HubConnection() override;

    static HubConnection& the();
    static HubConnection* the_if_connected();

    // Starts the Hub from the APK's native library directory and connects to it.
    // Gives the Hub the connection to the launcher of an isolated process, on the channel it gets when it starts.
    // It may be given before the Hub starts.
    static bool give_isolated_process_launcher(int fd);

    static ErrorOr<NonnullRefPtr<HubConnection>> launch(ByteString const& native_library_directory, Hub::UIInfo const&, Vector<ByteString> extra_arguments);

    Hub::InitialState const& initial_state() const { return m_initial_state; }

    // The Hub's settings as JSON, as of its last word on them.
    ByteString const& settings_json() const { return m_settings_json; }

    // What the Hub waits for while Kotlin finds the answer. Each goes by the ID that Kotlin got with the request.
    PendingReplies<bool>& confirmations() { return m_confirmations; }
    PendingReplies<Web::Permissions::PromptOutcome>& permission_requests() { return m_permission_requests; }
    PendingReplies<Optional<u32>>& passkey_choices() { return m_passkey_choices; }
    PendingReplies<WebView::CaptureAuthorization>& capture_requests() { return m_capture_requests; }
    PendingReplies<WebView::MakeDefaultBrowserResult>& default_browser_requests() { return m_default_browser_requests; }
    PendingReplies<Optional<u64>, String, bool>& external_url_handlers() { return m_external_url_handlers; }
    PendingReplies<bool>& external_url_launches() { return m_external_url_launches; }
    PendingReplies<Optional<String>, Optional<u64>>& window_requests() { return m_window_requests; }
    PendingReplies<Optional<String>>& language_detections() { return m_language_detections; }
    PendingReplies<Vector<WebView::Translator::TargetLanguage>>& target_language_requests() { return m_target_language_requests; }
    PendingReplies<Optional<Vector<Web::TranslationRun>>>& translations() { return m_translations; }

    // A position for a request or a watch of the Hub, as Kotlin's Geolocation names them.
    void did_get_position(u64 id, Core::GeolocationCoordinates const&);
    void did_fail_to_get_position(u64 id, Core::GeolocationError const&);

private:
    virtual void die() override;

    virtual void settings_changed(ByteString, u64) override;
    virtual void app_open_url_in_new_tab(URL::URL, Web::HTML::ActivateTab, Optional<u64>, WebView::IsPrivate) override;
    virtual void app_open_view_in_new_tab(u64, Optional<u64>, WebView::IsPrivate, Web::HTML::ActivateTab) override;
    virtual void app_set_clipboard_text(String, WebView::Application::ClipboardType) override;
    virtual void app_read_clipboard_text(WebView::Application::ClipboardType, IPC::Reply<Utf16String>) override;
    virtual void app_read_clipboard_item(IPC::Reply<Web::Clipboard::SystemClipboardItem>) override;
    virtual void app_insert_clipboard_item(Web::Clipboard::SystemClipboardItem) override;
    virtual void download_added(Hub::DownloadState) override;
    virtual void download_updated(Hub::DownloadState) override;
    virtual void media_is_any_playing_change(bool) override;
    virtual void media_session_update(Optional<Web::MediaSession::MediaSessionState>) override;
    virtual void view_fullscreen_window(u64) override;
    virtual void view_did_take_full_screenshot(u64, u64, Optional<ByteString>) override;
    virtual void view_page_content(u64, u64, Optional<URL::URL>, Optional<URL::URL>, String, String) override;
    virtual void view_exit_fullscreen_window(u64) override;
    virtual void did_upgrade_to_https(String, bool) override;
    virtual void notification_show(u64, u64, Optional<u64>, Web::NotificationsAPI::NotificationData, String, Optional<Gfx::ShareableBitmap>) override;
    virtual void notification_close(u64) override;
    virtual void app_focus_view_from_notification(u64) override;
    virtual void app_open_url_in_new_tab_from_notification(URL::URL, Optional<u64>, WebView::IsPrivate) override;
    virtual void capture_request_authorization(WebView::CaptureDevice, IPC::Reply<WebView::CaptureAuthorization>) override;
    virtual void default_browser_make_default(IPC::Reply<WebView::MakeDefaultBrowserResult>) override;
    virtual void external_url_resolve_handler(URL::URL, IPC::Reply<Optional<u64>, String, bool>) override;
    virtual void translator_detect_language(Web::TranslationLanguageSample, IPC::Reply<Optional<String>>) override;
    virtual void translator_target_languages(String, Vector<String>, IPC::Reply<Vector<WebView::Translator::TargetLanguage>>) override;
    virtual void translator_create_session(u64, String, String, bool) override;
    virtual void translator_choose_session_model_again(u64, bool) override { }
    virtual void translator_close_session(u64) override;
    virtual void translator_translate(u64, Web::TranslationUnit, IPC::Reply<Optional<Vector<Web::TranslationRun>>>) override;
    virtual void translator_open_language_download_settings() override;
    virtual void platform_authenticator_verify_user(u64, String) override;
    virtual void platform_authenticator_cancel_user_verification(u64) override;
    virtual void platform_authenticator_save_credentials(ByteString) override;
    virtual void isolated_process_launcher_taken() override;
    virtual void external_url_launch(u64, URL::URL, IPC::Reply<bool>) override;
    virtual void external_url_release_handler(u64) override;
    virtual void view_request_external_url_confirmation(u64, URL::URL, URL::Origin, String, IPC::Reply<bool>) override;
    virtual void geolocation_start() override;
    virtual void geolocation_request_position(IPC::Reply<Hub::GeolocationResult>) override;
    virtual void geolocation_start_watching(u64) override;
    virtual void geolocation_stop_watching(u64) override;

    virtual void view_install_backing_stores(u64, u64, Vector<i32>, Vector<Gfx::SharedImage>) override;
    virtual void view_add_backing_stores(u64, Vector<i32>, Vector<Gfx::SharedImage>) override;
    virtual void view_retire_backing_stores(u64, Vector<i32>) override;
    virtual void view_frame_acquire_fence(u64, u64, i32, IPC::File) override;
    virtual void view_present_backing_store(u64, u64, i32, Gfx::IntSize, double) override;
    virtual void view_accept_presented_backing_store(u64, i32, Gfx::IntRect) override;
    virtual void view_keep_front_backing_store_as_backup(u64) override;
    virtual void view_clear_backup_backing_store(u64) override;
    virtual void view_clear_backing_stores(u64) override;

    virtual void view_state_changed(u64, Hub::ViewState) override;
    virtual void view_navigation_load_start(u64, URL::URL) override;
    virtual void view_load_finish(u64, URL::URL) override;
    virtual void view_title_change(u64, Utf16String) override;
    virtual void view_url_change(u64, URL::URL) override;
    virtual void view_loading_state_change(u64, bool) override;
    virtual void view_favicon_change(u64, Optional<Gfx::ShareableBitmap>, Optional<URL::URL>, Vector<URL::URL>) override;
    virtual void view_theme_color_change(u64, Gfx::Color) override;
    virtual void view_scrolled_to_top_change(u64, bool) override;
    virtual void view_external_url_failed(u64, URL::URL) override;
    virtual void view_finish_handling_mouse_event(u64, u64, Web::MouseEvent, Web::EventResult) override;
    virtual void view_input_method_state_change(u64) override;
    virtual void view_autofill_form_change(u64, Optional<WebView::AutofillFormOfSite>) override;
    virtual void view_autofill_form_submit(u64, WebView::AutofillFormOfSite) override;
    virtual void view_open_new_view(u64, u64, Hub::ViewState, Web::HTML::ActivateTab, Web::HTML::WebViewHints) override;
    virtual void view_activate_tab(u64) override;
    virtual void view_close(u64) override;
    virtual void view_request_context_menu(u64, WebView::ContextMenuRequest) override;
    virtual void view_request_alert(u64, URL::Origin, Utf16String, IPC::Reply<>) override;
    virtual void view_request_confirm(u64, URL::Origin, Utf16String, IPC::Reply<bool>) override;
    virtual void view_request_prompt(u64, URL::Origin, Utf16String, Utf16String, IPC::Reply<Optional<Utf16String>>) override;
    virtual void view_request_select_dropdown(u64, Gfx::IntRect, float, Vector<Web::HTML::SelectItem>, IPC::Reply<Optional<u32>>) override;
    virtual void view_update_select_dropdown(u64, Gfx::IntRect, float, Vector<Web::HTML::SelectItem>) override;
    virtual void view_request_file_picker(u64, Web::HTML::FileFilter, Web::HTML::AllowMultipleFiles, IPC::Reply<Vector<Web::HTML::SelectedFile>>) override;
    virtual void view_request_color_picker(u64, u64, Color) override;
    virtual void view_withdraw_color_picker(u64) override;
    virtual void view_request_date_picker(u64, Utf16String, Utf16String, Utf16String, Utf16String, IPC::Reply<Optional<Utf16String>>) override;
    virtual void view_request_permission(u64, WebView::PermissionPromptRequest, IPC::Reply<Web::Permissions::PromptOutcome>) override;
    virtual void view_find_in_page(u64, size_t, Optional<size_t>) override;
    virtual void view_request_passkey_choice(u64, WebView::PasskeyChoiceKind, String, Vector<Utf16String>, IPC::Reply<Optional<u32>>) override;
    virtual void view_dismiss_passkey_prompt(u64) override;
    virtual void view_request_security_key_prompt(u64, WebView::SecurityKeyPromptKind, String, ByteBuffer, IPC::Reply<>) override;
    virtual void view_request_pin(u64, WebView::PinPromptReason, String, IPC::Reply<Optional<String>>) override;
    virtual void spell_checker_find_text_replacement(i64, Utf16String, IPC::Reply<Optional<Web::TextReplacement>>) override;
    virtual void view_discard(u64, u64) override;
    virtual void view_web_content_crashed(u64, WebView::ViewImplementation::WebContentCrashReason) override;

    virtual void extension_actions_changed(Vector<Hub::ExtensionAction>, bool) override;
    virtual void extension_popup_open(u64, u64, String, Gfx::IntSize) override;
    virtual void extension_popup_resize(u64, Gfx::IntSize) override;
    virtual void extension_popup_show(u64) override;
    virtual void extension_popup_close(u64) override;
    virtual void extension_install_prompt(Hub::ExtensionInstallPrompt, IPC::Reply<bool>) override;
    virtual void extension_permission_prompt(Hub::ExtensionPermissionPrompt, IPC::Reply<bool>) override;
    virtual void extension_notice(String, String) override;
    virtual void choose_extension_to_install() override;
    virtual void extension_sidebar_open(u64, u64, String) override;
    virtual void window_request(WebView::WindowRequest, IPC::Reply<Optional<String>, Optional<u64>>) override;
    virtual void extension_idle_time(IPC::Reply<u64>) override;
    virtual void extension_history_search(WebView::ExtensionHistorySearch, IPC::Reply<Vector<WebView::ExtensionHistoryPage>>) override;
    virtual void extension_add_history_visit(WebView::ExtensionHistoryVisit, IPC::Reply<bool>) override;
    virtual void extension_remove_history_entry(URL::URL, IPC::Reply<bool>) override;
    virtual void extension_bookmarks_read(IPC::Reply<String>) override;
    virtual void extension_bookmarks_edit(String, IPC::Reply<String>) override;
    virtual void extension_read_closed_tabs(IPC::Reply<String>) override;
    virtual void extension_restore_closed_tab(Optional<u64>, IPC::Reply<Optional<String>, u64>) override;

    // The names of the extensions, as the Hub last told of their buttons, for the headers of their popups.
    HashMap<String, String> m_extension_names;

    PendingReplies<bool> m_confirmations;
    PendingReplies<Web::Permissions::PromptOutcome> m_permission_requests;
    PendingReplies<Optional<u32>> m_passkey_choices;
    PendingReplies<WebView::CaptureAuthorization> m_capture_requests;
    PendingReplies<WebView::MakeDefaultBrowserResult> m_default_browser_requests;
    PendingReplies<Optional<u64>, String, bool> m_external_url_handlers;
    PendingReplies<bool> m_external_url_launches;
    PendingReplies<Optional<String>, Optional<u64>> m_window_requests;
    PendingReplies<Optional<String>> m_language_detections;
    PendingReplies<Vector<WebView::Translator::TargetLanguage>> m_target_language_requests;
    PendingReplies<Optional<Vector<Web::TranslationRun>>> m_translations;
    PendingReplies<Hub::GeolocationResult> m_position_requests;

    Hub::InitialState m_initial_state;
    ByteString m_settings_json;
    pid_t m_hub_pid { -1 };
    bool m_did_initialize { false };
};

}
