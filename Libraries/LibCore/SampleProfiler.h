/*
 * SPDX-License-Identifier: BSD-2-Clause
 */

#pragma once

#include <LibCore/Export.h>
#include <stddef.h>

// Test builds only.
extern "C" {
CORE_API void ladybird_sample_profiler_start();
CORE_API char const* ladybird_sample_profiler_take(size_t* length);
// How the page runs, to compare: 1 keeps the style and layout of a frame on the page's thread, and 2 keeps that thread
// on the fastest core.
CORE_API int ladybird_test_mode();
// Goes to the next way of running, for the calling thread.
CORE_API void ladybird_test_next_mode();
}
