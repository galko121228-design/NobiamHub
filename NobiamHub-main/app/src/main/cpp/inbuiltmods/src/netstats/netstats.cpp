// Live ping monitor for the in-game HUD (ping only, no packet-loss tracking).
//
// Hooks the libc UDP send/receive functions inside the game process and feeds every RakNet-looking
// datagram (read-only) to netstats::Monitor, which follows RakNet's own sequence/ACK bookkeeping.
// See netstats_core.h for the algorithm. No packet is ever created, delayed or modified.
//
// Safety notes (the hooks run on the game's own network threads):
//   * only sendto/recvfrom/sendmsg/recvmsg are hooked; the batch variants (sendmmsg/recvmmsg) are
//     left alone: they are tiny libc syscall stubs that the DNS resolver uses too, and RakNet does not
//     need them;
//   * hooks are installed at most once per process, even if the first attempt only half-worked
//     (installing a second hook on top of a hook is a classic crash);
//   * the observer never blocks: if the stats lock is busy the sample is simply skipped.
#include <jni.h>
#include <android/log.h>
#include <arpa/inet.h>
#include <cerrno>
#include <ctime>
#include <atomic>
#include <mutex>
#include <sys/socket.h>
#include <sys/uio.h>

#include "common/gloss_once.h"
#include "netstats/netstats_core.h"

#define LOG_TAG "LeviNet"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

using namespace netstats;

std::atomic<bool> g_enabled{false};
std::atomic<bool> g_initialized{false};
std::atomic<bool> g_installAttempted{false};  // hooks are installed at most once per process
std::atomic<unsigned> g_seenSend{0};   // number of observed datagrams, for logcat diagnostics
std::atomic<unsigned> g_seenRecv{0};

std::mutex g_mutex;
Monitor g_monitor;  // guarded by g_mutex

// Cache the socket type briefly; look up the peer only when the call didn't supply an address.
struct FdEntry { int fd = -1; bool udp = false; uint64_t expiryMs = 0; };
FdEntry g_fdCache[128];                                                                   // guarded by g_mutex

uint64_t nowMs() {
    timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000ull + (uint64_t)ts.tv_nsec / 1000000ull;
}

bool keyFromSockaddr(const sockaddr* sa, socklen_t len, PeerKey& key) {
    if (!sa || len < sizeof(sa_family_t)) return false;
    if (sa->sa_family == AF_INET && len >= sizeof(sockaddr_in)) {
        const auto* in = reinterpret_cast<const sockaddr_in*>(sa);
        key = PeerKey();
        key.family = AF_INET;
        key.port = ntohs(in->sin_port);
        std::memcpy(key.addr, &in->sin_addr, 4);
        return true;
    }
    if (sa->sa_family == AF_INET6 && len >= sizeof(sockaddr_in6)) {
        const auto* in6 = reinterpret_cast<const sockaddr_in6*>(sa);
        key = PeerKey();
        key.family = AF_INET6;
        key.port = ntohs(in6->sin6_port);
        key.scope = in6->sin6_scope_id;
        std::memcpy(key.addr, &in6->sin6_addr, 16);
        return true;
    }
    return false;
}

// Caller holds g_mutex.
bool isDatagramSocket(int fd, uint64_t now) {
    FdEntry& e = g_fdCache[(unsigned)fd & 127u];
    if (e.fd == fd && now < e.expiryMs) return e.udp;
    int type = 0;
    socklen_t tl = sizeof(type);
    const bool udp = getsockopt(fd, SOL_SOCKET, SO_TYPE, &type, &tl) == 0 && type == SOCK_DGRAM;
    e = {fd, udp, now + 1000};
    return udp;
}

bool connectedPeer(int fd, PeerKey& key) {
    sockaddr_storage ss{};
    socklen_t sl = sizeof(ss);
    return getpeername(fd, reinterpret_cast<sockaddr*>(&ss), &sl) == 0
            && keyFromSockaddr(reinterpret_cast<sockaddr*>(&ss), sl, key);
}

