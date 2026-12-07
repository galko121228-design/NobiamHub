// Passive RakNet (Minecraft Bedrock) link-quality tracker.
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
//     * NAK           : 0xA0, same record layout
//   - Ping       = time between us sending datagram #N and the peer's ACK for #N.
//   - Loss (out) = our datagrams that were NAK'd or never ACK'd within a timeout.
//   - Loss (in)  = sequence-number gaps in the datagrams we receive that never get filled.
//   Nothing is sent, nothing is modified: we only read the bytes the game already sends/receives.
#pragma once

#include <cstddef>
#include <cstdint>
#include <cstring>

namespace netstats {

constexpr uint32_t kSeqMask = 0xFFFFFF;
constexpr int kSendRing = 1024;      // outgoing datagrams remembered for ACK matching
constexpr int kRecvRing = 2048;      // incoming sequence numbers remembered (bits)
constexpr int kBuckets = 10;         // 1 s buckets -> 10 s sliding window
constexpr int kReorderDist = 32;     // a gap this far behind the newest datagram counts as lost
constexpr int kResyncDist = 1024;    // bigger jump => new connection / counter reset
constexpr int kValidateRuns = 8;     // consecutive plausible datagrams before a peer counts as RakNet
constexpr int kMinLossSamples = 20;  // below this the loss figure is "unknown"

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
    float lossIn = -1.f;    // percent, -1 = not enough data
    float lossOut = -1.f;   // percent, -1 = not enough data
    float lossTotal = -1.f; // percent, -1 = not enough data
    uint32_t msSinceRecv = 0;
};

class RakNetTracker {
public:
    RakNetTracker() { reset(); }

    void reset() {
        std::memset(sent_, 0, sizeof(sent_));
        std::memset(bits_, 0, sizeof(bits_));
        std::memset(buckets_, 0, sizeof(buckets_));
        for (auto& b : buckets_) b.sec = 0xFFFFFFFFu;
        haveSent_ = false;
        lastSentSeq_ = sweepSeq_ = 0;
        havePing_ = false;
        ping_ = jitter_ = 0.f;
        haveIn_ = false;
        highest_ = accounted_ = 0;
        runs_ = 0;
        valid_ = false;
        lastRecvMs_ = lastSendMs_ = 0;
        everRecv_ = false;
    }

    bool valid() const { return valid_; }
    uint64_t lastRecvMs() const { return lastRecvMs_; }
    uint64_t lastSendMs() const { return lastSendMs_; }

    // ---- outgoing ---------------------------------------------------------------------
    void onSend(const uint8_t* d, size_t n, uint64_t nowMs) {
        if (classify(d, n) != Kind::Data) return;
        lastSendMs_ = nowMs;
        const uint32_t seq = readU24(d + 1);
        const uint32_t t = (uint32_t)nowMs;
        if (!haveSent_) {
            haveSent_ = true;
            sweepSeq_ = seq;
            lastSentSeq_ = (seq - 1) & kSeqMask;
        }
        int32_t diff = seqDiff(seq, lastSentSeq_);
        if (diff > kSendRing / 2 || diff < -kSendRing / 2) {  // counter jumped: resync
            std::memset(sent_, 0, sizeof(sent_));
            sweepSeq_ = seq;
            lastSentSeq_ = (seq - 1) & kSeqMask;
            diff = 1;
        }
        SentSlot& s = sent_[seq & (kSendRing - 1)];
        s.seq = seq;
        s.t = t;
        s.state = 1;  // pending
        if (diff > 0) lastSentSeq_ = seq;
    }

    // ---- incoming ---------------------------------------------------------------------
    void onRecv(const uint8_t* d, size_t n, uint64_t nowMs) {
        switch (classify(d, n)) {
            case Kind::Data: recvData(readU24(d + 1), nowMs); break;
            case Kind::Ack: recvRecords(d, n, nowMs, true); break;
            case Kind::Nak: recvRecords(d, n, nowMs, false); break;
            default: break;
        }
    }

