/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#include <AK/LexicalPath.h>
#include <AK/StringView.h>
#include <LibCore/System.h>
#include <LibSandbox/SandboxAndroid.h>
#include <android/hardware_buffer.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

namespace Sandbox {

ErrorOr<void> add_android_system_paths(Vector<PathRule>& paths)
{
    // Bionic maps the system's properties as it's asked for them, counts the processors, and reads time zones.
    for (auto path : { "/dev/__properties__"sv, "/sys/devices/system/cpu"sv, "/apex/com.android.tzdata/etc"sv, "/system/usr/share/zoneinfo"sv, "/dev/null"sv, "/dev/urandom"sv, "/proc/self"sv }) {
        // Not every version of Android lets apps look at each of them.
        (void)add_path_if_exists(paths, path, PathRule::Access::ReadOnly);
    }
    return {};
}

// The system's libraries behave as the Android version that an app is made for expects, and so does SELinux, by the app's
// domain. The system tells them the version as it starts an app. A helper is started by the app instead, and counts as
// made for the newest version until this. On phones that came with Android 17 or later, that has libcutils share memory
// in a way that SELinux only grants apps made for Android 17, so that MediaCodec could give the codecs nothing to decode.
static void adopt_target_sdk_version_of_app()
{
    // The app sets it for the Hub (HubConnection.cpp).
    auto const* value = getenv("LADYBIRD_TARGET_SDK_VERSION");
    if (!value)
        return;
    auto version = StringView { value, strlen(value) }.to_number<int>();
    if (!version.has_value())
        return;
    // The NDK doesn't declare this, as apps needn't call it.
    auto* library = dlopen("libdl_android.so", RTLD_NOW | RTLD_LOCAL);
    auto set_version = library ? reinterpret_cast<void (*)(int)>(dlsym(library, "android_set_application_target_sdk_version")) : nullptr;
    if (!set_version) {
        warnln("Could not tell the system's libraries the Android version that the app is made for: {}", dlerror());
        return;
    }
    set_version(*version);
}

void open_android_binder()
{
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, [] {
        adopt_target_sdk_version_of_app();
        auto* library = dlopen("libbinder_ndk.so", RTLD_NOW | RTLD_LOCAL);
        if (!library) {
            warnln("Could not load libbinder_ndk.so: {}", dlerror());
            return;
        }
        // The NDK doesn't declare these, as apps needn't call them. Apps get Binder's threads from the system, which
        // doesn't start the helpers, and the system's services answer some calls on them, such as MediaCodec's.
        auto set_max_thread_count = reinterpret_cast<bool (*)(u32)>(dlsym(library, "ABinderProcess_setThreadPoolMaxThreadCount"));
        auto start_thread_pool = reinterpret_cast<void (*)()>(dlsym(library, "ABinderProcess_startThreadPool"));
        if (!start_thread_pool) {
            warnln("libbinder_ndk.so can't start Binder's threads");
            return;
        }
        if (set_max_thread_count)
            set_max_thread_count(1);
        start_thread_pool();
    });
}

void prepare_android_media_codecs()
{
    open_android_binder();
    static pthread_once_t once = PTHREAD_ONCE_INIT;
    pthread_once(&once, [] {
        auto* library = dlopen("libmediandk.so", RTLD_NOW | RTLD_LOCAL);
        if (!library) {
            warnln("Could not load libmediandk.so: {}", dlerror());
            return;
        }
        auto create_decoder = reinterpret_cast<void* (*)(char const*)>(dlsym(library, "AMediaCodec_createDecoderByType"));
        auto delete_codec = reinterpret_cast<int (*)(void*)>(dlsym(library, "AMediaCodec_delete"));
        if (!create_decoder || !delete_codec)
            return;
        // The first codec lists all of the system's codecs and connects to each service that has some. Every device
        // can decode H.264.
        if (auto* codec = create_decoder("video/avc"))
            delete_codec(codec);
        else
            warnln("Could not create a decoder to find the system's codecs");
    });
}