void observe(bool outgoing, int fd, const void* buf, size_t n, const sockaddr* sa, socklen_t sl) {
    if (!buf || n < 4) return;
    const uint8_t* d = static_cast<const uint8_t*>(buf);
    if (classify(d, n) == Kind::Other) return;  // cheap reject: most traffic (TLS, DNS, ...) stops here

    const uint64_t now = nowMs();
    PeerKey key;
    // Never block the game's network thread: if the UI thread is reading stats right now, skip this sample.
    std::unique_lock<std::mutex> lock(g_mutex, std::try_to_lock);
    if (!lock.owns_lock() || !g_enabled.load(std::memory_order_relaxed) || !isDatagramSocket(fd, now)) return;
    if (!keyFromSockaddr(sa, sl, key) && !connectedPeer(fd, key)) return;
    key.socketFd = fd;
    (outgoing ? g_seenSend : g_seenRecv).fetch_add(1, std::memory_order_relaxed);
    g_monitor.onPacket(outgoing, key, d, n, now);
}

// ---- originals -----------------------------------------------------------------------------
ssize_t (*o_sendto)(int, const void*, size_t, int, const sockaddr*, socklen_t) = nullptr;
ssize_t (*o_recvfrom)(int, void*, size_t, int, sockaddr*, socklen_t*) = nullptr;
ssize_t (*o_sendmsg)(int, const msghdr*, int) = nullptr;
ssize_t (*o_recvmsg)(int, msghdr*, int) = nullptr;

void observeMsg(bool outgoing, int fd, const msghdr* m, size_t bytes) {
    if (!m || !m->msg_iov || m->msg_iovlen != 1) return;  // RakNet uses one buffer per datagram
    const iovec& v = m->msg_iov[0];
    if (!v.iov_base || bytes > v.iov_len) return;
    observe(outgoing, fd, v.iov_base, bytes, static_cast<const sockaddr*>(m->msg_name), m->msg_namelen);
}

ssize_t h_sendto(int fd, const void* buf, size_t len, int flags, const sockaddr* addr, socklen_t alen) {
    if (!o_sendto) { errno = ENOSYS; return -1; }
    ssize_t r = o_sendto(fd, buf, len, flags, addr, alen);
    if (r > 0 && g_enabled.load(std::memory_order_relaxed)) { int e = errno; observe(true, fd, buf, (size_t)r, addr, alen); errno = e; }
    return r;
}

ssize_t h_recvfrom(int fd, void* buf, size_t len, int flags, sockaddr* addr, socklen_t* alen) {
    if (!o_recvfrom) { errno = ENOSYS; return -1; }
    const bool observeRecv = (flags & MSG_PEEK) == 0 && g_enabled.load(std::memory_order_relaxed);
    const socklen_t capacity = observeRecv && addr && alen ? *alen : 0;
    ssize_t r = o_recvfrom(fd, buf, len, flags, addr, alen);
    if (observeRecv && r > 0 && (size_t)r < len) {  // a full receive buffer might have been truncated
        int e = errno;
        const socklen_t safe = capacity > 0 && *alen <= capacity ? *alen : 0;
        observe(false, fd, buf, (size_t)r, addr, safe);
        errno = e;
    }
    return r;
}

ssize_t h_sendmsg(int fd, const msghdr* msg, int flags) {
    if (!o_sendmsg) { errno = ENOSYS; return -1; }
    ssize_t r = o_sendmsg(fd, msg, flags);
    if (r > 0 && g_enabled.load(std::memory_order_relaxed)) { int e = errno; observeMsg(true, fd, msg, (size_t)r); errno = e; }
    return r;
}

