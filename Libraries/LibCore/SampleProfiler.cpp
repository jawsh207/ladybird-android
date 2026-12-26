/*
 * Test builds only: samples what the calling thread does, whether it runs or waits, for a page to read.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

#include <LibCore/SampleProfiler.h>

#include <dlfcn.h>
#include <errno.h>
#include <link.h>
#include <pthread.h>
#include <sched.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>

namespace {

constexpr size_t max_samples = 30000;
constexpr size_t max_frames = 24;

struct Sample {
    uint64_t time;
    uint32_t core;
    uint32_t megahertz;
    uint64_t thread_time;
    uint64_t process_time;
    uint32_t frame_count;
    uintptr_t frames[max_frames];
};

Sample* s_samples;
size_t volatile s_count;
bool volatile s_recording;

// The first round warms up. The others go through the ways of running forth and back, so that a phone that gets warmer
// slows each of them down alike.
constexpr int s_modes[] = { 0, 0, 1, 2, 3, 3, 2, 1, 0, 0, 1, 2, 3 };
int s_round = -1;
int s_mode;
int s_fastest_core = -1;
int s_core_result = -1;
uintptr_t s_stack_low;
uintptr_t s_stack_high;

struct Module {
    uintptr_t base;
    uintptr_t low;
    uintptr_t high;
    char name[96];
};
Module s_modules[256];
size_t s_module_count;

uintptr_t strip(uintptr_t address)
{
#if defined(__aarch64__)
    // Return addresses in the frames can carry an authentication code.
    register uintptr_t x30 asm("x30") = address;
    asm volatile("hint #7" : "+r"(x30));
    return x30;
#else
    return address;
#endif
}

uint64_t nanoseconds(clockid_t clock)
{
    timespec time {};
    clock_gettime(clock, &time);
    return static_cast<uint64_t>(time.tv_sec) * 1'000'000'000 + static_cast<uint64_t>(time.tv_nsec);
}

// The clock speed of the core the thread is on right now, from instructions that take a cycle each.
unsigned clock_megahertz(uint64_t rounds = 6000)
{
#if defined(__aarch64__)
    uint64_t value = 0x123456789;
    uint64_t left = rounds;
    uint64_t const start = nanoseconds(CLOCK_MONOTONIC);
    asm volatile("1:\n"
                 ".rept 64\n"
                 "ror %0, %0, #7\n"
                 ".endr\n"
                 "subs %1, %1, #1\n"
                 "b.ne 1b\n"
        : "+r"(value), "+r"(left)::"cc");
    uint64_t const taken = nanoseconds(CLOCK_MONOTONIC) - start;
    return static_cast<unsigned>(rounds * 64 * 1000 / (taken ? taken : 1));
#else
    return 0;
#endif
}

uint64_t now()
{
#if defined(__aarch64__)
    uint64_t value;
    asm volatile("mrs %0, cntvct_el0" : "=r"(value));
    return value;
#else
    timespec time;
    clock_gettime(CLOCK_MONOTONIC, &time);
    return static_cast<uint64_t>(time.tv_sec) * 1'000'000'000 + static_cast<uint64_t>(time.tv_nsec);
#endif
}

void take_sample(int, siginfo_t*, void* context)
{
    if (!s_recording || s_count >= max_samples)
        return;
    int saved_errno = errno;
    auto& sample = s_samples[s_count];
    auto const& machine = static_cast<ucontext_t*>(context)->uc_mcontext;
    sample.time = now();
    // Between two samples, these tell whether the thread ran or waited, and whether the process's others ran.
    sample.thread_time = nanoseconds(CLOCK_THREAD_CPUTIME_ID);
    sample.process_time = nanoseconds(CLOCK_PROCESS_CPUTIME_ID);
    size_t count = 0;
#if defined(__aarch64__)
    // The kernel lets programs read which kind of core they run on.
    uint64_t core;
    asm volatile("mrs %0, midr_el1" : "=r"(core));
    sample.core = static_cast<uint32_t>(core);
    sample.megahertz = clock_megahertz(400);
    sample.frames[count++] = machine.pc;
    // The caller, when the function is a leaf without a frame.
    sample.frames[count++] = strip(machine.regs[30]);
    uintptr_t frame = machine.regs[29];
#else
    sample.core = 0;
    sample.megahertz = 0;
    sample.frames[count++] = static_cast<uintptr_t>(machine.gregs[REG_RIP]);
    sample.frames[count++] = 0;
    uintptr_t frame = static_cast<uintptr_t>(machine.gregs[REG_RBP]);
#endif
    while (count < max_frames && frame >= s_stack_low && frame + 16 <= s_stack_high && frame % 8 == 0) {
        auto const* pair = reinterpret_cast<uintptr_t const*>(frame);
        if (pair[1] == 0)
            break;
        sample.frames[count++] = strip(pair[1]);
        if (pair[0] <= frame)
            break;
        frame = pair[0];
    }
    sample.frame_count = static_cast<uint32_t>(count);
    s_count = s_count + 1;
    errno = saved_errno;
}

int add_module(dl_phdr_info* info, size_t, void*)
{
    if (s_module_count == 256)
        return 1;
    auto& module = s_modules[s_module_count];
    module.base = info->dlpi_addr;
    module.low = UINTPTR_MAX;
    module.high = 0;
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        auto const& header = info->dlpi_phdr[i];
        if (header.p_type != PT_LOAD || !(header.p_flags & PF_X))
            continue;
        uintptr_t low = info->dlpi_addr + header.p_vaddr;
        if (low < module.low)
            module.low = low;
        if (low + header.p_memsz > module.high)
            module.high = low + header.p_memsz;
    }
    if (module.high == 0)
        return 0;
    char const* name = info->dlpi_name ? info->dlpi_name : "";
    char const* slash = strrchr(name, '/');
    snprintf(module.name, sizeof(module.name), "%s", slash ? slash + 1 : name);
    ++s_module_count;
    return 0;
}

}

void ladybird_sample_profiler_start()
{
    if (!getenv("LADYBIRD_SAMPLE_PROFILER"))
        return;
    void* memory = mmap(nullptr, sizeof(Sample) * max_samples, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (memory == MAP_FAILED)
        return;
    s_samples = static_cast<Sample*>(memory);

    pthread_attr_t attributes;
    if (pthread_getattr_np(pthread_self(), &attributes) != 0)
        return;
    void* stack = nullptr;
    size_t stack_size = 0;
    pthread_attr_getstack(&attributes, &stack, &stack_size);
    pthread_attr_destroy(&attributes);
    // The stack of the main thread can be reported at its present size, so only its upper end counts.
    s_stack_high = reinterpret_cast<uintptr_t>(stack) + stack_size;
    s_stack_low = reinterpret_cast<uintptr_t>(__builtin_frame_address(0)) - 7 * 1024 * 1024;

    struct sigaction action;
    memset(&action, 0, sizeof(action));
    action.sa_sigaction = take_sample;
    action.sa_flags = SA_SIGINFO | SA_RESTART;
    sigemptyset(&action.sa_mask);
    if (sigaction(SIGPROF, &action, nullptr) < 0)
        return;
    sigset_t set;
    sigemptyset(&set);
    sigaddset(&set, SIGPROF);
    pthread_sigmask(SIG_UNBLOCK, &set, nullptr);

    sigevent event;
    memset(&event, 0, sizeof(event));
    event.sigev_notify = SIGEV_THREAD_ID;
    event.sigev_signo = SIGPROF;
#if defined(__BIONIC__)
    event.sigev_notify_thread_id = gettid();
#else
    event._sigev_un._tid = static_cast<pid_t>(syscall(SYS_gettid));
#endif
    timer_t timer;
    if (timer_create(CLOCK_MONOTONIC, &event, &timer) < 0)
        return;
    itimerspec interval;
    memset(&interval, 0, sizeof(interval));
    interval.it_interval.tv_nsec = 4'000'000;
    interval.it_value.tv_nsec = 4'000'000;
    timer_settime(timer, 0, &interval, nullptr);
}

// The samples since the last call, as text: the modules, then a line of module:offset for each sample, the innermost
// function first. Offsets are those that nm prints.
char const* ladybird_sample_profiler_take(size_t* length)
{
    static char* s_text;
    free(s_text);
    s_text = nullptr;
    *length = 0;
    if (!s_samples)
        return nullptr;
    s_recording = false;
    size_t count = s_count;

    s_module_count = 0;
    dl_iterate_phdr(add_module, nullptr);
    size_t const capacity = 256 * 128 + 4096 + count * (96 + max_frames * 20);
    s_text = static_cast<char*>(malloc(capacity));
    if (!s_text)
        return nullptr;
    size_t used = 0;
    uint64_t frequency = 1'000'000'000;
#if defined(__aarch64__)
    asm volatile("mrs %0, cntfrq_el0" : "=r"(frequency));
#endif
    used += static_cast<size_t>(snprintf(s_text + used, capacity - used, "samples %zu clock %llu now %llx mode %d fastest %d affinity %d\n", count, static_cast<unsigned long long>(frequency), static_cast<unsigned long long>(now()), s_round < 0 ? -1 : s_mode, s_fastest_core, s_core_result));
    for (size_t i = 0; i < s_module_count; ++i)
        used += static_cast<size_t>(snprintf(s_text + used, capacity - used, "m %zu %s\n", i, s_modules[i].name));
    for (size_t i = 0; i < count; ++i) {
        auto const& sample = s_samples[i];
        used += static_cast<size_t>(snprintf(s_text + used, capacity - used, "%llx %x %u %llu %llu", static_cast<unsigned long long>(sample.time), sample.core, sample.megahertz, static_cast<unsigned long long>(sample.thread_time / 1000), static_cast<unsigned long long>(sample.process_time / 1000)));
        for (size_t j = 0; j < sample.frame_count; ++j) {
            uintptr_t const address = sample.frames[j];
            size_t module = 0;
            while (module < s_module_count && (address < s_modules[module].low || address >= s_modules[module].high))
                ++module;
            if (module < s_module_count)
                used += static_cast<size_t>(snprintf(s_text + used, capacity - used, " %zu:%llx", module, static_cast<unsigned long long>(address - s_modules[module].base)));
            else
                used += static_cast<size_t>(snprintf(s_text + used, capacity - used, " ?"));
        }
        used += static_cast<size_t>(snprintf(s_text + used, capacity - used, "\n"));
    }
    s_count = 0;
    // From the first call on.
    s_recording = true;
    *length = used;
    return s_text;
}

int ladybird_test_mode()
{
    return s_mode;
}

void ladybird_test_next_mode()
{
    if (!s_samples)
        return;
    cpu_set_t cores;
    if (s_round < 0) {
        for (int core = 0; core < 16; ++core) {
            CPU_ZERO(&cores);
            CPU_SET(core, &cores);
            if (sched_setaffinity(0, sizeof(cores), &cores) < 0)
                continue;
#if defined(__aarch64__)
            uint64_t kind;
            asm volatile("mrs %0, midr_el1" : "=r"(kind));
            if ((kind >> 4 & 0xfff) == 0xd82)
                s_fastest_core = core;
#endif
        }
    }
    s_round = (s_round + 1) % static_cast<int>(sizeof(s_modes) / sizeof(s_modes[0]));
    s_mode = s_modes[s_round];
    CPU_ZERO(&cores);
    for (int core = 0; core < 16; ++core) {
        if (!(s_mode & 2) || s_fastest_core < 0 || core == s_fastest_core)
            CPU_SET(core, &cores);
    }
    s_core_result = sched_setaffinity(0, sizeof(cores), &cores) == 0 ? 0 : errno;
}
