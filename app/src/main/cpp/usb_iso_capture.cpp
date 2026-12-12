#include <jni.h>
#include <linux/usbdevice_fs.h>
#include <sys/ioctl.h>
#include <fcntl.h>
#include <unistd.h>
#include <atomic>
#include <cerrno>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <unordered_map>
#include <vector>

namespace {

struct IsoSlot {
    usbdevfs_urb* urb = nullptr;
    bool submitted = false;
};

struct IsoStream {
    int fd = -1;
    unsigned char endpoint = 0;
    int maxPacketSize = 0;
    int packetsPerUrb = 0;
    int urbCount = 0;
    std::vector<IsoSlot> slots;
    std::mutex submitMutex;
    std::atomic<bool> cancelled{false};

    ~IsoStream() {
        for (IsoSlot& slot : slots) {
            if (slot.urb != nullptr) {
                std::free(slot.urb->buffer);
                std::free(slot.urb);
                slot.urb = nullptr;
            }
        }
        if (fd >= 0) {
            close(fd);
            fd = -1;
        }
    }
};

std::mutex gStreamsMutex;
std::unordered_map<jlong, std::shared_ptr<IsoStream>> gStreams;
jlong gNextHandle = 1;

std::shared_ptr<IsoStream> findStream(jlong handle) {
    std::lock_guard<std::mutex> lock(gStreamsMutex);
    auto it = gStreams.find(handle);
    return it == gStreams.end() ? nullptr : it->second;
}

void discardAll(const std::shared_ptr<IsoStream>& stream) {
    if (!stream || stream->fd < 0) return;

    std::lock_guard<std::mutex> lock(stream->submitMutex);
    stream->cancelled.store(true, std::memory_order_release);
    for (IsoSlot& slot : stream->slots) {
        if (slot.urb != nullptr && slot.submitted) {
            if (ioctl(stream->fd, USBDEVFS_DISCARDURB, slot.urb) != 0 &&
                    errno != EINVAL && errno != ENOENT && errno != ENODEV) {
                // Continue cancelling the remaining requests during teardown.
            }
        }
    }
}

// Called only when no Java reader thread is running. Every successfully submitted URB must be
// reaped before its memory is freed, even when cancellation has just completed it.
void drainCompleted(const std::shared_ptr<IsoStream>& stream) {
    if (!stream || stream->fd < 0) return;
    for (;;) {
        int pending = 0;
        {
            std::lock_guard<std::mutex> lock(stream->submitMutex);
            for (const IsoSlot& slot : stream->slots)
                if (slot.submitted) ++pending;
        }
        if (pending == 0) return;

        usbdevfs_urb* completed = nullptr;
        int result;
        do {
            result = ioctl(stream->fd, USBDEVFS_REAPURB, &completed);
        } while (result != 0 && errno == EINTR);

        if (result != 0 || completed == nullptr) return;

        const int index = static_cast<int>(
                reinterpret_cast<intptr_t>(completed->usercontext));
        if (index >= 0 && index < stream->urbCount) {
            std::lock_guard<std::mutex> lock(stream->submitMutex);
            stream->slots[static_cast<size_t>(index)].submitted = false;
        }
    }
}

bool submitSlot(const std::shared_ptr<IsoStream>& stream, IsoSlot& slot) {
    usbdevfs_urb* urb = slot.urb;
    if (urb == nullptr) return false;

    urb->status = -1;
    urb->actual_length = 0;
    for (int i = 0; i < stream->packetsPerUrb; ++i) {
        urb->iso_frame_desc[i].status = 0;
        urb->iso_frame_desc[i].actual_length = 0;
        urb->iso_frame_desc[i].length = static_cast<unsigned int>(stream->maxPacketSize);
    }

    if (ioctl(stream->fd, USBDEVFS_SUBMITURB, urb) != 0) return false;
    slot.submitted = true;
    return true;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_xdsopl_robot36_UsbIsoCapture_nativeOpen(
        JNIEnv*, jobject, jint sourceFd, jint endpointAddress,
        jint maxPacketSize, jint packetsPerUrb, jint urbCount) {
    if (sourceFd < 0 || endpointAddress < 0 || endpointAddress > 0xFF ||
            maxPacketSize <= 0 || maxPacketSize > 1024 ||
            packetsPerUrb <= 0 || packetsPerUrb > 64 ||
            urbCount <= 0 || urbCount > 32) {
        return 0;
    }

    auto stream = std::make_shared<IsoStream>();
    stream->fd = fcntl(sourceFd, F_DUPFD_CLOEXEC, 0);
    if (stream->fd < 0) return 0;

    stream->endpoint = static_cast<unsigned char>(endpointAddress);
    stream->maxPacketSize = maxPacketSize;
    stream->packetsPerUrb = packetsPerUrb;
    stream->urbCount = urbCount;
    stream->slots.resize(static_cast<size_t>(urbCount));

    const size_t bufferLength = static_cast<size_t>(maxPacketSize) *
            static_cast<size_t>(packetsPerUrb);
    const size_t urbLength = sizeof(usbdevfs_urb) +
            sizeof(usbdevfs_iso_packet_desc) * static_cast<size_t>(packetsPerUrb);

    for (int slotIndex = 0; slotIndex < urbCount; ++slotIndex) {
        auto* urb = static_cast<usbdevfs_urb*>(std::calloc(1, urbLength));
        if (urb == nullptr) return 0;

        void* buffer = std::calloc(1, bufferLength);
        if (buffer == nullptr) {
            std::free(urb);
            return 0;
        }

        urb->type = USBDEVFS_URB_TYPE_ISO;
        urb->endpoint = stream->endpoint;
        urb->flags = USBDEVFS_URB_ISO_ASAP;
        urb->buffer = buffer;
        urb->buffer_length = static_cast<int>(bufferLength);
        urb->number_of_packets = packetsPerUrb;
        urb->usercontext = reinterpret_cast<void*>(static_cast<intptr_t>(slotIndex));

        for (int packet = 0; packet < packetsPerUrb; ++packet) {
            urb->iso_frame_desc[packet].length =
                    static_cast<unsigned int>(maxPacketSize);
        }

        stream->slots[static_cast<size_t>(slotIndex)].urb = urb;
    }

    for (IsoSlot& slot : stream->slots) {
        if (!submitSlot(stream, slot)) {
            discardAll(stream);
            drainCompleted(stream);
            return 0;
        }
    }

    jlong handle;
    {
        std::lock_guard<std::mutex> lock(gStreamsMutex);
        handle = gNextHandle++;
        gStreams.emplace(handle, stream);
    }
    return handle;
}

extern "C" JNIEXPORT jint JNICALL
Java_xdsopl_robot36_UsbIsoCapture_nativeRead(
        JNIEnv* env, jobject, jlong handle, jbyteArray destination) {
    auto stream = findStream(handle);
    if (!stream || destination == nullptr) return -1;

    const jsize destinationLength = env->GetArrayLength(destination);
    if (destinationLength <= 0) return -1;

    usbdevfs_urb* completed = nullptr;
    int reapResult;
    do {
        reapResult = ioctl(stream->fd, USBDEVFS_REAPURB, &completed);
    } while (reapResult != 0 && errno == EINTR &&
             !stream->cancelled.load(std::memory_order_acquire));

    if (reapResult != 0 || completed == nullptr) {
        return stream->cancelled.load(std::memory_order_acquire) ? -2 : -1;
    }

    const int slotIndex = static_cast<int>(
            reinterpret_cast<intptr_t>(completed->usercontext));
    if (slotIndex < 0 || slotIndex >= stream->urbCount) return -1;
    {
        std::lock_guard<std::mutex> lock(stream->submitMutex);
        stream->slots[static_cast<size_t>(slotIndex)].submitted = false;
    }

    std::vector<jbyte> received(static_cast<size_t>(destinationLength));
    int written = 0;

    if (completed->status != -ENODEV && completed->status != -ESHUTDOWN) {
        auto* source = static_cast<const uint8_t*>(completed->buffer);
        for (int packet = 0; packet < stream->packetsPerUrb; ++packet) {
            const usbdevfs_iso_packet_desc& frame = completed->iso_frame_desc[packet];
            if (frame.status != 0 || frame.actual_length == 0) continue;

            // usbdevfs_iso_packet_desc has no offset field. The kernel lays each
            // packet into a fixed-size slot in the URB buffer.
            const unsigned int offset = static_cast<unsigned int>(
                    packet * stream->maxPacketSize);
            const unsigned int length = frame.actual_length;
            const unsigned int bufferLength = static_cast<unsigned int>(
                    stream->maxPacketSize * stream->packetsPerUrb);
            if (offset > bufferLength || length > bufferLength - offset) continue;

            const int remaining = destinationLength - written;
            if (remaining <= 0) break;
            const int copyLength = static_cast<int>(
                    length < static_cast<unsigned int>(remaining)
                    ? length : static_cast<unsigned int>(remaining));
            std::memcpy(received.data() + written, source + offset,
                    static_cast<size_t>(copyLength));
            written += copyLength;
        }
    }

    if (written > 0) {
        env->SetByteArrayRegion(destination, 0, written, received.data());
    }

    {
        std::lock_guard<std::mutex> lock(stream->submitMutex);
        if (!stream->cancelled.load(std::memory_order_acquire) &&
                completed->status != -ENODEV && completed->status != -ESHUTDOWN) {
            IsoSlot& slot = stream->slots[static_cast<size_t>(slotIndex)];
            if (!submitSlot(stream, slot)) {
                stream->cancelled.store(true, std::memory_order_release);
                return -1;
            }
        } else if (completed->status == -ENODEV || completed->status == -ESHUTDOWN) {
            stream->cancelled.store(true, std::memory_order_release);
            return -1;
        }
    }

    return written;
}

extern "C" JNIEXPORT void JNICALL
Java_xdsopl_robot36_UsbIsoCapture_nativeCancel(
        JNIEnv*, jobject, jlong handle) {
    discardAll(findStream(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_xdsopl_robot36_UsbIsoCapture_nativeClose(
        JNIEnv*, jobject, jlong handle) {
    std::shared_ptr<IsoStream> stream;
    {
        std::lock_guard<std::mutex> lock(gStreamsMutex);
        auto it = gStreams.find(handle);
        if (it == gStreams.end()) return;
        stream = it->second;
        gStreams.erase(it);
    }
    discardAll(stream);
    drainCompleted(stream);
}
