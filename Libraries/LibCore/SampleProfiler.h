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
// Goes to the next way of running to compare, and returns it.
CORE_API int ladybird_test_next_mode();
// Asks for the speed the present way of running wants, for the calling thread.
CORE_API void ladybird_test_apply_speed(bool page_thread);
}
