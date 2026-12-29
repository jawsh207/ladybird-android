/*
 * Copyright (c) 2026-present, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#pragma once

#include <AK/Error.h>
#include <AK/Vector.h>
#include <LibSandbox/Sandbox.h>
#include <LibSandbox/Seccomp.h>

namespace Sandbox {

// What bionic reads in any process.
[[nodiscard]] ErrorOr<void> add_android_system_paths(Vector<PathRule>& paths);
enum class UsesGPU : u8 {
    No,
    Yes,
};
// What the media and graphics helpers reach the system's services and drivers through: the system's own code and
// settings, Binder, shared memory and, for a helper that uses the GPU, its device files. None of it holds anything of the
// user's.
[[nodiscard]] ErrorOr<void> add_android_device_paths(Vector<PathRule>& paths, UsesGPU);
// Connects to Binder and starts the thread that serves it. Binder belongs to the process that opens it, so the file
// broker can't open it for a helper, which has to before its sandbox. Also tells the system's libraries which version of
// Android the app is made for.
void open_android_binder();
// Finds the system's codecs and connects to their services, which a sandboxed helper couldn't: MediaCodec finds the
// services the first time it creates a codec, by files that the sandbox hides and over the hardware services' Binder,
// which belongs to the process that opens it as well. Also opens Binder.
void prepare_android_media_codecs();
// Reading a graphics buffer loads the system's graphics buffer mapper, which looks for its service by files that the
// sandbox hides, so a helper that reads the buffers that a service hands it reads one before.
void prepare_android_graphics_buffers();

// Restricts the file system of a helper that the system's services and drivers work for to what it reaches them
// through, its own libraries, and the given paths.
[[nodiscard]] ErrorOr<void> restrict_filesystem_to_android_system(UsesGPU, Vector<PathRule> paths = {});
// The system calls of a helper that the system's services work for, over Binder and in memory that they share with it,
// such as the audio, camera and video decoder servers.
SeccompPolicy android_system_service_seccomp_policy();

}