ssize_t h_recvmsg(int fd, msghdr* msg, int flags) {
    if (!o_recvmsg) { errno = ENOSYS; return -1; }
    const bool observeRecv = (flags & MSG_PEEK) == 0 && g_enabled.load(std::memory_order_relaxed);
    const socklen_t capacity = observeRecv && msg ? msg->msg_namelen : 0;
    ssize_t r = o_recvmsg(fd, msg, flags);
    if (observeRecv && r > 0 && msg && !(msg->msg_flags & MSG_TRUNC)) {
        int e = errno;
        msghdr safe = *msg;
        if (safe.msg_namelen > capacity) safe.msg_namelen = 0;
        observeMsg(false, fd, &safe, (size_t)r);
        errno = e;
    }
    return r;
}

template <typename Fn>
bool hookLibc(GHandle libc, const char* name, void* replacement, Fn* original) {
    if (*original) return true;  // already hooked
    void* target = (void*)GlossSymbol(libc, name, nullptr);
    if (!target) { LOGE("symbol not found: %s", name); return false; }
    if (!GlossHook(target, replacement, (void**)original)) { LOGE("hook failed: %s", name); return false; }
    LOGI("hooked %s", name);
    return true;
}

bool installHooks() {
    glossInitOnce();
    GHandle libc = GlossOpen("libc.so");
    if (!libc) { LOGE("cannot open libc.so"); return false; }
    // Each hook is independent: whichever calls the game's RakNet really uses will deliver data.
    bool tx = hookLibc(libc, "sendto", (void*)h_sendto, &o_sendto);
    tx |= hookLibc(libc, "sendmsg", (void*)h_sendmsg, &o_sendmsg);
    bool rx = hookLibc(libc, "recvfrom", (void*)h_recvfrom, &o_recvfrom);
    rx |= hookLibc(libc, "recvmsg", (void*)h_recvmsg, &o_recvmsg);
    return tx && rx;
}

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NetStatsMod_nativeInit(JNIEnv*, jclass) {
    if (g_initialized.load()) {
        g_enabled = true;
        return JNI_TRUE;
    }
    if (g_installAttempted.exchange(true)) {
        // An earlier attempt already patched (some of) the functions; never patch them twice.
        LOGE("network hooks were already attempted and are incomplete");
        return JNI_FALSE;
    }
    if (!installHooks()) {
        LOGE("network hooks could not be installed");
        return JNI_FALSE;
    }
    g_initialized = true;
    g_enabled = true;
    LOGI("net stats ready");
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NetStatsMod_nativeSetEnabled(JNIEnv*, jclass, jboolean enabled) {
    if (enabled == JNI_TRUE) {
        if (g_initialized.load()) g_enabled = true;
        return;
    }
    g_enabled = false;
    std::lock_guard<std::mutex> lock(g_mutex);
    g_monitor.reset();
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NetStatsMod_nativeIsInitialized(JNIEnv*, jclass) {
    return g_initialized.load() ? JNI_TRUE : JNI_FALSE;
}

// out[0]=state, [1]=ping ms, [2]=jitter ms, [3]=ms since last packet (-1 means "unknown"). Returns the state.
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NetStatsMod_nativeFillStats(JNIEnv* env, jclass, jfloatArray out) {
    Snapshot s;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (g_enabled.load(std::memory_order_relaxed)) s = g_monitor.snapshot(nowMs());
    }
    if (out && env->GetArrayLength(out) >= 4) {
        const jfloat v[4] = {(jfloat)s.state, s.pingMs, s.jitterMs, (jfloat)s.msSinceRecv};
        env->SetFloatArrayRegion(out, 0, 4, v);
    }
    return s.state;
}

// Diagnostics: how many datagrams the hooks have seen (tx in the high 16 bits, rx in the low 16).
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NetStatsMod_nativeSeenPackets(JNIEnv*, jclass) {
    return (jint)(((g_seenSend.load() & 0x7FFFu) << 16) | (g_seenRecv.load() & 0xFFFFu));
}

}  // extern "C"
