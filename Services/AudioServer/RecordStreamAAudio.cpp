/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#include <AK/Atomic.h>
#include <AK/HashMap.h>
#include <AK/Mutex.h>
#include <AK/NeverDestroyed.h>
#include <AudioServer/PlatformAudio.h>
#include <LibAudio/RecordStream.h>
#include <LibCore/EventLoop.h>

#include <aaudio/AAudio.h>

namespace Audio {

namespace {

class RecordStreamAAudio;

// The streams that there are. AAudio can tell that a stream lost its device while the stream is being destroyed, so it
// only gets the ID of the stream to tell, and nothing uses the stream itself unless it's still here.
struct StreamRegistry {
    static StreamRegistry& the()
    {
        static NeverDestroyed<StreamRegistry> registry;
        return *registry;
    }

    struct Entry {
        RecordStreamAAudio* stream { nullptr };
        Core::EventLoop* control_loop { nullptr };
    };

    Mutex mutex;
    HashMap<FlatPtr, Entry> entries;
    FlatPtr next_id { 1 };
};

// Android's microphone. AAudio calls back on a thread of its own with each burst of samples, converted to the rate and
// channels asked for. The app must hold the RECORD_AUDIO permission, which it asks the user for before a page captures.
class RecordStreamAAudio final : public RecordStream {
public:
    static ErrorOr<NonnullRefPtr<RecordStreamAAudio>> create(SampleSpecification const& requested, RecordCallback callback)
    {
        auto sample_rate = requested.is_valid() ? requested.sample_rate() : DEFAULT_SAMPLE_RATE;
        auto channel_map = requested.is_valid() && requested.channel_count() == 2 ? ChannelMap::stereo() : ChannelMap::mono();
        auto stream = adopt_ref(*new RecordStreamAAudio(SampleSpecification { sample_rate, channel_map }, move(callback)));
        TRY(stream->open());
        return stream;
    }

    virtual ~RecordStreamAAudio() override
    {
        {
            auto& registry = StreamRegistry::the();
            MutexLocker locker(registry.mutex);
            registry.entries.remove(m_id);
        }
        if (!m_stream)
            return;
        m_is_closing.store(true);
        AAudioStream_requestStop(m_stream);
        aaudio_stream_state_t state = AAUDIO_STREAM_STATE_UNINITIALIZED;
        AAudioStream_waitForStateChange(m_stream, AAUDIO_STREAM_STATE_STOPPING, &state, STOP_TIMEOUT_NS);
        AAudioStream_close(m_stream);
    }

    virtual SampleSpecification const& sample_specification() const override { return m_specification; }

private:
    static constexpr u32 DEFAULT_SAMPLE_RATE = 48000;
    static constexpr i64 STOP_TIMEOUT_NS = 500'000'000;

    RecordStreamAAudio(SampleSpecification specification, RecordCallback callback)
        : m_specification(specification)
        , m_callback(move(callback))
    {
        auto& registry = StreamRegistry::the();
        MutexLocker locker(registry.mutex);
        m_id = registry.next_id++;
        registry.entries.set(m_id, { this, Core::EventLoop::is_running() ? &Core::EventLoop::current() : nullptr });
    }

    ErrorOr<void> open()
    {
        AAudioStreamBuilder* builder = nullptr;
        if (auto result = AAudio_createStreamBuilder(&builder); result != AAUDIO_OK) {
            warnln("Could not create an AAudio stream builder: {}", AAudio_convertResultToText(result));
            return Error::from_errno(EIO);
        }
        AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_INPUT);
        AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
        AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
        AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_FLOAT);
        AAudioStreamBuilder_setSampleRate(builder, static_cast<i32>(m_specification.sample_rate()));
        AAudioStreamBuilder_setChannelCount(builder, m_specification.channel_count());
        // Pages capture mostly for calls, which want the echo of what the speaker plays taken out.
        AAudioStreamBuilder_setInputPreset(builder, AAUDIO_INPUT_PRESET_VOICE_COMMUNICATION);
        AAudioStreamBuilder_setDataCallback(builder, data_callback, this);
        AAudioStreamBuilder_setErrorCallback(builder, error_callback, reinterpret_cast<void*>(m_id));
        auto result = AAudioStreamBuilder_openStream(builder, &m_stream);
        AAudioStreamBuilder_delete(builder);
        if (result != AAUDIO_OK) {
            warnln("Could not open the microphone: {}", AAudio_convertResultToText(result));
            m_stream = nullptr;
            return Error::from_errno(EIO);
        }
        if (auto start = AAudioStream_requestStart(m_stream); start != AAUDIO_OK) {
            warnln("Could not start the microphone: {}", AAudio_convertResultToText(start));
            AAudioStream_close(m_stream);
            m_stream = nullptr;
            return Error::from_errno(EIO);
        }
        return {};
    }

