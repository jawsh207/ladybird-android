/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#include <AK/AnyOf.h>
#include <AK/Array.h>
#include <AK/HashMap.h>
#include <AK/HashTable.h>
#include <LibURL/Parser.h>
#include <LibURL/Site.h>
#include <RequestServer/LocalNetworkGuard.h>
#include <stdlib.h>

#if !defined(AK_OS_WINDOWS)
#    include <arpa/inet.h>
#    include <netinet/in.h>
#    include <sys/socket.h>
#endif

namespace RequestServer {

#if defined(AK_OS_WINDOWS)

RefPtr<LocalNetworkGuard> LocalNetworkGuard::create(URL::URL const&, Optional<IsolationKey> const&, CausedBy) { return nullptr; }
void LocalNetworkGuard::install(CURL*) { }
bool LocalNetworkGuard::remember_host(String const&, HostLocation) { return false; }

#else

static constexpr size_t maximum_remembered_hosts = 16384;

// Once this many hosts had an address on the internet, all hosts of the registrable domain with the most of them are taken
// to have had one. This is remembered as the domain with a dot before it, see is_among_hosts(). One site with names
// without end can't fill the memory this way, which would keep the user from every device of the local network that has a
// name.
// NB: Not earlier, as it keeps the user from devices with a name in that domain, which may be the user's own. And not
//     only once the memory is full, as the UI process passes no further hosts on then.
static constexpr size_t maximum_ungrouped_hosts = maximum_remembered_hosts / 4 * 3;

// The registrable domains of hosts with a local address that the user navigated to. The hosts of one belong together, such
// as those of services on the same network that share a login.
static HashTable<String>& navigated_local_domains()
{
    static auto& hosts = *new HashTable<String>;
    return hosts;
}

// Hosts that had an address on the internet, without TLS.
static HashTable<String>& public_hosts()
{
    static auto& hosts = *new HashTable<String>;
    return hosts;
}

static String registrable_domain_of(String const& host)
{
    return URL::Host { String { host } }.registrable_domain().value_or(host);
}

static HashMap<String, size_t>& public_hosts_per_domain()
{
    static auto& counts = *new HashMap<String, size_t>;
    return counts;
}

static String all_hosts_of(String const& domain)
{
    return MUST(String::formatted(".{}", domain));
}

bool LocalNetworkGuard::remember_host(String const& host, HostLocation location)
{
    auto& hosts = location == HostLocation::Internet ? public_hosts() : navigated_local_domains();
    if (hosts.contains(host))
        return false;
    auto name = host.bytes_as_string_view();
    auto is_group = name.starts_with('.');
    if (location == HostLocation::Internet) {
        if (is_group) {
            hosts.remove_all_matching([&](auto const& other) { return is_among_hosts(other.bytes_as_string_view(), name); });
            public_hosts_per_domain().remove_all_matching([&](auto const& other, auto) { return is_among_hosts(other.bytes_as_string_view(), name); });
        } else if (hosts.contains(all_hosts_of(registrable_domain_of(host)))) {
            return false;
        }
    }
    if (hosts.size() >= maximum_remembered_hosts) {
        // NB: A site can make up any number of names, so it must not get an earlier one forgotten. Once there are too
        //     many, was_on_internet() takes every name for one of these.
        if (location == HostLocation::Internet)
            return false;
        hosts.clear();
    }
    hosts.set(host);
    if (location == HostLocation::Internet && !is_group)
        ++public_hosts_per_domain().ensure(registrable_domain_of(host));
    return true;
}

// The domain with the most hosts of the internet, once there are so many hosts that these should become one entry.
static Optional<String> domain_to_group()
{
    if (public_hosts().size() < maximum_ungrouped_hosts)
        return {};
    Optional<String> domain;
    size_t most_hosts = 1;
    for (auto const& [other, count] : public_hosts_per_domain()) {
        if (count > most_hosts) {
            most_hosts = count;
            domain = other;
        }
    }
    return domain;
}

void LocalNetworkGuard::did_reach_host(HostLocation location) const
{
    // Addresses stay what they are.
    if (!m_is_domain)
        return;
    // The service tells the UI process, which passes it on to the other RequestServers of the session.
    auto remember = [&](String const& host) {
        if (remember_host(host, location))
            requestserver_service_did_reach_host(host.bytes().data(), host.bytes().size(), to_underlying(location));
    };
    remember(location == HostLocation::Internet ? m_host : m_domain);
    if (location == HostLocation::Internet) {
        if (auto domain = domain_to_group(); domain.has_value())
            remember(all_hosts_of(*domain));
    }
}

static bool is_enabled()
{
    static bool const enabled = getenv("LADYBIRD_GUARD_LOCAL_NETWORK") != nullptr;
    return enabled;
}

// NB: 198.18.0.0/15 is none of these, as apps on the device that filter connections hand out its addresses for every host.
static bool is_local_ipv4(u32 address)
{
    struct Network {
        u32 address;
        u32 prefix_length;
    };
    static constexpr Array networks {
        Network { 0x00000000, 8 },  // 0.0.0.0/8, this device
        Network { 0x0A000000, 8 },  // 10.0.0.0/8
        Network { 0x64400000, 10 }, // 100.64.0.0/10, shared addresses
        Network { 0x7F000000, 8 },  // 127.0.0.0/8, loopback
        Network { 0xA9FE0000, 16 }, // 169.254.0.0/16, link-local
        Network { 0xAC100000, 12 }, // 172.16.0.0/12
        Network { 0xC0A80000, 16 }, // 192.168.0.0/16
        Network { 0xE0000000, 3 },  // 224.0.0.0/3, multicast, reserved and broadcast
    };
    return any_of(networks, [&](auto const& network) {
        return ((address ^ network.address) >> (32 - network.prefix_length)) == 0;
    });
}

static bool is_local_ipv6(u8 const* bytes)
{
    auto embedded_ipv4 = [&](size_t offset) {
        return static_cast<u32>(bytes[offset]) << 24 | static_cast<u32>(bytes[offset + 1]) << 16 | static_cast<u32>(bytes[offset + 2]) << 8 | bytes[offset + 3];
    };
    auto is_zero_until = [&](size_t end) {
        for (size_t i = 0; i < end; ++i) {
            if (bytes[i] != 0)
                return false;
        }
        return true;
    };

    if (is_zero_until(10) && bytes[10] == 0xFF && bytes[11] == 0xFF) // ::ffff:0:0/96, IPv4-mapped
        return is_local_ipv4(embedded_ipv4(12));
    if (is_zero_until(12)) // ::, ::1 and the deprecated IPv4-compatible addresses
        return true;
    static constexpr Array<u8, 12> nat64_prefix { 0x00, 0x64, 0xFF, 0x9B, 0, 0, 0, 0, 0, 0, 0, 0 };
    if (nat64_prefix.span() == ReadonlySpan<u8> { bytes, 12 })
        return is_local_ipv4(embedded_ipv4(12));
    if (bytes[0] == 0x20 && bytes[1] == 0x02) // 2002::/16, 6to4
        return is_local_ipv4(embedded_ipv4(2));
    return (bytes[0] & 0xFE) == 0xFC                        // fc00::/7, unique local
        || (bytes[0] == 0xFE && (bytes[1] & 0x80) == 0x80)  // fe80::/10 and fec0::/10
        || bytes[0] == 0xFF;                                // ff00::/8, multicast
}

static bool is_local_address(sockaddr const& address)
{
    if (address.sa_family == AF_INET)
        return is_local_ipv4(ntohl(reinterpret_cast<sockaddr_in const&>(address).sin_addr.s_addr));
    if (address.sa_family == AF_INET6)
        return is_local_ipv6(reinterpret_cast<sockaddr_in6 const&>(address).sin6_addr.s6_addr);
    return false;
}

static bool is_local_address(char const* address)
{
    in_addr ipv4 {};
    if (inet_pton(AF_INET, address, &ipv4) == 1)
        return is_local_ipv4(ntohl(ipv4.s_addr));
    in6_addr ipv6 {};
    if (inet_pton(AF_INET6, address, &ipv6) == 1)
        return is_local_ipv6(ipv6.s6_addr);
    return false;
}

// Whether the host is on the local network by its very name, whatever the network says.
static bool names_a_local_host(URL::Host const& host)
{
    if (host.is_loopback_or_localhost())
        return true;
    auto serialized_host = host.serialize();
    auto name = serialized_host.bytes_as_string_view();
    if (!host.is_domain())
        return is_local_address(name.trim("[]"sv).to_byte_string().characters());
    name = name.trim("."sv, TrimMode::Right);
    static constexpr Array suffixes { ".localhost"sv, ".local"sv, ".internal"sv, ".home.arpa"sv, ".lan"sv, ".test"sv };
    return !name.contains('.') || any_of(suffixes, [&](auto suffix) { return name.ends_with(suffix); });
}

static bool was_on_internet(String const& host)
{
    if (public_hosts().contains(host) || public_hosts().contains(all_hosts_of(registrable_domain_of(host))))
        return true;
    return public_hosts().size() >= maximum_remembered_hosts && !names_a_local_host(URL::Host { String { host } });
}

RefPtr<LocalNetworkGuard> LocalNetworkGuard::create(URL::URL const& request_url, Optional<IsolationKey> const& key, CausedBy caused_by)
{
    if (!is_enabled() || !request_url.host().has_value())
        return nullptr;
    if (!key.has_value() && caused_by == CausedBy::Browser)
        return nullptr;

    // The site of a WebSocket is that of the fetch that establishes it.
    auto url = request_url;
    if (url.scheme() == "ws"sv)
        url.set_scheme("http"sv);
    else if (url.scheme() == "wss"sv)
        url.set_scheme("https"sv);

    auto access = Access::Refused;
    auto is_same_site = false;
    if (key.has_value()) {
        is_same_site = URL::Site::serialize_for_partitioning(url.origin()) == key->top_level_site;
        if (key->is_cross_site_main_frame_navigation) {
            access = Access::Navigation;
        } else if (auto top_level_site = URL::Parser::basic_parse(key->top_level_site); top_level_site.has_value()) {
            // Documents of the device itself have no host.
            if (!top_level_site->host().has_value() || top_level_site->host()->is_empty_host() || names_a_local_host(*top_level_site->host()))
                access = Access::Allowed;
        }
    }

    auto serialized_host = url.host()->serialize();
    auto host = serialized_host.bytes_as_string_view().trim("."sv, TrimMode::Right).to_ascii_lowercase_string();
    return adopt_ref(*new LocalNetworkGuard(move(host), url.host()->is_domain(), url.scheme() == "https"sv, is_same_site, access));
}

LocalNetworkGuard::LocalNetworkGuard(String host, bool is_domain, bool is_authenticated, bool is_same_site, Access access)
    : m_host(move(host))
    , m_domain(URL::Host { String { m_host } }.registrable_domain().value_or(m_host))
    , m_is_domain(is_domain)
    , m_is_authenticated(is_authenticated)
    , m_is_same_site(is_same_site)
    , m_access(access)
{
}

bool LocalNetworkGuard::may_connect_to(bool address_is_local)
{
    if (!address_is_local) {
        if (!m_is_authenticated)
            did_reach_host(HostLocation::Internet);
        return true;
    }

    // A name that moves from the internet to the local network can take the pages that came from it along, which are
    // then of the same origin as the local device. TLS tells the device apart, but without it, nothing does.
    if (m_is_domain && !m_is_authenticated && was_on_internet(m_host))
        return false;

    switch (m_access) {
    case Access::Allowed:
        return true;
    case Access::Navigation:
        did_reach_host(HostLocation::NavigatedLocalNetwork);
        return true;
    case Access::Refused:
        return m_is_same_site && navigated_local_domains().contains(m_domain);
    }
    VERIFY_NOT_REACHED();
}

curl_socket_t LocalNetworkGuard::open_socket(void* data, curlsocktype, curl_sockaddr* address)
{
    auto& guard = *static_cast<LocalNetworkGuard*>(data);
    if (!guard.may_connect_to(is_local_address(address->addr))) {
        dbgln("RequestServer: Refusing to connect {} to a local address", guard.m_host);
        return CURL_SOCKET_BAD;
    }
    auto type = address->socktype;
#    if defined(SOCK_CLOEXEC)
    type |= SOCK_CLOEXEC;
#    endif
    return socket(address->family, type, address->protocol);
}

// Connections are reused, also ones that another request was allowed to open.
int LocalNetworkGuard::before_request(void* data, char* address, char*, int, int)
{
    auto& guard = *static_cast<LocalNetworkGuard*>(data);
    return guard.may_connect_to(is_local_address(address)) ? CURL_PREREQFUNC_OK : CURL_PREREQFUNC_ABORT;
}

void LocalNetworkGuard::install(CURL* handle)
{
    auto set_option = [&](auto option, auto value) {
        auto result = curl_easy_setopt(handle, option, value);
        VERIFY(result == CURLE_OK);
    };
    set_option(CURLOPT_OPENSOCKETFUNCTION, &open_socket);
    set_option(CURLOPT_OPENSOCKETDATA, this);
    set_option(CURLOPT_PREREQFUNCTION, &before_request);
    set_option(CURLOPT_PREREQDATA, this);
}

#endif

}

