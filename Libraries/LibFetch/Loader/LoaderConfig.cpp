/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#include <AK/Diagnostics.h>
#include <AK/MutexProtected.h>
#include <AK/NeverDestroyed.h>
#include <AK/RefPtr.h>
#include <LibFetch/Loader/LoaderConfig.h>
#include <LibUnicode/Locale.h>
#include <LibWebCommon/Loader/UserAgent.h>

namespace Web {

static NonnullRefPtr<LoaderConfigSnapshot const> default_loader_config()
{
    LoaderConfig config {
        .user_agent = MUST(String::from_utf8(default_user_agent)),
        .site_compatibility = make_ref_counted<SharedSiteCompatibilityData>(SiteCompatibilityData {}),
        .preferred_languages = default_preferred_languages(),
    };
    Unicode::set_default_locale_from_preferred_languages(config.preferred_languages);
    return make_ref_counted<LoaderConfigSnapshot>(move(config));
}

static MutexProtected<NonnullRefPtr<LoaderConfigSnapshot const>>& loader_config()
{
    static NeverDestroyed<MutexProtected<NonnullRefPtr<LoaderConfigSnapshot const>>> loader_config(default_loader_config());
    return *loader_config;
}

static Optional<String>& user_agent_of_this_thread()
{
#ifdef AK_COMPILER_CLANG
    AK_IGNORE_DIAGNOSTIC("-Wexit-time-destructors", static thread_local Optional<String> user_agent)
#else
    static thread_local Optional<String> user_agent;
#endif
    return user_agent;
}

void set_user_agent_of_this_thread(String user_agent)
{
    user_agent_of_this_thread() = move(user_agent);
}

NonnullRefPtr<LoaderConfigSnapshot const> current_loader_config()
{
    auto snapshot = loader_config().with_locked([](auto const& snapshot) { return snapshot; });
    auto const& user_agent = user_agent_of_this_thread();
    if (!user_agent.has_value() || *user_agent == snapshot->config.user_agent)
        return snapshot;
    auto config = snapshot->config;
    config.user_agent = *user_agent;
    return make_ref_counted<LoaderConfigSnapshot>(move(config));
}

void update_loader_config(Function<void(LoaderConfig&)> const& change)
{
    loader_config().with_locked([&](auto& snapshot) {
        auto config = snapshot->config;
        change(config);
        VERIFY(!config.preferred_languages.is_empty());
        if (config.preferred_languages != snapshot->config.preferred_languages)
            Unicode::set_default_locale_from_preferred_languages(config.preferred_languages);
        snapshot = make_ref_counted<LoaderConfigSnapshot>(move(config));
    });
}

void set_site_compatibility_data(SiteCompatibilityData data)
{
    update_loader_config([&](auto& config) {
        config.site_compatibility = make_ref_counted<SharedSiteCompatibilityData>(move(data));
    });
}

}
