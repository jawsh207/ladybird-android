/*
 * Copyright (c) 2026, the Ladybird for Android contributors.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#include <AK/AtomicRefCounted.h>
#include <AK/ConditionVariable.h>
#include <AK/Function.h>
#include <AK/Mutex.h>
#include <AK/Queue.h>
#include <AK/Vector.h>
#include <AudioServer/PlatformAudio.h>
#include <LibCore/EventLoop.h>
#include <LibCore/ThreadedPromise.h>
#include <LibThreading/Thread.h>

#include <aaudio/AAudio.h>
#include <unistd.h>

namespace Audio {

// AAudio converts from these to what the device plays.
static constexpr i32 SAMPLE_RATE = 48000;
static constexpr i32 CHANNEL_COUNT = 2;
static constexpr i32 PERIOD_FRAMES = SAMPLE_RATE / 100;

// A device may take what it plays in large blocks, such as 120 ms at once, which is more than the clients keep ready. So
// the room that a block leaves is filled over some time, for the clients to follow, but faster than the device plays.
static constexpr i64 SHORTEST_REQUEST_INTERVAL_NS = 7'500'000;
static_assert(SHORTEST_REQUEST_INTERVAL_NS < static_cast<i64>(PERIOD_FRAMES) * 1'000'000'000 / SAMPLE_RATE);

static constexpr i64 WRITE_TIMEOUT_NS = 1'000'000'000;
static constexpr i64 LONGEST_DRAIN_NS = 900'000'000;
static constexpr i64 LOST_STREAM_REOPEN_DELAY_NS = 100'000'000;
static constexpr i64 REOPEN_INTERVAL_NS = 1'000'000'000;

// The AAudio stream belongs to a thread that blocks on writing to it, and is only open while playing, as an app may only
// have a limited number of them.
class PlaybackStreamAAudio final : public PlaybackStream {
public:
    static NonnullRefPtr<CreatePromise> create(OutputState initial_output_state, u32 target_latency_ms, AudioDataRequestCallback data_request_callback)
    {
        auto promise = CreatePromise::construct();
        auto state = make_ref_counted<State>(target_latency_ms, move(data_request_callback));
        auto playback_stream = adopt_ref(*new PlaybackStreamAAudio(state));
        auto& control_loop = Core::EventLoop::current();

        auto thread = MUST(Threading::Thread::try_create("Audio Output"sv, [state = move(state), playback_stream = RefPtr<PlaybackStreamAAudio>(move(playback_stream)), promise, &control_loop, initial_output_state]() mutable -> intptr_t {
            auto open_result = state->open();
            if (open_result.is_error()) {
                control_loop.deferred_invoke([promise = move(promise), playback_stream = move(playback_stream), error = open_result.release_error()]() mutable {
                    promise->reject(move(error));
                });
                return 1;
            }
            control_loop.deferred_invoke([promise = move(promise), playback_stream = move(playback_stream)]() mutable {
                promise->resolve(playback_stream.release_nonnull());
            });
            state->run(initial_output_state);
            return 0;
        }));
        thread->start();
        thread->detach();
        return promise;
    }

    virtual ~PlaybackStreamAAudio() override { m_state->exit(); }

    virtual SampleSpecification sample_specification() const override { return { SAMPLE_RATE, ChannelMap::stereo() }; }
    virtual StringView name() const override { return "AAudio"sv; }

    virtual NonnullRefPtr<Core::ThreadedPromise<void>> resume() override { return m_state->enqueue(Command::Type::Resume); }
    virtual NonnullRefPtr<Core::ThreadedPromise<void>> drain_buffer_and_suspend() override { return m_state->enqueue(Command::Type::DrainAndSuspend); }
    virtual NonnullRefPtr<Core::ThreadedPromise<void>> discard_buffer_and_suspend() override { return m_state->enqueue(Command::Type::DiscardAndSuspend); }
    virtual NonnullRefPtr<Core::ThreadedPromise<void>> set_volume(double volume) override { return m_state->enqueue(Command::Type::SetVolume, volume); }

    // Data is requested for every period while playing, whether or not there was any for the last one.
    virtual void notify_data_available() override { }
    // NB: The stream itself opens the output again when Android moves it to another device.
    virtual void set_on_output_lost(Function<void()>) override { }

private:
    struct Command {
        enum class Type : u8 {
            Resume,
            DrainAndSuspend,
            DiscardAndSuspend,
            SetVolume,
        };
        Type type;
        double volume { 1 };
        NonnullRefPtr<Core::ThreadedPromise<void>> promise;
    };

    class State final : public AtomicRefCounted<State> {
    public:
        State(u32 target_latency_ms, AudioDataRequestCallback data_request_callback)
            : m_data_request_callback(move(data_request_callback))
            , m_target_latency_frames(static_cast<i32>(min<u64>(static_cast<u64>(target_latency_ms) * SAMPLE_RATE / 1000, SAMPLE_RATE)))
        {
            m_buffer.resize(PERIOD_FRAMES * CHANNEL_COUNT);
        }

        ~State() { close(); }

        NonnullRefPtr<Core::ThreadedPromise<void>> enqueue(Command::Type type, double volume = 1)
        {
            auto promise = Core::ThreadedPromise<void>::create();
            MutexLocker locker(m_mutex);
            m_commands.enqueue({ type, volume, promise });
            m_wake_condition.signal();
            return promise;
        }

        void exit()
        {
            MutexLocker locker(m_mutex);
            m_exit = true;
            m_wake_condition.signal();
        }

        ErrorOr<void> open()
        {
            AAudioStreamBuilder* builder = nullptr;
            if (auto result = AAudio_createStreamBuilder(&builder); result != AAUDIO_OK) {
                warnln("Could not create an AAudio stream builder: {}", AAudio_convertResultToText(result));
                return Error::from_string_literal("Could not create an AAudio stream builder");
            }
            AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
            AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
            AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_NONE);
            AAudioStreamBuilder_setUsage(builder, AAUDIO_USAGE_MEDIA);
            AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
            AAudioStreamBuilder_setSampleRate(builder, SAMPLE_RATE);
            AAudioStreamBuilder_setChannelCount(builder, CHANNEL_COUNT);
            auto result = AAudioStreamBuilder_openStream(builder, &m_stream);
            AAudioStreamBuilder_delete(builder);
            if (result != AAUDIO_OK) {
                m_stream = nullptr;
                warnln("Could not open an AAudio stream: {}", AAudio_convertResultToText(result));
                return Error::from_string_literal("Could not open an AAudio stream");
            }
            AAudioStream_setBufferSizeInFrames(m_stream, max(m_target_latency_frames, AAudioStream_getFramesPerBurst(m_stream) * 2));
            if (result = AAudioStream_requestStart(m_stream); result != AAUDIO_OK) {
                warnln("Could not start an AAudio stream: {}", AAudio_convertResultToText(result));
                close();
                return Error::from_string_literal("Could not start an AAudio stream");
            }
            return {};
        }

        void run(OutputState initial_output_state)
        {
            auto playing = initial_output_state == OutputState::Playing;
            if (!playing)
                close();

            while (true) {
                Optional<Command> command;
                {
                    MutexLocker locker(m_mutex);
                    while (!playing && m_commands.is_empty() && !m_exit)
                        m_wake_condition.wait();
                    if (m_exit)
                        break;
                    if (!m_commands.is_empty())
                        command = m_commands.dequeue();
                }

                if (!command.has_value()) {
                    play_period();
                    continue;
                }

                switch (command->type) {
                case Command::Type::Resume:
                    playing = true;
                    m_reopen_at_ns = 0;
                    break;
                case Command::Type::DrainAndSuspend:
                    if (playing)
                        sleep_for_nanoseconds(min(time_until_next_write_plays().to_nanoseconds(), LONGEST_DRAIN_NS));
                    playing = false;
                    close();
                    break;
                case Command::Type::DiscardAndSuspend:
                    playing = false;
                    close();
                    break;
                case Command::Type::SetVolume:
                    m_volume = static_cast<float>(command->volume);
                    break;
                }
                command->promise->resolve();
            }
            close();
        }

    private:
        static void sleep_for_nanoseconds(i64 nanoseconds)
        {
            if (nanoseconds > 0)
                usleep(static_cast<useconds_t>(nanoseconds / 1000));
        }

        void close()
        {
            if (m_stream)
                AAudioStream_close(m_stream);
            m_stream = nullptr;
        }

        // The stream is lost when the output changes, such as to headphones, and a new one plays to the new output.
        void lose_stream(StringView reason)
        {
            warnln("Lost the AAudio stream: {}", reason);
            close();
            m_reopen_at_ns = MonotonicTime::now().nanoseconds() + LOST_STREAM_REOPEN_DELAY_NS;
        }

        AK::Duration time_until_next_write_plays() const
        {
            if (!m_stream)
                return {};
            auto frames_written = AAudioStream_getFramesWritten(m_stream);
            i64 frame_position = 0;
            i64 frame_played_at_ns = 0;
            if (AAudioStream_getTimestamp(m_stream, CLOCK_MONOTONIC, &frame_position, &frame_played_at_ns) == AAUDIO_OK) {
                auto next_write_plays_at_ns = frame_played_at_ns + (frames_written - frame_position) * 1'000'000'000 / SAMPLE_RATE;
                return AK::Duration::from_nanoseconds(max<i64>(0, next_write_plays_at_ns - MonotonicTime::now().nanoseconds()));
            }
            // There's no timestamp until some of the stream has played.
            auto frames_queued = max<i64>(0, frames_written - AAudioStream_getFramesRead(m_stream));
            return AK::Duration::from_time_units(frames_queued, 1, SAMPLE_RATE);
        }

        void play_period()
        {
            if (!m_stream && MonotonicTime::now().nanoseconds() >= m_reopen_at_ns) {
                if (open().is_error())
                    m_reopen_at_ns = MonotonicTime::now().nanoseconds() + REOPEN_INTERVAL_NS;
            }

            sleep_for_nanoseconds(m_last_request_at_ns + SHORTEST_REQUEST_INTERVAL_NS - MonotonicTime::now().nanoseconds());
            m_last_request_at_ns = MonotonicTime::now().nanoseconds();

            auto data = m_data_request_callback(m_buffer.span(), MonotonicTime::now() + time_until_next_write_plays());
            auto sample_count = min(data.size(), m_buffer.size());
            for (size_t i = 0; i < sample_count; ++i)
                m_buffer[i] = data[i] * m_volume;
            for (size_t i = sample_count; i < m_buffer.size(); ++i)
                m_buffer[i] = 0;

            if (!m_stream) {
                // Play into nothing until there's an output, so that the clients' clocks keep running.
                sleep_for_nanoseconds(static_cast<i64>(PERIOD_FRAMES) * 1'000'000'000 / SAMPLE_RATE);
                return;
            }

            i32 frames_written = 0;
            while (frames_written < PERIOD_FRAMES) {
                auto result = AAudioStream_write(m_stream, m_buffer.data() + (frames_written * CHANNEL_COUNT), PERIOD_FRAMES - frames_written, WRITE_TIMEOUT_NS);
                if (result < 0) {
                    auto const* text = AAudio_convertResultToText(result);
                    lose_stream({ text, strlen(text) });
                    return;
                }
                if (result == 0) {
                    lose_stream("It stopped playing"sv);
                    return;
                }
                frames_written += result;
            }
        }

        AudioDataRequestCallback m_data_request_callback;
        i32 m_target_latency_frames { 0 };

        // These are only used on the output thread.
        AAudioStream* m_stream { nullptr };
        Vector<float> m_buffer;
        float m_volume { 1 };
        i64 m_reopen_at_ns { 0 };
        i64 m_last_request_at_ns { 0 };

        Mutex m_mutex;
        ConditionVariable m_wake_condition { m_mutex };
        Queue<Command> m_commands;
        bool m_exit { false };
    };

    explicit PlaybackStreamAAudio(NonnullRefPtr<State> state)
        : m_state(move(state))
    {
    }

    NonnullRefPtr<State> m_state;
};

NonnullRefPtr<PlaybackStream::CreatePromise> create_platform_playback_stream(OutputState initial_output_state, u32 target_latency_ms, PlaybackStream::AudioDataRequestCallback data_request_callback)
{
    return PlaybackStreamAAudio::create(initial_output_state, target_latency_ms, move(data_request_callback));
}

}
