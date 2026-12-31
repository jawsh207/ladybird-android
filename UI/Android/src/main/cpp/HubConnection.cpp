/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#include "HubConnection.h"
#include "AndroidApplication.h"
#include "RemoteViewAndroid.h"
#include <AK/HashMap.h>
#include <AK/Hex.h>
#include <AK/StringBuilder.h>
#include <LibCore/Environment.h>
#include <LibCore/File.h>
#include <LibCore/Process.h>
#include <LibCore/System.h>
#include <LibIPC/Encoder.h>
#include <LibIPC/Transport.h>
#include <android/api-level.h>
#include <signal.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/wait.h>
#include <unistd.h>

namespace Ladybird {

static HubConnection* s_the;

HubConnection::HubConnection(NonnullOwnPtr<IPC::Transport> transport)
    : IPC::ConnectionToServer<HubClientEndpoint, HubServerEndpoint, HubClientDefaults>(*this, move(transport))
{
    s_the = this;
}

HubConnection::~HubConnection()
{
    if (s_the == this)
        s_the = nullptr;
}

HubConnection& HubConnection::the()
{
    VERIFY(s_the);
    return *s_the;
}

HubConnection* HubConnection::the_if_connected()
{
    return s_the;
}

// The app's end of the channel for launchers, and the Hub's. The app makes it before it starts the Hub, which starts the
// background pages of extensions before it answers: their launchers wait in the channel by then.
static Array<int, 2>& isolated_launcher_channel()
{
    static Array<int, 2> s_channel = [] {
        auto sockets = Core::System::socketpair(AF_LOCAL, SOCK_STREAM | SOCK_CLOEXEC, 0);
        if (sockets.is_error()) {
            warnln("Unable to make a channel for isolated processes: {}", sockets.error());
            return Array<int, 2> { -1, -1 };
        }
        return Array<int, 2> { sockets.value()[0].release(), sockets.value()[1].release() };
    }();
    return s_channel;
}

bool HubConnection::give_isolated_process_launcher(int fd)
{
    auto channel = isolated_launcher_channel()[0];
    if (channel < 0) {
        (void)Core::System::close(fd);
        return false;
    }
    char byte = 0;
    iovec io { &byte, 1 };
    alignas(cmsghdr) char control[CMSG_SPACE(sizeof(int))] {};
    msghdr message {};
    message.msg_iov = &io;
    message.msg_iovlen = 1;
    message.msg_control = control;
    message.msg_controllen = sizeof(control);
    auto* cmsg = CMSG_FIRSTHDR(&message);
    cmsg->cmsg_level = SOL_SOCKET;
    cmsg->cmsg_type = SCM_RIGHTS;
    cmsg->cmsg_len = CMSG_LEN(sizeof(int));
    memcpy(CMSG_DATA(cmsg), &fd, sizeof(int));
    ssize_t sent;
    do {
        sent = sendmsg(channel, &message, MSG_NOSIGNAL);
    } while (sent < 0 && errno == EINTR);
    (void)Core::System::close(fd);
    return sent == 1;
}

// Writes down how the Hub ended, for the crash report that the app offers (CrashReports.kt). Android keeps a record of the
// app's own end, but none of its children's.
static void write_down_end_of_hub(ByteString const& description)
{
    auto const* cache_directory = getenv("XDG_CACHE_HOME");
    if (!cache_directory)
        return;
    auto file = Core::File::open(ByteString::formatted("{}/hub-exit.txt", cache_directory), Core::File::OpenMode::Write | Core::File::OpenMode::Truncate);
    if (!file.is_error())
        (void)file.value()->write_until_depleted(description.bytes());
}

static void record_end_of_hub(pid_t pid)
{
    // The Hub's end of the connection closes a moment before it's gone.
    int status = 0;
    pid_t ended = 0;
    for (int attempt = 0; attempt < 50 && ended == 0; ++attempt) {
        ended = waitpid(pid, &status, WNOHANG);
        if (ended == 0)
            usleep(10'000);
    }
    ByteString description;
    if (ended == 0)
        description = "closed its connection but still runs";
    else if (ended < 0)
        description = "ended, and nothing tells how";
    else if (WIFSIGNALED(status))
        description = ByteString::formatted("ended by signal {} ({})", WTERMSIG(status), strsignal(WTERMSIG(status)));
    else
        description = ByteString::formatted("ended with exit code {}", WEXITSTATUS(status));
    write_down_end_of_hub(description);
}

ErrorOr<NonnullRefPtr<HubConnection>> HubConnection::launch(ByteString const& native_library_directory, Hub::UIInfo const& ui_info, Vector<ByteString> extra_arguments)
{
    auto hub_path = ByteString::formatted("{}/libladybird-hub.so", native_library_directory);

    IPC::MessageBuffer ui_info_buffer;
    IPC::Encoder encoder { ui_info_buffer };
    TRY(encoder.encode(ui_info));

    Vector<ByteString> arguments;
    arguments.append(ByteString::formatted("--ui-info={}", encode_hex(ui_info_buffer.data().span())));
    arguments.append(ByteString::formatted("--ui-pid={}", Core::System::getpid()));
    if (getenv("LADYBIRD_DISABLE_SANDBOX"))
        arguments.append("--disable-sandbox"sv);
    if (getenv("LADYBIRD_FORCE_CPU_PAINTING"))
        arguments.append("--force-cpu-painting"sv);
    arguments.extend(move(extra_arguments));

    Core::ProcessSpawnOptions spawn_options {
        .name = "ladybird-hub"sv,
        .executable = hub_path,
        .die_with_parent = true,
        .arguments = arguments,
    };

    // An app's standard output and error go nowhere, and Rust writes the message of a panic there. Keep what the Hub and
    // its helpers write in a log file in the cache directory instead (adb shell run-as <package> cat cache/ladybird.log).
    // Both append, so that the app can empty the file when it grows too big (LadybirdActivity.trimEngineLog()).
    if (auto const* cache_directory = getenv("XDG_CACHE_HOME")) {
        auto log_path = ByteString::formatted("{}/ladybird.log", cache_directory);
        spawn_options.file_actions.append(Core::FileAction::OpenFile { .path = log_path, .mode = Core::File::OpenMode::Write | Core::File::OpenMode::Truncate | Core::File::OpenMode::Append, .fd = STDOUT_FILENO });
        spawn_options.file_actions.append(Core::FileAction::OpenFile { .path = log_path, .mode = Core::File::OpenMode::Write | Core::File::OpenMode::Append, .fd = STDERR_FILENO });
    }

    auto sockets = TRY(Core::System::socketpair(AF_LOCAL, SOCK_STREAM | SOCK_CLOEXEC, 0));
    spawn_options.inherited_handles.append({ "ipc"sv, sockets[1] });

    // The helpers that the system's services work for tell the system's libraries (SandboxAndroid.cpp).
    TRY(Core::Environment::set("LADYBIRD_TARGET_SDK_VERSION"sv, ByteString::number(android_get_application_target_sdk_version()), Core::Environment::Overwrite::Yes));

    // The connections to the isolated processes that the app keeps ready for the Hub's helpers (IsolatedHelperService.kt).
    auto uses_isolated_processes = !getenv("LADYBIRD_DISABLE_SANDBOX");
    if (uses_isolated_processes) {
        auto launcher_fd = isolated_launcher_channel()[1];
        if (launcher_fd < 0)
            return Error::from_string_literal("There is no channel for isolated processes");
        spawn_options.file_actions.append(Core::FileAction::DupFd { .write_fd = launcher_fd, .fd = launcher_fd });
        TRY(Core::Environment::set("LADYBIRD_ISOLATED_LAUNCHERS"sv, ByteString::number(launcher_fd), Core::Environment::Overwrite::Yes));
    }

    auto process = Core::Process::spawn(spawn_options);
    (void)Core::Environment::unset("LADYBIRD_ISOLATED_LAUNCHERS"sv);
    if (process.is_error()) {
        write_down_end_of_hub(ByteString::formatted("couldn't be started: {}", process.error()));
        return process.release_error();
    }
    sockets[1].close();
    // NB: The app keeps no copy of the Hub's end, so that it notices when the Hub is gone.
    if (uses_isolated_processes)
        (void)Core::System::close(exchange(isolated_launcher_channel()[1], -1));

    auto transport = TRY(IPC::Transport::adopt_socket(move(sockets[0])));
    auto connection = adopt_ref(*new HubConnection(move(transport)));

    connection->m_hub_pid = process.value().pid();
    auto state = connection->try_initialize();
    if (state.is_error()) {
        record_end_of_hub(connection->m_hub_pid);
        return Error::from_string_literal("The Hub ended before it answered");
    }
    connection->m_initial_state = state.release_value();
    connection->m_settings_json = connection->m_initial_state.settings_json;
    connection->m_did_initialize = true;
    connection->set_peer_owns_this_process(true);
    connection->async_ui_did_start();
    return connection;
}

void HubConnection::die()
{
    // Every tab lives in the Hub, so there's nothing to show without it. Android restarts the app when it's opened again.
    warnln("Lost the connection to the Hub");
    if (m_did_initialize) {
        record_end_of_hub(m_hub_pid);
        Core::Process::terminate_immediately(1);
    }
}

void HubConnection::settings_changed(ByteString settings_json, u64)
{
    m_settings_json = move(settings_json);
}

void HubConnection::app_open_url_in_new_tab(URL::URL url, Web::HTML::ActivateTab activate_tab, Optional<u64>, WebView::IsPrivate is_private)
{
    AndroidApplication::open_url_in_new_tab(url.to_string(), activate_tab == Web::HTML::ActivateTab::Yes, is_private == WebView::IsPrivate::Yes);
}

void HubConnection::app_open_view_in_new_tab(u64 view_id, Optional<u64> source_view_id, WebView::IsPrivate, Web::HTML::ActivateTab activate_tab)
{
    if (source_view_id.has_value()) {
        if (auto* source = RemoteViewAndroid::find(*source_view_id)) {
            source->did_request_new_view(view_id, activate_tab);
            return;
        }
    }
    warnln("Hub asked for a tab for view {}, which no tab asked for", view_id);
}

void HubConnection::app_set_clipboard_text(String text, WebView::Application::ClipboardType)
{
    AndroidApplication::set_clipboard_text(text);
}

void HubConnection::app_read_clipboard_text(WebView::Application::ClipboardType, IPC::Reply<Utf16String> reply)
{
    reply(Utf16String::from_utf8(AndroidApplication::clipboard_text()));
}

void HubConnection::app_read_clipboard_item(IPC::Reply<Web::Clipboard::SystemClipboardItem> reply)
{
    Web::Clipboard::SystemClipboardItem item;
    if (auto text = AndroidApplication::clipboard_text(); !text.is_empty())
        item.system_clipboard_representations.append({ "text/plain"_string, text.to_byte_string() });
    reply(item);
}

// A page's copy or cut comes here with its text. Of images, which have a PNG, Kotlin only takes those it asked for.
void HubConnection::app_insert_clipboard_item(Web::Clipboard::SystemClipboardItem item)
{
    for (auto const& representation : item.system_clipboard_representations) {
        if (representation.name == "image/png"sv && representation.data.has<ByteString>()) {
            AndroidApplication::did_copy_image(representation.data.get<ByteString>().bytes());
            return;
        }
    }
    for (auto const& representation : item.system_clipboard_representations) {
        if (representation.name == "text/plain"sv && representation.data.has<ByteString>()) {
            AndroidApplication::did_copy_text(String::from_utf8_with_replacement_character(representation.data.get<ByteString>()));
            return;
        }
    }
}

void HubConnection::download_added(Hub::DownloadState download)
{
    AndroidApplication::download_changed(download);
}

void HubConnection::download_updated(Hub::DownloadState download)
{
    AndroidApplication::download_changed(download);
}

void HubConnection::did_upgrade_to_https(String host, bool is_private)
{
    AndroidApplication::did_upgrade_to_https(host, is_private);
}

void HubConnection::media_is_any_playing_change(bool is_any_playing)
{
    AndroidApplication::media_playing_changed(is_any_playing);
}

void HubConnection::media_session_update(Optional<Web::MediaSession::MediaSessionState> state)
{
    AndroidApplication::media_session_changed(state);
}

void HubConnection::translator_detect_language(Web::TranslationLanguageSample sample, IPC::Reply<Optional<String>> reply)
{
    AndroidApplication::translator_detect_language(m_language_detections.add(move(reply)), sample);
}

void HubConnection::translator_target_languages(String source_language, Vector<String> candidates, IPC::Reply<Vector<WebView::Translator::TargetLanguage>> reply)
{
    AndroidApplication::translator_target_languages(m_target_language_requests.add(move(reply)), source_language, candidates);
}

// NB: Android has one kind of model, so there's no higher quality to prefer.
void HubConnection::translator_create_session(u64 session_id, String source_language, String target_language, bool)
{
    AndroidApplication::translator_create_session(session_id, source_language, target_language);
}

void HubConnection::translator_close_session(u64 session_id)
{
    AndroidApplication::translator_close_session(session_id);
}

void HubConnection::translator_translate(u64 session_id, Web::TranslationUnit unit, IPC::Reply<Optional<Vector<Web::TranslationRun>>> reply)
{
    AndroidApplication::translator_translate(m_translations.add(move(reply)), session_id, unit);
}

void HubConnection::translator_open_language_download_settings()
{
    AndroidApplication::translator_open_language_download_settings();
}

void HubConnection::platform_authenticator_verify_user(u64 verification_id, String action)
{
    AndroidApplication::platform_authenticator_verify_user(verification_id, action);
}

void HubConnection::platform_authenticator_cancel_user_verification(u64 verification_id)
{
    AndroidApplication::platform_authenticator_cancel_user_verification(verification_id);
}

void HubConnection::platform_authenticator_save_credentials(ByteString credentials_json)
{
    AndroidApplication::platform_authenticator_save_credentials(credentials_json);
}

void HubConnection::isolated_process_launcher_taken()
{
    AndroidApplication::isolated_process_launcher_taken();
}

void HubConnection::external_url_resolve_handler(URL::URL url, IPC::Reply<Optional<u64>, String, bool> reply)
{
    AndroidApplication::resolve_external_url_handler(m_external_url_handlers.add(move(reply)), url.serialize());
}

void HubConnection::external_url_launch(u64 handler_id, URL::URL url, IPC::Reply<bool> reply)
{
    AndroidApplication::launch_external_url(handler_id, m_external_url_launches.add(move(reply)), url.serialize());
}

void HubConnection::external_url_release_handler(u64 handler_id)
{
    AndroidApplication::release_external_url_handler(handler_id);
}

void HubConnection::view_request_external_url_confirmation(u64 view_id, URL::URL url, URL::Origin initiator_origin, String application_name, IPC::Reply<bool> reply)
{
    auto* view = RemoteViewAndroid::find(view_id);
    if (!view) {
        reply(false);
        return;
    }
    auto initiator = initiator_origin.is_opaque() ? String {} : initiator_origin.serialize();
    AndroidApplication::request_external_url_confirmation(m_confirmations.add(move(reply)), url.serialize(), initiator, application_name, view->is_private());
}

#define FOR_VIEW(view_id, action)                       \
    do {                                                \
        if (auto* view = RemoteViewAndroid::find(view_id)) \
            view->action;                               \
    } while (0)

void HubConnection::view_install_backing_stores(u64 view_id, u64 page_id, Vector<i32> bitmap_ids, Vector<Gfx::SharedImage> backing_stores)
{
    if (auto* view = RemoteViewAndroid::find(view_id)) {
        view->did_install_backing_stores(page_id, move(bitmap_ids), move(backing_stores));
        return;
    }
    // A view that's gone will never show these, so the front backing store goes straight back.
    if (!bitmap_ids.is_empty())
        async_release_backing_store(page_id, bitmap_ids[0]);
}

void HubConnection::view_add_backing_stores(u64 view_id, Vector<i32> bitmap_ids, Vector<Gfx::SharedImage> backing_stores)
{
    FOR_VIEW(view_id, did_add_backing_stores(move(bitmap_ids), move(backing_stores)));
}

void HubConnection::view_retire_backing_stores(u64 view_id, Vector<i32> bitmap_ids)
{
    FOR_VIEW(view_id, did_retire_backing_stores(move(bitmap_ids)));
}

void HubConnection::view_frame_acquire_fence(u64 view_id, u64 page_id, i32 bitmap_id, IPC::File fence)
{
    if (auto* view = RemoteViewAndroid::find(view_id))
        view->did_receive_frame_acquire_fence(page_id, bitmap_id, move(fence));
}

void HubConnection::view_present_backing_store(u64 view_id, u64 page_id, i32 bitmap_id, Gfx::IntSize size, double device_pixel_ratio)
{
    if (auto* view = RemoteViewAndroid::find(view_id)) {
        view->did_present_backing_store(page_id, bitmap_id, size, device_pixel_ratio);
        return;
    }
    async_release_backing_store(page_id, bitmap_id);
}

void HubConnection::view_accept_presented_backing_store(u64 view_id, i32, Gfx::IntRect)
{
    FOR_VIEW(view_id, did_accept_presented_backing_store());
}

void HubConnection::view_keep_front_backing_store_as_backup(u64 view_id)
{
    FOR_VIEW(view_id, keep_front_backing_store_as_backup());
}

void HubConnection::view_clear_backup_backing_store(u64 view_id)
{
    FOR_VIEW(view_id, clear_backup_backing_store());
}

void HubConnection::view_clear_backing_stores(u64 view_id)
{
    FOR_VIEW(view_id, clear_backing_stores());
}

void HubConnection::view_state_changed(u64 view_id, Hub::ViewState state)
{
    FOR_VIEW(view_id, did_change_state(move(state)));
}

void HubConnection::view_navigation_load_start(u64 view_id, URL::URL)
{
    FOR_VIEW(view_id, did_start_loading());
}

void HubConnection::view_load_finish(u64 view_id, URL::URL url)
{
    FOR_VIEW(view_id, did_finish_loading(url));
}

void HubConnection::view_title_change(u64 view_id, Utf16String title)
{
    FOR_VIEW(view_id, did_change_title(title));
}

void HubConnection::view_url_change(u64 view_id, URL::URL url)
{
    FOR_VIEW(view_id, did_change_url(url));
}

void HubConnection::view_loading_state_change(u64, bool)
{
    // view_navigation_load_start() and view_load_finish() say the same, with more detail.
}

// NB: The icon's URL and the redirects that led to the page are for a bookmark store that falls back to a site's
//     favicon, as Qt's does. Android's bookmarks keep the icon a page shows.
void HubConnection::view_favicon_change(u64 view_id, Optional<Gfx::ShareableBitmap> favicon, Optional<URL::URL>, Vector<URL::URL>)
{
    FOR_VIEW(view_id, did_change_favicon(favicon));
}

void HubConnection::view_theme_color_change(u64 view_id, Gfx::Color color)
{
    FOR_VIEW(view_id, did_change_theme_color(color));
}

void HubConnection::view_scrolled_to_top_change(u64 view_id, bool scrolled_to_top)
{
    FOR_VIEW(view_id, did_change_scrolled_to_top(scrolled_to_top));
}

void HubConnection::view_external_url_failed(u64 view_id, URL::URL url)
{
    FOR_VIEW(view_id, did_fail_to_open_external_url(url));
}

// Only the answers to touches matter here, which tell whether the page took the finger's drag.
void HubConnection::view_finish_handling_mouse_event(u64 view_id, u64 input_id, Web::MouseEvent event, Web::EventResult result)
{
    if (auto const* pointer = event.pointer_data.ptr(); pointer && pointer->pointer_type == Web::PointerType::Touch)
        FOR_VIEW(view_id, did_finish_handling_touch_event(input_id, result));
}

void HubConnection::view_autofill_form_change(u64 view_id, Optional<WebView::AutofillFormOfSite> form)
{
    FOR_VIEW(view_id, did_change_autofill_form(form));
}

void HubConnection::view_autofill_form_submit(u64 view_id, WebView::AutofillFormOfSite form)
{
    FOR_VIEW(view_id, did_submit_autofill_form(form));
}

void HubConnection::view_input_method_state_change(u64 view_id)
{
    // The new state arrives in a view_state_changed() right before this.
    FOR_VIEW(view_id, did_change_input_method_state());
}

void HubConnection::view_open_new_view(u64 view_id, u64 new_view_id, Hub::ViewState, Web::HTML::ActivateTab activate_tab, Web::HTML::WebViewHints)
{
    if (auto* view = RemoteViewAndroid::find(view_id)) {
        view->did_request_new_view(new_view_id, activate_tab);
        return;
    }
    async_destroy_view(new_view_id);
}

void HubConnection::view_activate_tab(u64 view_id)
{
    FOR_VIEW(view_id, did_request_activation());
}

void HubConnection::view_close(u64 view_id)
{
    FOR_VIEW(view_id, did_request_close());
}

void HubConnection::view_request_context_menu(u64 view_id, WebView::ContextMenuRequest request)
{
    FOR_VIEW(view_id, did_request_context_menu(request));
}

void HubConnection::view_request_alert(u64 view_id, URL::Origin origin, Utf16String message, IPC::Reply<> reply)
{
    if (auto* view = RemoteViewAndroid::find(view_id))
        view->did_request_alert(origin, message, move(reply));
    else
        reply();
}

void HubConnection::view_request_confirm(u64 view_id, URL::Origin origin, Utf16String message, IPC::Reply<bool> reply)
{
    if (auto* view = RemoteViewAndroid::find(view_id))
        view->did_request_confirm(origin, message, move(reply));
    else
        reply(false);
}

void HubConnection::view_request_prompt(u64 view_id, URL::Origin origin, Utf16String message, Utf16String default_value, IPC::Reply<Optional<Utf16String>> reply)
{
    if (auto* view = RemoteViewAndroid::find(view_id))
        view->did_request_prompt(origin, message, default_value, move(reply));
    else
        reply({});
}

void HubConnection::view_request_select_dropdown(u64 view_id, Gfx::IntRect, float, Vector<Web::HTML::SelectItem> items, IPC::Reply<Optional<u32>> reply)
{
    if (auto* view = RemoteViewAndroid::find(view_id))
        view->did_request_select_dropdown(items, move(reply));
    else
        reply({});
}

void HubConnection::view_update_select_dropdown(u64 view_id, Gfx::IntRect, float, Vector<Web::HTML::SelectItem> items)
{
    FOR_VIEW(view_id, did_update_select_dropdown(items));
}

void HubConnection::view_request_file_picker(u64 view_id, Web::HTML::FileFilter accepted_file_types, Web::HTML::AllowMultipleFiles allow_multiple_files, IPC::Reply<Vector<Web::HTML::SelectedFile>> reply)
{
    auto* view = RemoteViewAndroid::find(view_id);
    if (!view) {
        reply({});
        return;
    }
    view->did_request_file_picker(accepted_file_types, allow_multiple_files, move(reply));
}

void HubConnection::view_request_color_picker(u64 view_id, u64 picker_id, Color current_color)
{
    auto* view = RemoteViewAndroid::find(view_id);
    if (!view) {
        async_view_color_picker_update(view_id, picker_id, {}, Web::HTML::ColorPickerUpdateState::Closed);
        return;
    }
    view->did_request_color_picker(picker_id, current_color);
}

void HubConnection::view_withdraw_color_picker(u64 view_id)
{
    FOR_VIEW(view_id, did_withdraw_color_picker());
}

void HubConnection::view_request_date_picker(u64 view_id, Utf16String input_type, Utf16String value, Utf16String minimum, Utf16String maximum, IPC::Reply<Optional<Utf16String>> reply)
{
    auto* view = RemoteViewAndroid::find(view_id);
    if (!view) {
        reply({});
        return;
    }
    view->did_request_date_picker(input_type, value, minimum, maximum, move(reply));
}

void HubConnection::view_request_permission(u64 view_id, WebView::PermissionPromptRequest request, IPC::Reply<Web::Permissions::PromptOutcome> reply)
{
    auto* view = RemoteViewAndroid::find(view_id);
    if (!view) {
        reply(Web::Permissions::PromptOutcome::Cancelled);
        return;
    }
    auto answer_id = m_permission_requests.add(move(reply), [view_id](u64 answer_id) {
        FOR_VIEW(view_id, did_cancel_permission_prompt(answer_id));
    });
    view->did_request_permission(answer_id, request);
}

// Notifications are Android's, which LadybirdActivity.kt posts and reports on.
void HubConnection::notification_show(u64 id, u64, Optional<u64> replaces, Web::NotificationsAPI::NotificationData data, String attribution, Optional<Gfx::ShareableBitmap> icon)
{
    AndroidApplication::show_notification(id, replaces, data, attribution, icon);
}

void HubConnection::notification_close(u64 id)
{
    AndroidApplication::close_notification(id);
}

void HubConnection::app_focus_view_from_notification(u64 view_id)
{
    FOR_VIEW(view_id, did_request_activation());
}

void HubConnection::app_open_url_in_new_tab_from_notification(URL::URL url, Optional<u64>, WebView::IsPrivate is_private)
{
    AndroidApplication::open_url_in_new_tab(url.to_string(), true, is_private == WebView::IsPrivate::Yes);
}

// Asks the user to let the app use the microphone or the camera, once a site they allowed it starts to capture.
void HubConnection::capture_request_authorization(WebView::CaptureDevice device, IPC::Reply<WebView::CaptureAuthorization> reply)
{
    AndroidApplication::request_capture_authorization(m_capture_requests.add(move(reply)), device);
}

// The settings page asks to make Ladybird the default browser, which Android's role of the browser decides.
void HubConnection::default_browser_make_default(IPC::Reply<WebView::MakeDefaultBrowserResult> reply)
{
    AndroidApplication::make_default_browser(m_default_browser_requests.add(move(reply)));
}

// The location comes from Android's LocationManager, which LadybirdActivity.kt asks.
void HubConnection::geolocation_start()
{
    AndroidApplication::geolocation_request(AndroidApplication::GeolocationRequest::Start, 0);
}

// Kotlin's Geolocation has one kind of ID for the Hub's watches and our requests for a position, so this bit sets the
// requests apart. The Hub counts its watches from the bottom.
static constexpr u64 position_request_bit = 1ull << 62;

void HubConnection::geolocation_request_position(IPC::Reply<Hub::GeolocationResult> reply)
{
    auto id = m_position_requests.add(move(reply), [](u64 id) {
        AndroidApplication::geolocation_request(AndroidApplication::GeolocationRequest::CancelPosition, id | position_request_bit);
    });
    AndroidApplication::geolocation_request(AndroidApplication::GeolocationRequest::Position, id | position_request_bit);
}

void HubConnection::did_get_position(u64 id, Core::GeolocationCoordinates const& coordinates)
{
    if (id & position_request_bit)
        m_position_requests.answer(id & ~position_request_bit, coordinates);
    else
        async_geolocation_position(id, coordinates);
}

void HubConnection::did_fail_to_get_position(u64 id, Core::GeolocationError const& error)
{
    if (id & position_request_bit)
        m_position_requests.answer(id & ~position_request_bit, error);
    else
        async_geolocation_error(id, error);
}

void HubConnection::geolocation_start_watching(u64 id)
{
    AndroidApplication::geolocation_request(AndroidApplication::GeolocationRequest::Watch, id);
}

void HubConnection::geolocation_stop_watching(u64 id)
{
    AndroidApplication::geolocation_request(AndroidApplication::GeolocationRequest::StopWatching, id);
}

void HubConnection::view_request_passkey_choice(u64 view_id, WebView::PasskeyChoiceKind kind, String rp_id, Vector<Utf16String> options, IPC::Reply<Optional<u32>> reply)
{
    auto* view = RemoteViewAndroid::find(view_id);
    if (!view) {
        reply({});
        return;
    }
    view->did_request_passkey_choice(m_passkey_choices.add(move(reply)), kind, rp_id, options);
}

void HubConnection::view_dismiss_passkey_prompt(u64 view_id)
{
    FOR_VIEW(view_id, did_dismiss_passkey_prompt());
}

// The engine has no security keys or phones to sign in with on Android, and the passkeys that the app keeps are confirmed
// with the system's prompt, not a PIN, so these are not asked. Without an answer, the page would wait for one.

void HubConnection::view_request_security_key_prompt(u64, WebView::SecurityKeyPromptKind, String, ByteBuffer, IPC::Reply<> reply)
{
    reply();
}

void HubConnection::view_request_pin(u64, WebView::PinPromptReason, String, IPC::Reply<Optional<String>> reply)
{
    reply({});
}

void HubConnection::spell_checker_find_text_replacement(i64, Utf16String, IPC::Reply<Optional<Web::TextReplacement>> reply)
{
    reply({});
}

void HubConnection::view_find_in_page(u64 view_id, size_t current_match_index, Optional<size_t> total_match_count)
{
    FOR_VIEW(view_id, did_find_in_page(current_match_index, total_match_count));
}

void HubConnection::view_discard(u64 view_id, u64 generation)
{
    FOR_VIEW(view_id, did_request_discard(generation));
}

void HubConnection::view_web_content_crashed(u64 view_id, WebView::ViewImplementation::WebContentCrashReason)
{
    FOR_VIEW(view_id, did_crash());
}

void HubConnection::view_fullscreen_window(u64 view_id)
{
    FOR_VIEW(view_id, did_request_fullscreen_window());
}

void HubConnection::view_exit_fullscreen_window(u64 view_id)
{
    FOR_VIEW(view_id, did_exit_fullscreen_window());
}

void HubConnection::view_did_take_full_screenshot(u64 view_id, u64 request_id, Optional<ByteString> path)
{
    FOR_VIEW(view_id, did_take_full_screenshot(request_id, path));
}

void HubConnection::view_page_content(u64 view_id, u64 request_id, Optional<URL::URL> url, Optional<URL::URL> manifest_url, String title, String html)
{
    FOR_VIEW(view_id, did_receive_page_content(request_id, url, manifest_url, title, html));
}

void HubConnection::extension_actions_changed(Vector<Hub::ExtensionAction> actions, bool has_loaded_extensions)
{
    m_extension_names.clear();
    for (auto const& action : actions)
        m_extension_names.set(action.extension_id, action.display_name);
    AndroidApplication::extension_actions_changed(actions, has_loaded_extensions);
}

// NB: The header of a popup names the extension as the Hub knows it, never as its page calls itself.
void HubConnection::extension_popup_open(u64 view_id, u64 owner_view_id, String extension_id, Gfx::IntSize size)
{
    auto name = m_extension_names.get(extension_id).value_or(extension_id);
    AndroidApplication::extension_popup_open(view_id, owner_view_id, name, size);
}

void HubConnection::extension_popup_resize(u64 view_id, Gfx::IntSize size)
{
    AndroidApplication::extension_popup_resize(view_id, size);
}

void HubConnection::extension_popup_show(u64 view_id)
{
    AndroidApplication::extension_popup_show(view_id);
}

void HubConnection::extension_popup_close(u64 view_id)
{
    AndroidApplication::extension_popup_close(view_id);
}

// The groups of what an extension may do, as lines under their headings.
static void append_permission_groups(StringBuilder& builder, Vector<Hub::ExtensionPermissionGroup> const& groups)
{
    for (auto const& group : groups) {
        builder.append("\n\n"sv);
        builder.append(group.heading);
        for (auto const& line : group.lines)
            builder.appendff("\n• {}", line);
    }
}

void HubConnection::extension_install_prompt(Hub::ExtensionInstallPrompt prompt, IPC::Reply<bool> reply)
{
    StringBuilder message;
    if (!prompt.version_line.is_empty()) {
        message.append(prompt.version_line);
        message.append("\n\n"sv);
    }
    message.append(prompt.intro);
    append_permission_groups(message, prompt.groups);
    if (prompt.kept_intro.has_value()) {
        message.append("\n\n"sv);
        message.append(*prompt.kept_intro);
        append_permission_groups(message, prompt.kept_groups);
    }
    if (!prompt.notice.is_empty()) {
        message.append("\n\n"sv);
        message.append(prompt.notice);
    }
    AndroidApplication::extension_prompt(m_confirmations.add(move(reply), AndroidApplication::extension_prompt_close), true, prompt.title, message.to_string_without_validation());
}

void HubConnection::extension_permission_prompt(Hub::ExtensionPermissionPrompt prompt, IPC::Reply<bool> reply)
{
    StringBuilder message;
    message.append(prompt.intro);
    append_permission_groups(message, prompt.groups);
    AndroidApplication::extension_prompt(m_confirmations.add(move(reply), AndroidApplication::extension_prompt_close), false, prompt.title, message.to_string_without_validation());
}

void HubConnection::extension_notice(String title, String text)
{
    AndroidApplication::extension_notice(title, text);
}

void HubConnection::choose_extension_to_install()
{
    AndroidApplication::choose_extension_to_install();
}

// FIXME: Show the sidebars of extensions, as a sheet over the page.
void HubConnection::extension_sidebar_open(u64 view_id, u64, String)
{
    async_destroy_view(view_id);
}

void HubConnection::window_request(WebView::WindowRequest request, IPC::Reply<Optional<String>, Optional<u64>> reply)
{
    AndroidApplication::window_request(m_window_requests.add(move(reply)), request);
}

// NB: Android doesn't tell an app for how long the user has touched nothing, as they may be using another one. As on the
//     other systems that don't tell, the user counts as active.
void HubConnection::extension_idle_time(IPC::Reply<u64> reply)
{
    reply(0);
}

// FIXME: Let extensions search and change the history and the bookmarks, and read the recently closed tabs, which the app
//        keeps in BrowserStore.kt. Until then they find none and their changes fail, rather than waiting for an answer
//        forever.
void HubConnection::extension_history_search(WebView::ExtensionHistorySearch, IPC::Reply<Vector<WebView::ExtensionHistoryPage>> reply)
{
    reply({});
}

void HubConnection::extension_add_history_visit(WebView::ExtensionHistoryVisit, IPC::Reply<bool> reply)
{
    reply(false);
}

void HubConnection::extension_remove_history_entry(URL::URL, IPC::Reply<bool> reply)
{
    reply(false);
}

void HubConnection::extension_bookmarks_read(IPC::Reply<String> reply)
{
    reply("[]"_string);
}

void HubConnection::extension_bookmarks_edit(String, IPC::Reply<String> reply)
{
    // What WebView::ExtensionPlaces::edit_bookmarks() answers for an edit that it can't make.
    reply(R"({"error":"The bookmarks cannot be changed"})"_string);
}

void HubConnection::extension_read_closed_tabs(IPC::Reply<String> reply)
{
    reply("[]"_string);
}

void HubConnection::extension_restore_closed_tab(Optional<u64>, IPC::Reply<Optional<String>, u64> reply)
{
    reply("There is no such closed tab"_string, 0);
}

}
