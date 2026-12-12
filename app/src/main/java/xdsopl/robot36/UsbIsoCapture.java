package xdsopl.robot36;

/**
 * Small JNI wrapper around the USB isochronous input transport.
 * Keep the UsbDeviceConnection open until this stream is closed.
 */
final class UsbIsoCapture {
    static {
        System.loadLibrary("robot36usb");
    }

    private long handle;

    boolean open(int fileDescriptor, int endpointAddress, int maxPacketSize,
                 int packetsPerUrb, int urbCount) {
        close();
        handle = nativeOpen(fileDescriptor, endpointAddress, maxPacketSize,
                packetsPerUrb, urbCount);
        return handle != 0;
    }

    int read(byte[] destination) {
        long current = handle;
        if (current == 0 || destination == null) return -1;
        return nativeRead(current, destination);
    }

    void cancel() {
        long current = handle;
        if (current != 0) nativeCancel(current);
    }

    void close() {
        long current = handle;
        handle = 0;
        if (current != 0) {
            nativeCancel(current);
            nativeClose(current);
        }
    }

    private native long nativeOpen(int fileDescriptor, int endpointAddress,
                                   int maxPacketSize, int packetsPerUrb, int urbCount);
    private native int nativeRead(long handle, byte[] destination);
    private native void nativeCancel(long handle);
    private native void nativeClose(long handle);
}