    // When the first frame that the data callback has was captured. The stream says when a recent frame was, and the
    // frames read so far are where the callback's start. Without that, the frames are taken to have just come in.
    MonotonicTime first_frame_captured_at(i32 frame_count) const
    {
        auto now = MonotonicTime::now();
        auto nanoseconds_per_frame = 1'000'000'000.0 / m_specification.sample_rate();
        i64 frame_position = 0;
        i64 frame_captured_at_ns = 0;
        if (AAudioStream_getTimestamp(m_stream, CLOCK_MONOTONIC, &frame_position, &frame_captured_at_ns) != AAUDIO_OK)
            return now - AK::Duration::from_nanoseconds(static_cast<i64>(frame_count * nanoseconds_per_frame));
        auto first_frame = AAudioStream_getFramesRead(m_stream);
        auto first_frame_captured_at_ns = frame_captured_at_ns + static_cast<i64>((first_frame - frame_position) * nanoseconds_per_frame);
        // MonotonicTime counts on CLOCK_MONOTONIC too.
        return now - AK::Duration::from_nanoseconds(now.nanoseconds() - first_frame_captured_at_ns);
    }

    static aaudio_data_callback_result_t data_callback(AAudioStream*, void* user_data, void* audio_data, i32 frame_count)
    {
        auto& self = *static_cast<RecordStreamAAudio*>(user_data);
        if (self.m_is_closing.load())
            return AAUDIO_CALLBACK_RESULT_STOP;
        auto byte_count = static_cast<size_t>(frame_count) * self.m_specification.channel_count() * sizeof(float);
        self.m_callback(ReadonlyBytes { static_cast<u8 const*>(audio_data), byte_count }, self.m_specification, self.first_frame_captured_at(frame_count));
        return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }

    // A disconnected device, such as a headset that was unplugged, ends the stream. The owner opens a new one.
    static void error_callback(AAudioStream*, void* user_data, aaudio_result_t error)
    {
        if (error != AAUDIO_ERROR_DISCONNECTED)
            return;
        auto id = reinterpret_cast<FlatPtr>(user_data);
        auto& registry = StreamRegistry::the();
        MutexLocker locker(registry.mutex);
        if (auto entry = registry.entries.get(id); entry.has_value() && entry->control_loop)
            entry->control_loop->deferred_invoke([id] { report_loss(id); });
    }

    static void report_loss(FlatPtr id)
    {
        Function<void()> on_capture_lost;
        {
            auto& registry = StreamRegistry::the();
            MutexLocker locker(registry.mutex);
            // The owner hears of it once, and can destroy the stream then.
            if (auto entry = registry.entries.get(id); entry.has_value())
                on_capture_lost = move(entry->stream->on_capture_lost);
        }
        if (on_capture_lost)
            on_capture_lost();
    }

    SampleSpecification m_specification;
    RecordCallback m_callback;
    FlatPtr m_id { 0 };
    AAudioStream* m_stream { nullptr };
    Atomic<bool> m_is_closing { false };
};

}

NonnullRefPtr<RecordStream::CreatePromise> create_platform_record_stream(SampleSpecification const& specification, u32, StringView, RecordStream::RecordCallback callback)
{
    auto promise = RecordStream::CreatePromise::construct();
    auto stream = RecordStreamAAudio::create(specification, move(callback));
    if (stream.is_error())
        promise->reject(stream.release_error());
    else
        promise->resolve(stream.release_value());
    return promise;
}

// Android picks the microphone and the speaker itself, such as a headset's once one is plugged in.
void watch_platform_audio_devices(AudioDeviceListCallback on_device_list)
{
    AudioDeviceEnumeration devices;
    devices.inputs.append({ .dom_device_id = "aaudio:input:default", .label = "Microphone", .group_id = "aaudio:default", .sample_rate_hz = 48000, .channel_count = 1, .is_default = true });
    devices.outputs.append({ .dom_device_id = "aaudio:output:default", .label = "Speaker", .group_id = "aaudio:default", .sample_rate_hz = 48000, .channel_count = 2, .is_default = true });
    on_device_list(move(devices));
}

}
