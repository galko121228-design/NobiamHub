// Live ping / packet-loss monitor for the in-game HUD.
//
// Hooks the libc UDP send/receive functions inside the game process and feeds every datagram
// (read-only) to netstats::Monitor, which follows RakNet's own sequence/ACK/NAK bookkeeping.
// See netstats_core.h for the algorithm. No packet is ever created, delayed or modified.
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
std::atomic<unsigned> g_seenSend{0};   // number of observed datagrams, for logcat diagnostics
std::atomic<unsigned> g_seenRecv{0};

std::mutex g_mutex;
Monitor g_monitor;  // guarded by g_mutex

// connected-UDP sockets pass no address to send()/recv(): remember getpeername() per fd
struct FdEntry { int fd = -1; uint8_t kind = 0; uint64_t expiryMs = 0; PeerKey key; };  // kind: 1 = UDP w/ peer, 2 = ignore
FdEntry g_fdCache[128];                                                                   // guarded by g_mutex

uint64_t nowMs() {
    timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000ull + (uint64_t)ts.tv_nsec / 1000000ull;
}

bool keyFromSockaddr(const sockaddr* sa, socklen_t len, PeerKey& key) {
    if (!sa) return false;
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
        std::memcpy(key.addr, &in6->sin6_addr, 16);
        return true;
    }
    return false;
}

// Caller holds g_mutex.
bool keyFromFd(int fd, uint64_t now, PeerKey& key) {
    FdEntry& e = g_fdCache[(unsigned)fd & 127u];
    if (e.fd == fd && now < e.expiryMs) {
        if (e.kind != 1) return false;
        key = e.key;
        return true;
    }
    e.fd = fd;
    e.expiryMs = now + 3000;
    e.kind = 2;
    int type = 0;
    socklen_t tl = sizeof(type);
    if (getsockopt(fd, SOL_SOCKET, SO_TYPE, &type, &tl) != 0 || type != SOCK_DGRAM) return false;
    sockaddr_storage ss;
    socklen_t sl = sizeof(ss);
    if (getpeername(fd, reinterpret_cast<sockaddr*>(&ss), &sl) != 0) return false;
    if (!keyFromSockaddr(reinterpret_cast<sockaddr*>(&ss), sl, e.key)) return false;
    e.kind = 1;
    key = e.key;
    return true;
}

void observe(bool outgoing, int fd, const void* buf, size_t n, const sockaddr* sa, socklen_t sl) {
    if (!buf || n < 4) return;
    const uint8_t* d = static_cast<const uint8_t*>(buf);
    if (classify(d, n) == Kind::Other) return;  // cheap reject: most traffic (TLS, DNS, ...) stops here

    const uint64_t now = nowMs();
    PeerKey key;
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!keyFromSockaddr(sa, sl, key) && !keyFromFd(fd, now, key)) return;
    (outgoing ? g_seenSend : g_seenRecv).fetch_add(1, std::memory_order_relaxed);
    g_monitor.onPacket(outgoing, key, d, n, now);
}

// ---- originals -----------------------------------------------------------------------------
ssize_t (*o_sendto)(int, const void*, size_t, int, const sockaddr*, socklen_t) = nullptr;
ssize_t (*o_recvfrom)(int, void*, size_t, int, sockaddr*, socklen_t*) = nullptr;
ssize_t (*o_sendmsg)(int, const msghdr*, int) = nullptr;
ssize_t (*o_recvmsg)(int, msghdr*, int) = nullptr;
int (*o_sendmmsg)(int, mmsghdr*, unsigned, int) = nullptr;
int (*o_recvmmsg)(int, mmsghdr*, unsigned, int, timespec*) = nullptr;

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
    ssize_t r = o_recvfrom(fd, buf, len, flags, addr, alen);
    if (r > 0 && g_enabled.load(std::memory_order_relaxed)) { int e = errno; observe(false, fd, buf, (size_t)r, addr, alen ? *alen : 0); errno = e; }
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
    ssize_t r = o_recvmsg(fd, msg, flags);
    if (r > 0 && g_enabled.load(std::memory_order_relaxed)) { int e = errno; observeMsg(false, fd, msg, (size_t)r); errno = e; }
    return r;
}

int h_sendmmsg(int fd, mmsghdr* msgs, unsigned vlen, int flags) {
    if (!o_sendmmsg) { errno = ENOSYS; return -1; }
    int r = o_sendmmsg(fd, msgs, vlen, flags);
    if (r > 0 && g_enabled.load(std::memory_order_relaxed)) {
        int e = errno;
        for (int i = 0; i < r; ++i) observeMsg(true, fd, &msgs[i].msg_hdr, msgs[i].msg_len);
        errno = e;
    }
    return r;
}

int h_recvmmsg(int fd, mmsghdr* msgs, unsigned vlen, int flags, timespec* timeout) {
    if (!o_recvmmsg) { errno = ENOSYS; return -1; }
    int r = o_recvmmsg(fd, msgs, vlen, flags, timeout);
    if (r > 0 && g_enabled.load(std::memory_order_relaxed)) {
        int e = errno;
        for (int i = 0; i < r; ++i) observeMsg(false, fd, &msgs[i].msg_hdr, msgs[i].msg_len);
        errno = e;
    }
    return r;
}

template <typename Fn>
bool hookLibc(GHandle libc, const char* name, void* replacement, Fn* original) {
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
    tx |= hookLibc(libc, "sendmmsg", (void*)h_sendmmsg, &o_sendmmsg);
    bool rx = hookLibc(libc, "recvfrom", (void*)h_recvfrom, &o_recvfrom);
    rx |= hookLibc(libc, "recvmsg", (void*)h_recvmsg, &o_recvmsg);
    rx |= hookLibc(libc, "recvmmsg", (void*)h_recvmmsg, &o_recvmmsg);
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
    g_enabled = enabled == JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NetStatsMod_nativeIsInitialized(JNIEnv*, jclass) {
    return g_initialized.load() ? JNI_TRUE : JNI_FALSE;
}

// out[0]=state, [1]=ping ms, [2]=jitter ms, [3]=loss in %, [4]=loss out %, [5]=loss total %, [6]=ms since last packet
// (-1 means "unknown"). Returns the state.
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NetStatsMod_nativeFillStats(JNIEnv* env, jclass, jfloatArray out) {
    Snapshot s;
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        s = g_monitor.snapshot(nowMs());
    }
    if (out && env->GetArrayLength(out) >= 7) {
        const jfloat v[7] = {(jfloat)s.state, s.pingMs, s.jitterMs, s.lossIn, s.lossOut, s.lossTotal, (jfloat)s.msSinceRecv};
        env->SetFloatArrayRegion(out, 0, 7, v);
    }
    return s.state;
}

// Diagnostics: how many datagrams the hooks have seen (tx in the high 16 bits, rx in the low 16).
JNIEXPORT jint JNICALL
Java_org_levimc_launcher_core_mods_inbuilt_nativemod_NetStatsMod_nativeSeenPackets(JNIEnv*, jclass) {
    return (jint)(((g_seenSend.load() & 0x7FFFu) << 16) | (g_seenRecv.load() & 0xFFFFu));
}

}  // extern "C"
