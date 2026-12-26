/*
 * Test builds only: samples where the calling thread spends its CPU time, for a page to read.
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
#include <sys/wait.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>

namespace {

constexpr size_t max_samples = 12000;
constexpr size_t max_frames = 14;

struct Sample {
    uint64_t time;
    uint32_t core;
    uint32_t frame_count;
    uintptr_t frames[max_frames];
};

Sample* s_samples;
size_t volatile s_count;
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

// The ways of running that the test page compares, one after the other.
enum : int {
    ApplyHere = 1,
    AskForSpeed = 2,
    FastestCore = 4,
};
constexpr int s_modes[] = { 0, ApplyHere, AskForSpeed, FastestCore, ApplyHere | AskForSpeed, ApplyHere | FastestCore };
int s_mode_index = -1;
int s_fastest_core = -1;
int s_probe = -1;
int s_speed_result[2] = { -1, -1 };
int s_core_result = -1;
cpu_set_t s_all_cores;
uint32_t s_core_kinds[16];
uint64_t s_wall_start;
uint64_t s_cpu_start;
uint64_t s_process_start;

// The code of the system's allocator, which there are no names for.
struct CodeRange {
    uintptr_t offset;
    size_t size;
};
constexpr CodeRange s_code_ranges[] = { { 0x5d600, 0x600 }, { 0x60800, 0x2800 }, { 0x65c00, 0x400 }, { 0x95500, 0x800 }, { 0xac300, 0x300 } };
constexpr size_t s_code_size = 0x600 + 0x2800 + 0x400 + 0x800 + 0x300;
unsigned char s_code[s_code_size];
bool s_has_code;
bool s_printed_code;

uint64_t nanoseconds(clockid_t clock)
{
    timespec time {};
    clock_gettime(clock, &time);
    return static_cast<uint64_t>(time.tv_sec) * 1'000'000'000 + static_cast<uint64_t>(time.tv_nsec);
}

// The clock speed of the core the thread is on right now, from instructions that take a cycle each.
unsigned clock_megahertz()
{
#if defined(__aarch64__)
    uint64_t value = 0x123456789;
    uint64_t rounds = 6000;
    uint64_t const start = nanoseconds(CLOCK_MONOTONIC);
    asm volatile("1:\n"
                 ".rept 64\n"
                 "ror %0, %0, #7\n"
                 ".endr\n"
                 "subs %1, %1, #1\n"
                 "b.ne 1b\n"
        : "+r"(value), "+r"(rounds)::"cc");
    uint64_t const taken = nanoseconds(CLOCK_MONOTONIC) - start;
    return static_cast<unsigned>(6000ull * 64 * 1000 / (taken ? taken : 1));
#else
    return 0;
#endif
}

uint32_t core_kind()
{
#if defined(__aarch64__)
    uint64_t core;
    asm volatile("mrs %0, midr_el1" : "=r"(core));
    return static_cast<uint32_t>(core);
#else
    return 0;
#endif
}

int ask_for_speed(bool fast)
{
#if defined(__NR_sched_setattr)
    struct {
        uint32_t size;
        uint32_t policy;
        uint64_t flags;
        int32_t nice;
        uint32_t priority;
        uint64_t runtime;
        uint64_t deadline;
        uint64_t period;
        uint32_t util_min;
        uint32_t util_max;
    } attributes {};
    attributes.size = sizeof(attributes);
    attributes.flags = 0x08 | 0x10 | 0x20; // Keep the policy and its parameters, and set the least speed.
    attributes.util_min = fast ? 1024 : 0;
    return syscall(__NR_sched_setattr, 0, &attributes, 0) == 0 ? 0 : errno;
#else
    (void)fast;
    return ENOSYS;
#endif
}

int find_libc(dl_phdr_info* info, size_t, void* base)
{
    char const* name = info->dlpi_name ? info->dlpi_name : "";
    size_t const length = strlen(name);
    if (length < 8 || strcmp(name + length - 8, "/libc.so") != 0)
        return 0;
    *static_cast<uintptr_t*>(base) = info->dlpi_addr;
    return 1;
}

void find_fastest_core()
{
    CPU_ZERO(&s_all_cores);
    for (int core = 0; core < 16; ++core)
        CPU_SET(core, &s_all_cores);
    for (int core = 0; core < 16; ++core) {
        cpu_set_t one;
        CPU_ZERO(&one);
        CPU_SET(core, &one);
        if (sched_setaffinity(0, sizeof(one), &one) < 0)
            continue;
        s_core_kinds[core] = core_kind();
        if ((s_core_kinds[core] >> 4 & 0xfff) == 0xd82)
            s_fastest_core = core;
    }
    sched_setaffinity(0, sizeof(s_all_cores), &s_all_cores);
}

// Before the sandbox.
void prepare_comparison()
{
    // The filter of the system ends a program that makes a system call it doesn't know, so another process tries.
    pid_t const child = fork();
    if (child == 0) {
        signal(SIGSYS, SIG_DFL);
        _exit(ask_for_speed(true));
    }
    if (child > 0) {
        int status = 0;
        while (waitpid(child, &status, 0) < 0 && errno == EINTR) { }
        s_probe = WIFEXITED(status) ? WEXITSTATUS(status) : 1000 + WTERMSIG(status);
    }

    uintptr_t base = 0;
    dl_iterate_phdr(find_libc, &base);
    int ends[2];
    if (base && pipe(ends) == 0) {
        // A pipe refuses memory that can't be read, rather than ending the program.
        s_has_code = true;
        size_t used = 0;
        for (auto const& range : s_code_ranges) {
            for (size_t i = 0; i < range.size && s_has_code; i += 256) {
                if (write(ends[1], reinterpret_cast<void const*>(base + range.offset + i), 256) != 256 || read(ends[0], s_code + used, 256) != 256)
                    s_has_code = false;
                used += 256;
            }
        }
        close(ends[0]);
        close(ends[1]);
    }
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
    if (s_count >= max_samples)
        return;
    int saved_errno = errno;
    auto& sample = s_samples[s_count];
    auto const& machine = static_cast<ucontext_t*>(context)->uc_mcontext;
    sample.time = now();
    size_t count = 0;
#if defined(__aarch64__)
    // The kernel lets programs read which kind of core they run on.
    uint64_t core;
    asm volatile("mrs %0, midr_el1" : "=r"(core));
    sample.core = static_cast<uint32_t>(core);
    sample.frames[count++] = machine.pc;
    // The caller, when the function is a leaf without a frame.
    sample.frames[count++] = strip(machine.regs[30]);
    uintptr_t frame = machine.regs[29];
#else
    sample.core = 0;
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
    prepare_comparison();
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
    if (timer_create(CLOCK_THREAD_CPUTIME_ID, &event, &timer) < 0)
        return;
    itimerspec interval;
    memset(&interval, 0, sizeof(interval));
    interval.it_interval.tv_nsec = 1'000'000;
    interval.it_value.tv_nsec = 1'000'000;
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
    size_t count = s_count;
    if (!s_samples)
        return nullptr;

    s_module_count = 0;
    dl_iterate_phdr(add_module, nullptr);
    size_t const capacity = 256 * 128 + 4096 + 2 * s_code_size + count * (32 + max_frames * 16);
    s_text = static_cast<char*>(malloc(capacity));
    if (!s_text)
        return nullptr;
    size_t used = 0;
    uint64_t frequency = 1'000'000'000;
#if defined(__aarch64__)
    asm volatile("mrs %0, cntfrq_el0" : "=r"(frequency));
#endif
    used += static_cast<size_t>(snprintf(s_text + used, capacity - used, "samples %zu clock %llu\n", count, static_cast<unsigned long long>(frequency)));
    int const mode = s_mode_index < 0 ? -1 : s_modes[s_mode_index];
    used += static_cast<size_t>(snprintf(s_text + used, capacity - used, "mode %d wall %.1f page %.1f process %.1f core %x MHz %u fastest %d probe %d speed %d %d affinity %d kinds",
        mode, static_cast<double>(nanoseconds(CLOCK_MONOTONIC) - s_wall_start) / 1e6, static_cast<double>(nanoseconds(CLOCK_THREAD_CPUTIME_ID) - s_cpu_start) / 1e6,
        static_cast<double>(nanoseconds(CLOCK_PROCESS_CPUTIME_ID) - s_process_start) / 1e6, core_kind(), clock_megahertz(), s_fastest_core, s_probe, s_speed_result[0], s_speed_result[1], s_core_result));
    for (auto kind : s_core_kinds)
        used += static_cast<size_t>(snprintf(s_text + used, capacity - used, " %x", kind));
    used += static_cast<size_t>(snprintf(s_text + used, capacity - used, "\n"));
    if (s_has_code && !s_printed_code && mode >= 0) {
        s_printed_code = true;
        size_t at = 0;
        for (auto const& range : s_code_ranges) {
            used += static_cast<size_t>(snprintf(s_text + used, capacity - used, "code %zx ", static_cast<size_t>(range.offset)));
            for (size_t i = 0; i < range.size; ++i)
                used += static_cast<size_t>(snprintf(s_text + used, capacity - used, "%02x", s_code[at++]));
            used += static_cast<size_t>(snprintf(s_text + used, capacity - used, "\n"));
        }
    }
    for (size_t i = 0; i < s_module_count; ++i)
        used += static_cast<size_t>(snprintf(s_text + used, capacity - used, "m %zu %s\n", i, s_modules[i].name));
    for (size_t i = 0; i < count; ++i) {
        auto const& sample = s_samples[i];
        used += static_cast<size_t>(snprintf(s_text + used, capacity - used, "%llx %x", static_cast<unsigned long long>(sample.time), sample.core));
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
    *length = used;
    return s_text;
}

int ladybird_test_next_mode()
{
    if (!s_samples)
        return 0;
    if (s_mode_index < 0)
        find_fastest_core();
    s_mode_index = (s_mode_index + 1) % static_cast<int>(sizeof(s_modes) / sizeof(s_modes[0]));
    s_wall_start = nanoseconds(CLOCK_MONOTONIC);
    s_cpu_start = nanoseconds(CLOCK_THREAD_CPUTIME_ID);
    s_process_start = nanoseconds(CLOCK_PROCESS_CPUTIME_ID);
    return s_modes[s_mode_index];
}

void ladybird_test_apply_speed(bool page_thread)
{
    if (!s_samples || s_mode_index < 0)
        return;
    int const mode = s_modes[s_mode_index];
    // The filter of the system would end the page.
    if (s_probe < 1000)
        s_speed_result[page_thread ? 0 : 1] = ask_for_speed(mode & AskForSpeed);
    if (!page_thread || s_fastest_core < 0)
        return;
    cpu_set_t cores = s_all_cores;
    if (mode & FastestCore) {
        CPU_ZERO(&cores);
        CPU_SET(s_fastest_core, &cores);
    }
    s_core_result = sched_setaffinity(0, sizeof(cores), &cores) == 0 ? 0 : errno;
}
