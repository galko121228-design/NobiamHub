// Passive RakNet (Minecraft Bedrock) ping tracker.
//
// Pure C++, no Android / hook dependencies, so it can be unit-tested on a host machine
// (see ../../tests/netstats_core_test.cpp).
//
// How it works
//   Bedrock talks to servers over RakNet/UDP. The RakNet *datagram* layer is not encrypted
//   (encryption lives inside the frames), so by looking only at the first bytes of every UDP
//   payload we can follow the transport's own bookkeeping:
//     * data datagram : flags (0x80 | ...), 24-bit little-endian sequence number, frames...
//     * ACK           : 0xC0, u16 BE record count, records (single: 0x01 + u24 | range: 0x00 + u24 + u24)
//   Ping = time between us sending datagram #N and the peer's ACK for #N.
//   Nothing is sent, nothing is modified: we only read the bytes the game already sends/receives.
//   (Packet loss is intentionally NOT tracked: the module shows ping only.)
#pragma once

#include <cstddef>
#include <cstdint>
#include <cstring>

namespace netstats {

constexpr uint32_t kSeqMask = 0xFFFFFF;
constexpr int kSendRing = 1024;      // outgoing datagrams remembered for ACK matching (power of two)
constexpr int kResyncDist = 1024;    // bigger jump in incoming sequence => new connection / counter reset
constexpr int kValidateRuns = 8;     // consecutive plausible datagrams before a peer counts as RakNet

enum class Kind { Other, Data, Ack, Nak };

inline Kind classify(const uint8_t* d, size_t n) {
    if (n < 4) return Kind::Other;
    switch (d[0] & 0xE0) {
        case 0x80: return Kind::Data;
        case 0xC0: return Kind::Ack;
        case 0xA0: return Kind::Nak;
        default: return Kind::Other;
    }
}

inline uint32_t readU24(const uint8_t* p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16);
}

// Signed distance a - b in 24-bit sequence space.
inline int32_t seqDiff(uint32_t a, uint32_t b) {
    int32_t d = (int32_t)((a - b) & kSeqMask);
    if (d & 0x800000) d -= 0x1000000;
    return d;
}

enum State : int {
    kIdle = 0,       // no RakNet session seen (or it ended)
    kConnected = 1,  // packets are arriving
    kStalled = 2,    // nothing received for a moment while we keep sending
    kLost = 3,       // nothing received for several seconds
};

struct Snapshot {
    int state = kIdle;
    float pingMs = -1.f;    // -1 = unknown
    float jitterMs = -1.f;  // -1 = unknown
    uint32_t msSinceRecv = 0;
};

class RakNetTracker {
public:
    RakNetTracker() { reset(); }

    void reset() {
        std::memset(sent_, 0, sizeof(sent_));
        haveSent_ = false;
        lastSentSeq_ = 0;
        havePing_ = false;
        ping_ = jitter_ = 0.f;
        haveIn_ = false;
        highest_ = 0;
        runs_ = 0;
        valid_ = false;
        lastRecvMs_ = 0;
    }

    bool valid() const { return valid_; }
    uint64_t lastRecvMs() const { return lastRecvMs_; }

    // ---- outgoing ---------------------------------------------------------------------
    void onSend(const uint8_t* d, size_t n, uint64_t nowMs) {
        if (classify(d, n) != Kind::Data) return;
        const uint32_t seq = readU24(d + 1);
        if (!haveSent_) {
            haveSent_ = true;
            lastSentSeq_ = (seq - 1) & kSeqMask;
        }
        int32_t diff = seqDiff(seq, lastSentSeq_);
        if (diff > kSendRing / 2 || diff < -kSendRing / 2) {  // counter jumped: resync
            std::memset(sent_, 0, sizeof(sent_));
            lastSentSeq_ = (seq - 1) & kSeqMask;
            diff = 1;
        }
        SentSlot& s = sent_[seq & (kSendRing - 1)];
        s.seq = seq;
        s.t = (uint32_t)nowMs;
        s.state = 1;  // pending
        if (diff > 0) lastSentSeq_ = seq;
    }

    // ---- incoming ---------------------------------------------------------------------
    void onRecv(const uint8_t* d, size_t n, uint64_t nowMs) {
        switch (classify(d, n)) {
            case Kind::Data: recvData(readU24(d + 1), nowMs); break;
            case Kind::Ack: recvAck(d, n, nowMs); break;
            default: break;  // NAK and everything else: not needed for ping
        }
    }

    Snapshot snapshot(uint64_t nowMs) const {
        Snapshot s;
        if (!valid_) return s;
        const uint64_t since = nowMs > lastRecvMs_ ? nowMs - lastRecvMs_ : 0;
        s.msSinceRecv = (uint32_t)since;
        if (since > 20000) return s;  // session over
        s.state = since < 1500 ? kConnected : (since < 5000 ? kStalled : kLost);
        if (havePing_) {
            s.pingMs = ping_;
            s.jitterMs = jitter_;
        }
        return s;
    }

private:
    struct SentSlot { uint32_t seq; uint32_t t; uint8_t state; };  // state: 0 empty, 1 pending, 2 acked