using RequestServer::HostLocation;
using RequestServer::LocalNetworkGuard;

static StringView utf8_view(u8 const* bytes, size_t length)
{
    return { reinterpret_cast<char const*>(bytes), length };
}

void* requestserver_local_network_guard_create(u8 const* url, size_t url_length, bool has_isolation_key, u8 const* top_level_site, size_t top_level_site_length, bool is_cross_site_main_frame_navigation, bool caused_by_browser)
{
    auto parsed_url = URL::Parser::basic_parse(utf8_view(url, url_length));
    if (!parsed_url.has_value())
        return nullptr;
    Optional<LocalNetworkGuard::IsolationKey> key;
    if (has_isolation_key) {
        auto site = String::from_utf8(utf8_view(top_level_site, top_level_site_length));
        if (site.is_error())
            return nullptr;
        key = LocalNetworkGuard::IsolationKey { site.release_value(), is_cross_site_main_frame_navigation };
    }
    auto guard = LocalNetworkGuard::create(*parsed_url, key, caused_by_browser ? LocalNetworkGuard::CausedBy::Browser : LocalNetworkGuard::CausedBy::Page);
    return guard ? guard.leak_ref() : nullptr;
}

void requestserver_local_network_guard_install(void* guard, CURL* handle)
{
    static_cast<LocalNetworkGuard*>(guard)->install(handle);
}

void requestserver_local_network_guard_release(void* guard)
{
    static_cast<LocalNetworkGuard*>(guard)->unref();
}

bool requestserver_local_network_guard_remember_host(u8 const* host, size_t host_length, u8 location)
{
    if (location > to_underlying(HostLocation::NavigatedLocalNetwork))
        return false;
    auto string = String::from_utf8(utf8_view(host, host_length));
    if (string.is_error())
        return false;
    return LocalNetworkGuard::remember_host(string.release_value(), static_cast<HostLocation>(location));
}
