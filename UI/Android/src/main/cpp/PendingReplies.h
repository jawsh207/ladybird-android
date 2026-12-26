/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#pragma once

#include <AK/Function.h>
#include <AK/HashMap.h>
#include <AK/Noncopyable.h>
#include <LibIPC/Reply.h>

namespace Ladybird {

// The replies that the UI owes the Hub while Kotlin finds the answers, by the IDs that Kotlin knows the requests by. An
// answer to a request that the Hub has cancelled meanwhile goes nowhere.
template<typename... Values>
class PendingReplies {
    AK_MAKE_NONCOPYABLE(PendingReplies);
    AK_MAKE_NONMOVABLE(PendingReplies);

public:
    PendingReplies() = default;

    // Calls on_cancelled with the request's ID if the Hub no longer waits for its answer.
    u64 add(IPC::Reply<Values...> reply, Function<void(u64)> on_cancelled = {})
    {
        auto id = m_next_id++;
        reply.on_cancelled([this, id, on_cancelled = move(on_cancelled)] {
            auto reply = m_replies.take(id);
            if (reply.has_value() && on_cancelled)
                on_cancelled(id);
        });
        m_replies.set(id, move(reply));
        return id;
    }

    void answer(u64 id, Values const&... values)
    {
        if (auto reply = m_replies.take(id); reply.has_value())
            (*reply)(values...);
    }

    bool contains(u64 id) const { return m_replies.contains(id); }

private:
    HashMap<u64, IPC::Reply<Values...>> m_replies;
    u64 m_next_id { 1 };
};

}
