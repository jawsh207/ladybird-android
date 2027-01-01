/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#pragma once

#include <AK/Error.h>
#include <AK/Function.h>
#include <LibCore/Process.h>
#include <LibWebView/Forward.h>

// On Android, helpers that need neither the network nor the system's devices run in isolated processes: each in a
// process with a user ID of its own, which has no permissions and cannot open the app's files. Only the app's Java side
// can start an isolated process, so it keeps some ready, each with a launcher that starts one helper for the Hub and
// tells when it ends. A helper started by the Hub itself runs as the app's user.
namespace WebView::IsolatedProcesses {

// The UI gives the connections to the launchers on a channel that the Hub gets when it starts, named by this environment
// variable. A helper waits a little for one, as the UI makes the first ones ready while the first tab opens.
static constexpr auto channel_environment_variable = "LADYBIRD_ISOLATED_LAUNCHERS";

// Whether helpers can be started in isolated processes: the UI keeps some ready.
WEBVIEW_API bool are_available();

// The UI is told when one is taken, so that it can make another ready.
WEBVIEW_API void set_launcher_taken_handler(Function<void()>);
// The ProcessMonitor is told when a helper ends, as no SIGCHLD comes for it.
WEBVIEW_API void set_exit_handler(Function<void(pid_t, int wait_status)>);

// Has the helper with the PID give way to the ones that run in the foreground, or run like them again. Does nothing for
// a helper that runs in no isolated process.
WEBVIEW_API ErrorOr<void> set_runs_in_background(pid_t, bool);

// Tells whether the user sees a page of the helper with the PID, which then gets the phone's fastest cores. Does nothing
// for a helper that runs in no isolated process.
WEBVIEW_API ErrorOr<void> set_shows_a_page(pid_t, bool);

// Starts the helper in an isolated process, with the descriptors and environment of the options.
WEBVIEW_API ErrorOr<Core::Process> spawn(Core::ProcessSpawnOptions const&);

}
