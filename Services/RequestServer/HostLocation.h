/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#pragma once

#include <AK/StringView.h>
#include <AK/Types.h>

namespace RequestServer {

// What a connection to a host tells the RequestServers of a session about it, see LocalNetworkGuard.
enum class HostLocation : u8 {
    // It had an address on the internet, without TLS.
    Internet,
    // A host of this registrable domain had an address on the local network, and the user navigated to it.
    NavigatedLocalNetwork,
};

// Whether the host is one of those that a domain with a dot before it stands for: the domain and everything below it.
inline bool is_among_hosts(StringView host, StringView domain_with_dot)
{
    return host.ends_with(domain_with_dot) || host == domain_with_dot.substring_view(1);
}

}
