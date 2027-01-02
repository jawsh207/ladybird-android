/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

// The launcher of an isolated process (IsolatedHelperService.kt): it starts one helper for the Hub, as a child that
// keeps the isolated process's user, and tells the Hub when it ends. It links nothing of Ladybird, as the isolated
// process only has to start the helper.

#include <algorithm>
#include <android/api-level.h>
#include <android/log.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <poll.h>
#include <pthread.h>
#include <sched.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <string>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <unistd.h>
#include <vector>

namespace {

// Mirrored from Libraries/LibWebView/IsolatedProcessesAndroid.cpp.
enum MessageType : uint32_t {
    Spawn = 1,
    Signal = 2,
    Spawned = 3,
    Exited = 4,
    Background = 5,
    ShowsPage = 6,
};

struct [[gnu::packed]] MessageHeader {
    uint32_t type;
    uint32_t length;
};

constexpr size_t maximum_descriptors = 64;
constexpr uint32_t maximum_payload = 4 * 1024 * 1024;
// Received descriptors are moved above the numbers that the helper gets them as, so none is overwritten.
constexpr int descriptor_base = 1000;

#define LOG(...) __android_log_print(ANDROID_LOG_WARN, "LadybirdIsolated", __VA_ARGS__)

int s_fd = -1;
pthread_mutex_t s_write_lock = PTHREAD_MUTEX_INITIALIZER;
pid_t s_child = 0;

// The cores that are much faster than the others, or none when the phone has none, or none that are known.
cpu_set_t s_fastest_cores;
cpu_set_t s_all_cores;
// How often it looked for them since a page was shown.
int s_looks_at_cores = 0;

#if defined(__aarch64__)
// Whether a kind of core is one of ARM's Cortex-X, from the register that says what a core is.
bool is_fastest_kind_of_core(uint64_t kind)
{
    constexpr uint64_t arm = 0x41;
    if ((kind >> 24 & 0xff) != arm)
        return false;
    switch (kind >> 4 & 0xfff) {
    case 0xd44: // X1
    case 0xd4c: // X1C
    case 0xd48: // X2
    case 0xd4e: // X3
    case 0xd82: // X4
    case 0xd85: // X925
        return true;
    default:
        return false;
    }
}
#endif

// Moves the calling thread to each core to see what it is, as Android may not let the process read the list of them.
void find_fastest_cores()
{
    CPU_ZERO(&s_fastest_cores);
    CPU_ZERO(&s_all_cores);
    int cores_seen = 0;
#if defined(__aarch64__)
    for (int core = 0; core < 32; ++core) {
        CPU_SET(core, &s_all_cores);
        cpu_set_t one;
        CPU_ZERO(&one);
        CPU_SET(core, &one);
        if (sched_setaffinity(0, sizeof(one), &one) < 0)
            continue;
        ++cores_seen;
        uint64_t kind;
        asm volatile("mrs %0, midr_el1" : "=r"(kind));
        if (is_fastest_kind_of_core(kind))
            CPU_SET(core, &s_fastest_cores);
    }
    sched_setaffinity(0, sizeof(s_all_cores), &s_all_cores);
#endif
    // Where all cores are that fast, there is nothing to choose.
    if (CPU_COUNT(&s_fastest_cores) == cores_seen)
        CPU_ZERO(&s_fastest_cores);
    ++s_looks_at_cores;
}

// Whether looking for the fastest cores again could find any. Android keeps a process off them until it counts as part of
// the app on screen, which takes a moment, and may not tell how many cores there are. So this only gives up after a while.
bool may_find_fastest_cores()
{
    constexpr int maximum_looks = 20;
    return CPU_COUNT(&s_fastest_cores) == 0 && s_looks_at_cores < maximum_looks;
}

// Keeps the thread of the helper that runs its pages on the fastest cores, or lets it run on any again. A thread that
// this one starts begins where it runs, so the others are let go. Returns whether there were any to let go.
bool keep_page_on_fastest_cores(bool keep)
{
    if (keep && may_find_fastest_cores())
        find_fastest_cores();
    if (CPU_COUNT(&s_fastest_cores) == 0)
        return false;
    if (sched_setaffinity(s_child, sizeof(cpu_set_t), keep ? &s_fastest_cores : &s_all_cores) < 0) {
        LOG("Could not choose the cores of the helper: %s", strerror(errno));
        return false;
    }
    bool let_any_go = false;
    auto const path = "/proc/" + std::to_string(s_child) + "/task";
    auto* threads = opendir(path.c_str());
    if (!threads)
        return false;
    while (auto* entry = readdir(threads)) {
        auto const thread = static_cast<pid_t>(atoi(entry->d_name));
        cpu_set_t cores;
        if (thread <= 0 || thread == s_child || sched_getaffinity(thread, sizeof(cores), &cores) < 0)
            continue;
        if (CPU_EQUAL(&cores, &s_fastest_cores) && sched_setaffinity(thread, sizeof(s_all_cores), &s_all_cores) == 0)
            let_any_go = true;
    }
    closedir(threads);
    return let_any_go;
}

bool write_message(uint32_t type, int32_t value)
{
    struct [[gnu::packed]] {
        MessageHeader header;
        int32_t value;
    } message { { type, sizeof(int32_t) }, value };
    pthread_mutex_lock(&s_write_lock);
    size_t sent = 0;
    while (sent < sizeof(message)) {
        auto result = send(s_fd, reinterpret_cast<char*>(&message) + sent, sizeof(message) - sent, MSG_NOSIGNAL);
        if (result < 0 && errno == EINTR)
            continue;
        if (result <= 0)
            break;
        sent += result;
    }
    pthread_mutex_unlock(&s_write_lock);
    return sent == sizeof(message);
}

bool read_exactly(void* buffer, size_t size)
{
    auto* bytes = static_cast<char*>(buffer);
    while (size > 0) {
        auto result = read(s_fd, bytes, size);
        if (result < 0 && errno == EINTR)
            continue;
        if (result <= 0)
            return false;
        bytes += result;
        size -= result;
    }
    return true;
}

struct Reader {
    std::vector<char> const& data;
    size_t offset { 0 };
    bool failed { false };

