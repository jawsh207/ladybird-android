/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#include <AK/Atomic.h>
#include <AK/AtomicRefCounted.h>
#include <AK/NonnullRefPtr.h>
#include <Compositor/VSyncScheduler.h>
#include <LibCore/EventLoop.h>
#include <android/choreographer.h>
#include <android/looper.h>
#include <pthread.h>
#include <sched.h>

namespace Compositor {

// Android tells apps when the display refreshes through its Choreographer, which runs on a thread with a looper. Frames
// timed by it reach the display evenly, where a timer drifts against the display and now and then skips a refresh.
class ChoreographerState final : public AtomicRefCounted<ChoreographerState> {
public:
    ChoreographerState(Core::EventLoop& event_loop, Function<void(MonotonicTime)>&& tick_callback)
        : event_loop(event_loop)
        , tick_callback(move(tick_callback))
    {
    }

    Core::EventLoop& event_loop;
    Function<void(MonotonicTime)> tick_callback;
    Atomic<bool> tick_requested { false };
    Atomic<bool> stopping { false };
    Atomic<bool> valid { true };
    // The display's last refresh, or zero while its refreshes aren't followed.
    Atomic<i64> most_recent_tick_time_nanoseconds { 0 };
    // The last refresh that a frame started at.
    Atomic<i64> last_used_tick_time_nanoseconds { 0 };
    Atomic<ALooper*> looper { nullptr };
    Atomic<int> started { 0 }; // 0 while starting, 1 once the Choreographer runs, -1 if there is none.
    // Only the Choreographer thread uses these.
    AChoreographer* choreographer { nullptr };
    bool callback_posted { false };
};

// The Choreographer only tells of a refresh that something asked for before it. A frame that takes longer than one asks
// for its next one after the refresh, and starts it at once only if that refresh is known. So the refreshes that follow
// one that a frame started at are asked for too, for as long as such a frame may take.
static constexpr i64 time_to_follow_refreshes_nanoseconds = 50'000'000;

static void choreographer_frame_callback(int64_t frame_time_nanoseconds, void* data);

static void post_choreographer_frame_callback(ChoreographerState& state)
{
    state.callback_posted = true;
    AChoreographer_postFrameCallback64(state.choreographer, choreographer_frame_callback, &state);
}

static void choreographer_frame_callback(int64_t frame_time_nanoseconds, void* data)
{
    auto& state = *static_cast<ChoreographerState*>(data);
    state.callback_posted = false;
    // The time of the frame itself, as what moves by the time that this thread woke up moves unevenly.
    auto now = MonotonicTime::now();
    auto frame_time = now - AK::Duration::from_nanoseconds(max<i64>(0, now.nanoseconds() - frame_time_nanoseconds));
    state.most_recent_tick_time_nanoseconds.store(frame_time.nanoseconds());
    auto const tick_was_requested = state.tick_requested.exchange(false);
    if (tick_was_requested)
        state.last_used_tick_time_nanoseconds.store(frame_time.nanoseconds());
    if (!state.stopping.load() && frame_time.nanoseconds() - state.last_used_tick_time_nanoseconds.load() < time_to_follow_refreshes_nanoseconds)
        post_choreographer_frame_callback(state);
    else
        state.most_recent_tick_time_nanoseconds.store(0);
    if (!tick_was_requested)
        return;
    state.event_loop.deferred_invoke([state = NonnullRefPtr { state }, frame_time] {
        if (state->valid.load())
            state->tick_callback(frame_time);
    });
}

static void* choreographer_thread(void* data)
{
    auto state = NonnullRefPtr { *static_cast<ChoreographerState*>(data) };
    state->unref();
    auto* looper = ALooper_prepare(0);
    ALooper_acquire(looper);
    state->choreographer = AChoreographer_getInstance();
    state->looper.store(looper);
    state->started.store(state->choreographer ? 1 : -1);
    while (state->choreographer && !state->stopping.load()) {
        if (state->tick_requested.load() && !state->callback_posted)
            post_choreographer_frame_callback(*state);
        ALooper_pollOnce(-1, nullptr, nullptr, nullptr);
    }
    // NB: A posted callback still points at the state, so the looper stops only after it ran.
    while (state->callback_posted)
        ALooper_pollOnce(100, nullptr, nullptr, nullptr);
    ALooper_release(looper);
    return nullptr;
}

class ChoreographerVSyncScheduler final : public VSyncScheduler {
public:
    AK_ALLOC_WITH_KMALLOC;

    // NB: The callback stays with the caller unless the Choreographer runs, for a timer to take it.
    static OwnPtr<ChoreographerVSyncScheduler> try_create(Function<void(MonotonicTime)>& tick_callback)
    {
        auto state = adopt_ref(*new ChoreographerState(Core::EventLoop::current(), move(tick_callback)));
        pthread_t thread;
        state->ref();
        if (pthread_create(&thread, nullptr, choreographer_thread, state.ptr()) != 0) {
            state->unref();
            tick_callback = move(state->tick_callback);
            return {};
        }
        while (state->started.load() == 0)
            sched_yield();
        if (state->started.load() < 0) {
            pthread_join(thread, nullptr);
            dbgln("Compositor: No Choreographer, so frames are timed by a timer");
            tick_callback = move(state->tick_callback);
            return {};
        }
        return adopt_own(*new ChoreographerVSyncScheduler(move(state), thread));
    }

    virtual ~ChoreographerVSyncScheduler() override
    {
        m_state->valid.store(false);
        m_state->stopping.store(true);
        ALooper_wake(m_state->looper.load());
        pthread_join(m_thread, nullptr);
    }

    virtual void schedule(double) override
    {
        if (!m_state->tick_requested.exchange(true))
            ALooper_wake(m_state->looper.load());
    }

    virtual Optional<MonotonicTime> most_recent_tick_time(MonotonicTime now, double) override
    {
        // NB: The refresh rate that the caller knows is the highest the display has, not always the one it runs at, so
        //     the age of the refresh doesn't tell whether another came after it.
        auto tick_time_nanoseconds = m_state->most_recent_tick_time_nanoseconds.load();
        if (tick_time_nanoseconds == 0 || tick_time_nanoseconds > now.nanoseconds())
            return {};
        m_state->last_used_tick_time_nanoseconds.store(tick_time_nanoseconds);
        return now - AK::Duration::from_nanoseconds(now.nanoseconds() - tick_time_nanoseconds);
    }

private:
    ChoreographerVSyncScheduler(NonnullRefPtr<ChoreographerState> state, pthread_t thread)
        : m_state(move(state))
        , m_thread(thread)
    {
    }

    NonnullRefPtr<ChoreographerState> m_state;
    pthread_t m_thread;
};

OwnPtr<VSyncScheduler> create_choreographer_vsync_scheduler(Function<void(MonotonicTime)>& tick_callback)
{
    return ChoreographerVSyncScheduler::try_create(tick_callback);
}

}