    // Only used to decide "is this peer really RakNet" and to detect a stalled link.
    void recvData(uint32_t seq, uint64_t nowMs) {
        if (haveIn_) {
            const int32_t d = seqDiff(seq, highest_);
            if (d > kResyncDist || d < -kResyncDist) reset();  // counter jumped: reconnect, or not RakNet after all
        }
        lastRecvMs_ = nowMs;
        if (!haveIn_) {
            haveIn_ = true;
            highest_ = seq;
            runs_ = 1;
            return;
        }
        const int32_t d = seqDiff(seq, highest_);
        if (d > 0) {
            if (d <= 16) { if (++runs_ >= kValidateRuns) valid_ = true; } else runs_ = 0;
            highest_ = seq;
        }
        // d <= 0: duplicate / re-ordered datagram, ignore
    }

    void recvAck(const uint8_t* d, size_t n, uint64_t nowMs) {
        if (n < 3) return;
        const uint32_t count = ((uint32_t)d[1] << 8) | d[2];
        size_t pos = 3;
        uint32_t best = 0xFFFFFFFFu;
        const uint32_t now32 = (uint32_t)nowMs;
        for (uint32_t i = 0; i < count && i < 512; ++i) {
            if (pos >= n) break;
            const bool single = d[pos++] != 0;
            uint32_t a, b;
            if (single) {
                if (pos + 3 > n) break;
                a = b = readU24(d + pos); pos += 3;
            } else {
                if (pos + 6 > n) break;
                a = readU24(d + pos); b = readU24(d + pos + 3); pos += 6;
            }
            const int32_t span = seqDiff(b, a);
            if (span < 0 || span > kSendRing) continue;
            uint32_t s = a;
            for (int32_t k = 0; k <= span; ++k, s = (s + 1) & kSeqMask) {
                SentSlot& slot = sent_[s & (kSendRing - 1)];
                if (slot.seq != s || slot.state != 1) continue;
                slot.state = 2;
                const uint32_t rtt = now32 - slot.t;
                if (rtt < best) best = rtt;
            }
        }
        if (best != 0xFFFFFFFFu && best < 30000) {
            const float sample = (float)best;
            if (!havePing_) { havePing_ = true; ping_ = sample; jitter_ = 0.f; }
            else {
                const float dev = sample > ping_ ? sample - ping_ : ping_ - sample;
                jitter_ += 0.2f * (dev - jitter_);
                ping_ += 0.2f * (sample - ping_);
            }
        }
    }

    SentSlot sent_[kSendRing];
    bool haveSent_, havePing_, haveIn_, valid_;
    uint32_t lastSentSeq_, highest_;
    int runs_;
    float ping_, jitter_;
    uint64_t lastRecvMs_;
};

// ---- several remote addresses --------------------------------------------------------------
struct PeerKey {
    uint8_t family = 0;  // AF_INET / AF_INET6 value as given by the caller
    uint16_t port = 0;   // host order
    uint8_t addr[16] = {0};
    bool operator==(const PeerKey& o) const {
        return family == o.family && port == o.port && std::memcmp(addr, o.addr, 16) == 0;
    }
};

class Monitor {
public:
    static constexpr int kPeers = 4;

    void onPacket(bool outgoing, const PeerKey& key, const uint8_t* d, size_t n, uint64_t nowMs) {
        const Kind k = classify(d, n);
        if (k == Kind::Other) return;
        Slot* s = find(key);
        if (!s) {
            // Only start tracking a peer on a data datagram; stray ACK-looking noise is ignored.
            if (k != Kind::Data) return;
            s = allocate(key, nowMs);
        }
        s->activeMs = nowMs;
        if (outgoing) s->tracker.onSend(d, n, nowMs); else s->tracker.onRecv(d, n, nowMs);
    }

    Snapshot snapshot(uint64_t nowMs) const {
        const Slot* best = nullptr;
        for (const Slot& s : slots_) {
            if (!s.used || !s.tracker.valid()) continue;
            if (!best || s.tracker.lastRecvMs() > best->tracker.lastRecvMs()) best = &s;
        }
        return best ? best->tracker.snapshot(nowMs) : Snapshot();
    }

private:
    struct Slot { bool used = false; PeerKey key; uint64_t activeMs = 0; RakNetTracker tracker; };
    Slot* find(const PeerKey& k) { for (Slot& s : slots_) if (s.used && s.key == k) return &s; return nullptr; }
    Slot* allocate(const PeerKey& k, uint64_t nowMs) {
        Slot* victim = &slots_[0];
        for (Slot& s : slots_) {
            if (!s.used) { victim = &s; break; }
            if (s.activeMs < victim->activeMs) victim = &s;
        }
        victim->used = true;
        victim->key = k;
        victim->activeMs = nowMs;
        victim->tracker.reset();
        return victim;
    }
    Slot slots_[kPeers];
};

}  // namespace netstats