    uint32_t u32()
    {
        uint32_t value = 0;
        if (offset + sizeof(value) > data.size()) {
            failed = true;
            return 0;
        }
        memcpy(&value, data.data() + offset, sizeof(value));
        offset += sizeof(value);
        return value;
    }

    std::string string()
    {
        auto length = u32();
        if (failed || offset + length > data.size()) {
            failed = true;
            return {};
        }
        std::string value(data.data() + offset, length);
        offset += length;
        return value;
    }
};

// Before Android 13, the filter that Android puts on apps ends a process that calls close_range(), rather than refusing
// the call. This is found before the child is forked, as reading it isn't async-signal-safe.
bool const s_android_allows_close_range = android_get_device_api_level() >= 33;

// Only async-signal-safe calls from here on: the isolated process has other threads, which the child does not have.
[[noreturn]] void run_child(char const* executable, char* const* argv, char* const* envp, int const* descriptors, int const* targets, size_t count)
{
    // The helper dies with the launcher, which ends when the Hub goes.
    prctl(PR_SET_PDEATHSIG, SIGKILL, 0, 0, 0);
    if (getppid() == 1)
        _exit(125);
    setpgid(0, 0);

    // Android's runtime blocks some signals in its threads and ignores others, which the helper must not inherit. The
    // system calls are made directly, as the runtime's libsigchain takes the C library's calls (and logs from them).
    uint64_t no_signals = 0;
    syscall(__NR_rt_sigprocmask, SIG_SETMASK, &no_signals, nullptr, sizeof(no_signals));
    struct {
        void* handler;
        unsigned long flags;
        void* restorer;
        uint64_t mask;
    } default_action { reinterpret_cast<void*>(SIG_DFL), 0, nullptr, 0 };
    for (int signal_number = 1; signal_number <= 64; ++signal_number) {
        if (signal_number != SIGKILL && signal_number != SIGSTOP)
            syscall(__NR_rt_sigaction, signal_number, &default_action, nullptr, sizeof(uint64_t));
    }

    int moved[maximum_descriptors];
    for (size_t i = 0; i < count; ++i) {
        moved[i] = fcntl(descriptors[i], F_DUPFD_CLOEXEC, descriptor_base);
        if (moved[i] < 0)
            _exit(124);
    }
    // Nothing the isolated process has open reaches the helper, except what it is given.
#ifndef CLOSE_RANGE_CLOEXEC
#    define CLOSE_RANGE_CLOEXEC (1U << 2)
#endif
    if (!s_android_allows_close_range || syscall(__NR_close_range, 0u, ~0u, CLOSE_RANGE_CLOEXEC) < 0) {
        for (int fd = 0; fd < 4096; ++fd)
            fcntl(fd, F_SETFD, FD_CLOEXEC);
    }
    for (size_t i = 0; i < count; ++i) {
        if (dup2(moved[i], targets[i]) < 0)
            _exit(123);
    }

    execve(executable, argv, envp);
    // The status tells why: 128 and execve's error number.
    _exit(128 + (errno & 0x7f));
}

void* wait_for_child(void*)
{
    int status = 0;
    while (waitpid(s_child, &status, 0) < 0) {
        if (errno != EINTR) {
            status = SIGKILL;
            break;
        }
    }
    if (WIFSIGNALED(status))
        LOG("The helper ended with signal %d", WTERMSIG(status));
    else if (WIFEXITED(status) && WEXITSTATUS(status) != 0)
        LOG("The helper ended with status %d%s", WEXITSTATUS(status), WEXITSTATUS(status) >= 128 ? " (it could not start)" : "");
    write_message(Exited, status);
    return nullptr;
}

int32_t spawn(std::vector<char> const& payload, std::vector<int> const& descriptors)
{
    Reader reader { payload };
    auto executable = reader.string();
    std::vector<std::string> arguments(reader.u32());
    if (reader.failed || arguments.size() > 4096)
        return -EINVAL;
    for (auto& argument : arguments)
        argument = reader.string();
    std::vector<std::string> environment(reader.u32());
    if (reader.failed || environment.size() > 4096)
        return -EINVAL;
    for (auto& variable : environment)
        variable = reader.string();
    std::vector<int> targets(reader.u32());
    if (reader.failed || targets.size() != descriptors.size())
        return -EINVAL;
    for (auto& target : targets)
        target = static_cast<int>(reader.u32());
    if (reader.failed || executable.empty())
        return -EINVAL;

    std::vector<char*> argv;
    for (auto& argument : arguments)
        argv.push_back(argument.data());
    argv.push_back(nullptr);
    std::vector<char*> envp;
    for (auto& variable : environment)
        envp.push_back(variable.data());
    envp.push_back(nullptr);

    auto pid = fork();
    if (pid < 0)
        return -errno;
    if (pid == 0)
        run_child(executable.c_str(), argv.data(), envp.data(), descriptors.data(), targets.data(), descriptors.size());
    return pid;
}

void close_all(std::vector<int> const& descriptors)
{
    for (auto descriptor : descriptors)
        close(descriptor);
}

// Takes the spawn request: its header comes with the descriptors.
bool receive_spawn_request(std::vector<char>& payload, std::vector<int>& descriptors)
{
    MessageHeader header {};
    iovec io { &header, sizeof(header) };
    alignas(cmsghdr) char control[CMSG_SPACE(sizeof(int) * maximum_descriptors)] {};
    msghdr message {};
    message.msg_iov = &io;
    message.msg_iovlen = 1;
    message.msg_control = control;
    message.msg_controllen = sizeof(control);
    ssize_t received;
    do {
        received = recvmsg(s_fd, &message, MSG_CMSG_CLOEXEC);
    } while (received < 0 && errno == EINTR);
    if (received <= 0)
        return false;
    for (auto* cmsg = CMSG_FIRSTHDR(&message); cmsg; cmsg = CMSG_NXTHDR(&message, cmsg)) {
        if (cmsg->cmsg_level != SOL_SOCKET || cmsg->cmsg_type != SCM_RIGHTS)
            continue;
        auto count = (cmsg->cmsg_len - CMSG_LEN(0)) / sizeof(int);
        auto* fds = reinterpret_cast<int*>(CMSG_DATA(cmsg));
        for (size_t i = 0; i < count; ++i)
            descriptors.push_back(fds[i]);
    }
    if ((message.msg_flags & MSG_CTRUNC) != 0)
        return false;
    if (received < static_cast<ssize_t>(sizeof(header)) && !read_exactly(reinterpret_cast<char*>(&header) + received, sizeof(header) - received))
        return false;
    if (header.type != Spawn || header.length > maximum_payload)
        return false;
    payload.resize(header.length);
    return read_exactly(payload.data(), payload.size());
}

}