    Snapshot snapshot(uint64_t nowMs) {
        Snapshot s;
        if (!valid_) return s;
        sweep(nowMs);
        s.msSinceRecv = (uint32_t)(nowMs - lastRecvMs_);
        if (nowMs - lastRecvMs_ > 20000) return s;  // session over
        s.state = s.msSinceRecv < 1500 ? kConnected : (s.msSinceRecv < 5000 ? kStalled : kLost);
        if (havePing_) {
            s.pingMs = ping_;
            s.jitterMs = jitter_;
        }
        const uint32_t cur = (uint32_t)(nowMs / 1000);
        uint32_t oOk = 0, oLost = 0, iOk = 0, iLost = 0;
        for (const Bucket& b : buckets_) {
            if (b.sec == 0xFFFFFFFFu || cur - b.sec >= (uint32_t)kBuckets) continue;
            oOk += b.outOk; oLost += b.outLost; iOk += b.inOk; iLost += b.inLost;
        }
        if (oOk + oLost >= (uint32_t)kMinLossSamples) s.lossOut = 100.f * oLost / (float)(oOk + oLost);
        if (iOk + iLost >= (uint32_t)kMinLossSamples) s.lossIn = 100.f * iLost / (float)(iOk + iLost);
        if (s.lossIn >= 0.f || s.lossOut >= 0.f) {
            const float li = s.lossIn >= 0.f ? s.lossIn / 100.f : 0.f;
            const float lo = s.lossOut >= 0.f ? s.lossOut / 100.f : 0.f;
            s.lossTotal = 100.f * (1.f - (1.f - li) * (1.f - lo));
        }
        return s;
    }

private:
    struct SentSlot { uint32_t seq; uint32_t t; uint8_t state; };  // 0 empty, 1 pending, 2 acked, 3 lost
    struct Bucket { uint32_t sec; uint16_t outOk, outLost, inOk, inLost; };

    Bucket& bucket(uint64_t nowMs) {
        const uint32_t sec = (uint32_t)(nowMs / 1000);
        Bucket& b = buckets_[sec % kBuckets];
        if (b.sec != sec) { b.sec = sec; b.outOk = b.outLost = b.inOk = b.inLost = 0; }
        return b;
    }
    static void inc(uint16_t& v) { if (v != 0xFFFF) ++v; }

    bool bit(uint32_t seq) const { uint32_t i = seq & (kRecvRing - 1); return (bits_[i >> 3] >> (i & 7)) & 1; }
    void setBit(uint32_t seq) { uint32_t i = seq & (kRecvRing - 1); bits_[i >> 3] |= (uint8_t)(1u << (i & 7)); }
    void clearBit(uint32_t seq) { uint32_t i = seq & (kRecvRing - 1); bits_[i >> 3] &= (uint8_t)~(1u << (i & 7)); }

    void recvData(uint32_t seq, uint64_t nowMs) {
        if (haveIn_) {
            int32_t d = seqDiff(seq, highest_);
            if (d > kResyncDist || d < -(kRecvRing - kReorderDist - 1)) {
                // Counter jumped (reconnect, or this is not RakNet after all): start over.
                bool wasValid = valid_;
                reset();
                (void)wasValid;
            }
        }
        lastRecvMs_ = nowMs;
        everRecv_ = true;
        if (!haveIn_) {
            haveIn_ = true;
            highest_ = accounted_ = seq;
            setBit(seq);
            runs_ = 1;
            return;
        }
        const int32_t d = seqDiff(seq, highest_);
        if (d > 0) {
            if (d <= 16) { if (++runs_ >= kValidateRuns) valid_ = true; } else runs_ = 0;
            for (int32_t i = 1; i < d; ++i) clearBit((highest_ + (uint32_t)i) & kSeqMask);
            setBit(seq);
            highest_ = seq;
            Bucket& b = bucket(nowMs);
            while (seqDiff(highest_, accounted_) > kReorderDist) {
                accounted_ = (accounted_ + 1) & kSeqMask;
                if (bit(accounted_)) inc(b.inOk); else inc(b.inLost);
            }
        } else if (d < 0) {
            // late (re-ordered) datagram: fills a gap if it has not been written off yet
            if (seqDiff(seq, accounted_) > 0) setBit(seq);
        }
        // d == 0: duplicate, ignore
    }