ErrorOr<void> add_android_device_paths(Vector<PathRule>& paths, UsesGPU uses_gpu)
{
    TRY(add_android_system_paths(paths));

    // The system's partitions: its libraries and the drivers' libraries, which load as they're needed, the fonts, and the
    // drivers' settings. The user's things are all in /data, of which only the fonts that the system updates are here.
    for (auto path : { "/system"sv, "/system_ext"sv, "/product"sv, "/vendor"sv, "/odm"sv, "/apex"sv, "/linkerconfig"sv, "/data/fonts"sv })
        (void)add_path_if_exists(paths, path, PathRule::Access::ReadAndExecute);

    // What drivers read of the hardware, and the boot's ID, after which Android names its shared memory device.
    for (auto path : { "/sys"sv, "/proc/meminfo"sv, "/proc/cpuinfo"sv, "/proc/stat"sv, "/proc/sys/kernel/random/boot_id"sv })
        (void)add_path_if_exists(paths, path, PathRule::Access::ReadOnly);

    // Binder, shared memory and graphics buffers, and what the emulator's graphics buffers are reached through.
    for (auto path : { "/dev/binder"sv, "/dev/hwbinder"sv, "/dev/vndbinder"sv, "/dev/ion"sv, "/dev/dma_heap"sv, "/dev/sw_sync"sv,
             "/dev/goldfish_pipe"sv, "/dev/goldfish_pipe_dprctd"sv, "/dev/goldfish_address_space"sv, "/dev/goldfish_sync"sv, "/dev/qemu_pipe"sv })
        (void)add_path_if_exists(paths, path, PathRule::Access::ReadWrite);
    // The GPUs of the phones that Android runs on: Adreno, Mali and PowerVR, and those with DRM drivers. Their drivers are
    // large and take what they're given straight to the kernel, so only the helper that draws gets to them.
    if (uses_gpu == UsesGPU::Yes) {
        for (auto path : { "/dev/kgsl-3d0"sv, "/dev/mali0"sv, "/dev/mali"sv, "/dev/pvr_sync"sv, "/dev/dri"sv })
            (void)add_path_if_exists(paths, path, PathRule::Access::ReadWrite);
    }
    // Android names its shared memory device after the boot, as /dev/ashmem<ID>, and apps may not list /dev.
    (void)add_path_if_exists(paths, "/dev/ashmem"sv, PathRule::Access::ReadWrite);
    if (int fd = open("/proc/sys/kernel/random/boot_id", O_RDONLY | O_CLOEXEC); fd >= 0) {
        char buffer[64];
        auto count = read(fd, buffer, sizeof(buffer));
        close(fd);
        if (count > 0) {
            auto id = StringView { buffer, static_cast<size_t>(count) }.trim_whitespace();
            // NB: SELinux lets apps open the device, but not look at it, so it can't be checked for.
            if (!id.is_empty())
                TRY(paths.try_append({ ByteString::formatted("/dev/ashmem{}", id), PathRule::Access::ReadWrite, false }));
        }
    }
    return {};
}

void prepare_android_graphics_buffers()
{
    AHardwareBuffer_Desc description {};
    description.width = 16;
    description.height = 16;
    description.layers = 1;
    description.format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
    description.usage = AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN;
    AHardwareBuffer* buffer = nullptr;
    if (AHardwareBuffer_allocate(&description, &buffer) != 0) {
        warnln("Could not read a graphics buffer before the sandbox");
        return;
    }
    void* address = nullptr;
    if (AHardwareBuffer_lock(buffer, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, -1, nullptr, &address) == 0)
        AHardwareBuffer_unlock(buffer, nullptr);
    AHardwareBuffer_release(buffer);
}

ErrorOr<void> restrict_filesystem_to_android_system(UsesGPU uses_gpu, Vector<PathRule> paths)
{
    auto executable_path = TRY(Core::System::current_executable_path());
    TRY(add_android_device_paths(paths, uses_gpu));
    TRY(add_path_if_exists(paths, LexicalPath::dirname(executable_path), PathRule::Access::ReadAndExecute));
    TRY(add_loaded_library_directories(paths));
    return restrict_filesystem(paths.span());
}

SeccompPolicy android_system_service_seccomp_policy()
{
    SeccompPolicy policy;
    policy.allow_android_device_operations();
    policy.allow_readonly_file_opens();
    policy.allow_filesystem_metadata_queries();
    policy.allow_file_descriptor_operations();
    policy.allow_ipc();
    policy.allow_socket_pairs();
    // The services share their buffers through Android's shared memory device and graphics buffers, which open for
    // writing. The broker lets only the devices be written; Binder's threads try to set their scheduling in /proc and
    // carry on.
    policy.allow_filesystem_writes();
    policy.allow_common_runtime();
    // The system loads the libraries of the services' devices and codecs as they're asked for.
    policy.allow_executable_memory_mappings();
    return policy;
}

}