extern "C" JNIEXPORT void JNICALL Java_org_serenityos_ladybird_IsolatedHelperService_nativeRunLauncher(JNIEnv*, jclass, jint fd, jobject listener);

// Serves the Hub on the connection until it goes, then ends the isolated process.
extern "C" JNIEXPORT void JNICALL
Java_org_serenityos_ladybird_IsolatedHelperService_nativeRunLauncher(JNIEnv* env, jclass, jint fd, jobject listener)
{
    s_fd = fd;
    std::vector<char> payload;
    std::vector<int> descriptors;
    if (!receive_spawn_request(payload, descriptors)) {
        close_all(descriptors);
        LOG("No helper to start");
        _exit(0);
    }
    // The app makes another process ready. The Hub tells it too, but only the UI thread hears that, and it may be waiting
    // for the Hub.
    auto* listener_class = env->GetObjectClass(listener);
    auto* on_taken = env->GetMethodID(listener_class, "onTaken", "()V");
    auto* on_background_changed = env->GetMethodID(listener_class, "onBackgroundChanged", "(Z)V");
    env->CallVoidMethod(listener, on_taken);
    if (env->ExceptionCheck())
        env->ExceptionClear();
    Reader reader { payload };
    bool const runs_pages = reader.string().find("ladybird-render") != std::string::npos;
    auto pid = spawn(payload, descriptors);
    close_all(descriptors);
    if (pid <= 0)
        LOG("Could not start a helper: %s", strerror(-pid));
    if (!write_message(Spawned, pid) || pid <= 0)
        _exit(0);
    // Only now, as the Hub takes the first message for the answer to its request, and the helper may have ended already.
    s_child = pid;
    pthread_t waiter;
    pthread_create(&waiter, nullptr, wait_for_child, nullptr);

    // The Hub asks for signals for the helper, and tells when it is in the background and when the user sees its page. The
    // launcher ends with the connection.
    // NB: Only the page that the user sees gets the fastest cores. A phone may have just one, and a hidden tab that plays
    //     or loads something would take its time from that page.
    bool shows_page = false;
    // A page starts its threads in bursts, mostly as it loads. Until they are let go, they wait for the core that runs the
    // page, so the launcher looks again soon after it found some, and less often while there are none.
    constexpr int shortest_time_between_looks = 100;
    constexpr int longest_time_between_looks = 1000;
    int until_next_look = shortest_time_between_looks;
    for (;;) {
        bool const looks_again = runs_pages && shows_page
            && (may_find_fastest_cores() || CPU_COUNT(&s_fastest_cores) > 0);
        pollfd connection { s_fd, POLLIN, 0 };
        auto const ready = poll(&connection, 1, looks_again ? until_next_look : -1);
        if (ready < 0 && errno == EINTR)
            continue;
        if (ready == 0) {
            bool const let_any_go = keep_page_on_fastest_cores(true);
            until_next_look = let_any_go ? shortest_time_between_looks : std::min(until_next_look * 2, longest_time_between_looks);
            continue;
        }
        MessageHeader header {};
        if (!read_exactly(&header, sizeof(header)))
            break;
        if ((header.type != Signal && header.type != Background && header.type != ShowsPage) || header.length != sizeof(int32_t))
            break;
        int32_t value = 0;
        if (!read_exactly(&value, sizeof(value)))
            break;
        if (header.type == Background) {
            // Only the app can have Android schedule this process, and with it the helper, in another way.
            env->CallVoidMethod(listener, on_background_changed, static_cast<jboolean>(value != 0));
            if (env->ExceptionCheck())
                env->ExceptionClear();
        } else if (header.type == ShowsPage) {
            shows_page = value != 0;
            until_next_look = shortest_time_between_looks;
            s_looks_at_cores = 0;
            if (runs_pages)
                keep_page_on_fastest_cores(shows_page);
        } else if (value == SIGTERM || value == SIGKILL) {
            kill(s_child, value);
        }
    }
    kill(s_child, SIGKILL);
    _exit(0);
}
