/*
 * Copyright (c) 2026, the Ladybird developers.
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */

// The launcher of an isolated process (IsolatedHelperService.kt): it starts one helper for the Hub, as a child that
// keeps the isolated process's user, and tells the Hub when it ends. It links nothing of Ladybird, as the isolated
// process only has to start the helper.

#include <android/api-level.h>
#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <string>
#include <sys/prctl.h>
#include <sys/resource.h>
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
    Priority = 5,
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
    // The child does this too. Whichever comes first, the group is there once the Hub hears of the helper.
    setpgid(pid, pid);
    return pid;
}

void close_all(std::vector<int> const& descriptors)
{
    for (auto descriptor : descriptors)
        close(descriptor);
}

// Sets the nice value of every thread of the helper, which leads a process group of its own. The helper's sandbox keeps
// it from doing that by itself, and Android only knows of the isolated process that it was started from.
void set_helper_priority(int nice_value)
{
    // NB: A process may only lower a nice value again within this limit, which is 40 for Android's apps. Without it, a
    //     tab that was in the background would stay slow once it is shown.
    rlimit limit {};
    if (getrlimit(RLIMIT_NICE, &limit) < 0 || (limit.rlim_cur != RLIM_INFINITY && limit.rlim_cur < 20)) {
        LOG("The helper keeps its priority, as it could not be raised again");
        return;
    }
    if (setpriority(PRIO_PGRP, static_cast<id_t>(s_child), nice_value) < 0)
        LOG("Could not set the helper's priority: %s", strerror(errno));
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

extern "C" JNIEXPORT void JNICALL Java_org_serenityos_ladybird_IsolatedHelperService_nativeRunLauncher(JNIEnv*, jclass, jint fd, jobject on_taken);

// Serves the Hub on the connection until it goes, then ends the isolated process.
extern "C" JNIEXPORT void JNICALL
Java_org_serenityos_ladybird_IsolatedHelperService_nativeRunLauncher(JNIEnv* env, jclass, jint fd, jobject on_taken)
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
    auto* run = env->GetMethodID(env->GetObjectClass(on_taken), "run", "()V");
    env->CallVoidMethod(on_taken, run);
    if (env->ExceptionCheck())
        env->ExceptionClear();
    auto pid = spawn(payload, descriptors);
    close_all(descriptors);
    if (pid > 0) {
        s_child = pid;
        pthread_t waiter;
        pthread_create(&waiter, nullptr, wait_for_child, nullptr);
    } else {
        LOG("Could not start a helper: %s", strerror(-pid));
    }
    if (!write_message(Spawned, pid) || pid <= 0)
        _exit(0);

    // The Hub asks for signals and priorities for the helper, and the launcher ends with the connection.
    for (;;) {
        MessageHeader header {};
        if (!read_exactly(&header, sizeof(header)))
            break;
        if ((header.type != Signal && header.type != Priority) || header.length != sizeof(int32_t))
            break;
        int32_t value = 0;
        if (!read_exactly(&value, sizeof(value)))
            break;
        if (header.type == Priority)
            set_helper_priority(value);
        else if (value == SIGTERM || value == SIGKILL)
            kill(s_child, value);
    }
    kill(s_child, SIGKILL);
    _exit(0);
}
