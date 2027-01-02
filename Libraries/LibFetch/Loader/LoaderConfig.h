/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#pragma once

#include <AK/Function.h>
#include <AK/NonnullRefPtr.h>
#include <LibFetch/Export.h>
#include <LibWebCommon/Loader/LoaderConfigSnapshot.h>

namespace Web {

// The process's loader configuration, which any thread may read and change. A snapshot already taken never changes.
FETCH_API NonnullRefPtr<LoaderConfigSnapshot const> current_loader_config();
FETCH_API void update_loader_config(Function<void(LoaderConfig&)> const& change);
// Gives the calling thread a User-Agent of its own, which its snapshots have instead of the process's. A worker has that of
// the tab it runs for, and shares the process with the pages of others.
FETCH_API void set_user_agent_of_this_thread(String);
FETCH_API void set_site_compatibility_data(SiteCompatibilityData);

}