    void recvRecords(const uint8_t* d, size_t n, uint64_t nowMs, bool isAck) {
        if (n < 3) return;
        sweepNow_ = nowMs;
        const uint32_t count = ((uint32_t)d[1] << 8) | d[2];
        size_t pos = 3;
        uint32_t best = 0xFFFFFFFFu;
        const uint32_t now32 = (uint32_t)nowMs;
        for (uint32_t i = 0; i < count && i < 512; ++i) {
            if (pos >= n) return;
            const bool single = d[pos++] != 0;
            uint32_t a, b;
            if (single) {
                if (pos + 3 > n) return;
                a = b = readU24(d + pos); pos += 3;
            } else {
                if (pos + 6 > n) return;
                a = readU24(d + pos); b = readU24(d + pos + 3); pos += 6;
            }
            int32_t span = seqDiff(b, a);
            if (span < 0 || span > kSendRing) continue;
            uint32_t s = a;
            for (int32_t k = 0; k <= span; ++k, s = (s + 1) & kSeqMask) {
                SentSlot& slot = sent_[s & (kSendRing - 1)];
                if (slot.seq != s || slot.state != 1) continue;
                if (isAck) {
                    slot.state = 2;
                    const uint32_t rtt = now32 - slot.t;
                    if (rtt < best) best = rtt;
                    inc(bucket(nowMs).outOk);
                } else {
                    slot.state = 3;
                    inc(bucket(nowMs).outLost);
                }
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

    // Datagrams we sent that were never ACK'd within the timeout count as lost.
    void sweep(uint64_t nowMs) {
        if (!haveSent_) return;
        if (seqDiff(lastSentSeq_, sweepSeq_) >= kSendRing) sweepSeq_ = (lastSentSeq_ - (kSendRing - 1)) & kSeqMask;
        const uint32_t now32 = (uint32_t)nowMs;
        const uint32_t timeout = (uint32_t)(ping_ * 4.f + 500.f) < 1000u ? 1000u : (uint32_t)(ping_ * 4.f + 500.f);
        for (int guard = 0; guard < kSendRing && seqDiff(lastSentSeq_, sweepSeq_) >= 0; ++guard) {
            SentSlot& slot = sent_[sweepSeq_ & (kSendRing - 1)];
            if (slot.seq == sweepSeq_ && slot.state == 1) {
                if (now32 - slot.t <= timeout) break;
                slot.state = 3;
                inc(bucket(nowMs).outLost);
            }
            sweepSeq_ = (sweepSeq_ + 1) & kSeqMask;
        }
    }

    SentSlot sent_[kSendRing];
    uint8_t bits_[kRecvRing / 8];
    Bucket buckets_[kBuckets];
    bool haveSent_, havePing_, haveIn_, valid_, everRecv_;
    uint32_t lastSentSeq_, sweepSeq_, highest_, accounted_;
    int runs_;
    float ping_, jitter_;
    uint64_t lastRecvMs_, lastSendMs_, sweepNow_ = 0;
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
    static constexpr int kPeers = 6;

    void onPacket(bool outgoing, const PeerKey& key, const uint8_t* d, size_t n, uint64_t nowMs) {
        if (classify(d, n) == Kind::Other) return;
        Slot* s = find(key);
        if (!s) {
            // Only start tracking a peer on a data datagram; stray ACK-looking noise is ignored.
            if (classify(d, n) != Kind::Data) return;
            s = allocate(key, nowMs);
        }
        s->activeMs = nowMs;
        if (outgoing) s->tracker.onSend(d, n, nowMs); else s->tracker.onRecv(d, n, nowMs);
    }

    Snapshot snapshot(uint64_t nowMs) {
        Slot* best = nullptr;
        for (Slot& s : slots_) {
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
