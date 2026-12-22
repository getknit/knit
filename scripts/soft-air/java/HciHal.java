import android.os.HwBinder;
import android.os.HwBlob;
import android.os.HwParcel;
import android.os.IHwBinder;
import android.os.RemoteException;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * android.hardware.bluetooth@1.0 (or @1.1) ::IBluetoothHci/default as a plain app_process: H4 over TCP to soft-air.py
 * on the host. Android 10's emulator image ships Bluetooth.apk and libbluetooth but no HAL at all; Android 11's ships
 * one bound to the emulator's own virtual controller, which this one replaces. args: host port [1.0|1.1].
 *
 * It serves one stack at a time. A stack that starts before the guest's network is up aborts and starts again, so
 * several initialize calls can be waiting for the air at once: each takes over from the one before, whose wait ends
 * and whose socket is closed here, never left for the garbage collector to close in the middle of a run.
 */
public class HciHal extends HwBinder {
    static final String IFACE = "android.hardware.bluetooth@1.0::IBluetoothHci";
    static final String IFACE11 = "android.hardware.bluetooth@1.1::IBluetoothHci";
    static final String CB = "android.hardware.bluetooth@1.0::IBluetoothHciCallbacks";
    static final String BASE = "android.hidl.base@1.0::IBase";
    // HIDL's reserved IBase transactions: interfaceChain, interfaceDescriptor, ping.
    static final int INTERFACE_CHAIN = 256067662, INTERFACE_DESCRIPTOR = 256136003, PING = 256921159;
    static String host;
    static int port;
    static boolean v11;
    final Object dialling = new Object();
    // Guarded by this: the initialize now served, and its connection.
    int turn;
    Socket sock;
    OutputStream out;

    static void log(String s) {
        System.out.println(System.currentTimeMillis() + " " + s);
        System.out.flush();
    }

    public static void main(String[] a) throws Exception {
        host = a[0];
        port = Integer.parseInt(a[1]);
        v11 = a.length > 2 && a[2].equals("1.1");
        HwBinder.configureRpcThreadpool(2, true);
        new HciHal().registerService("default");
        log("registered " + (v11 ? IFACE11 : IFACE));
        HwBinder.joinRpcThreadpool();
    }

    /** Ends whatever was served before and returns the new turn. */
    synchronized int takeOver() {
        try { if (sock != null) sock.close(); } catch (IOException ignored) { }
        sock = null;
        out = null;
        return ++turn;
    }

    synchronized boolean superseded(int mine) {
        return mine != turn;
    }

    /**
     * The stack can ask before the guest's network is up (ENETUNREACH to 10.0.2.2): keep trying for 30 s. Null once a
     * later initialize took over. One dial at a time, so the air's newest connection is always the newest stack's.
     */
    Socket connect(int mine) throws IOException {
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (true) {
            synchronized (dialling) {
                if (superseded(mine)) return null;
                Socket s = new Socket();
                try {
                    s.connect(new InetSocketAddress(host, port), 2000);
                    s.setTcpNoDelay(true);
                    synchronized (this) {
                        if (mine == turn) {
                            out = s.getOutputStream();
                            sock = s;
                            return s;
                        }
                    }
                    s.close();
                    return null;
                } catch (IOException e) {
                    s.close();
                    if (System.nanoTime() > deadline) throw e;
                }
            }
            try { Thread.sleep(500); } catch (InterruptedException e) { throw new IOException(e); }
        }
    }

    /** One stack's connection from its initialize to its end, on its own thread. */
    void serve(int mine, IHwBinder cb) {
        Socket s = null;
        try {
            s = connect(mine);
            if (s == null) {
                log("initialize superseded");
                return;
            }
        } catch (IOException e) {
            log("connect failed: " + e);
        }
        int status = s == null ? 1 : 0;
        log("initialize status=" + status);
        try { initialized(cb, status); } catch (Exception e) { log("callback: " + e); }
        if (s != null) pump(s, cb);
    }

    static byte[] vec(HwParcel p) {
        HwBlob b = p.readBuffer(16);
        int n = b.getInt32(8);
        HwBlob c = p.readEmbeddedBuffer(n, b.handle(), 0, true);
        byte[] r = new byte[n];
        c.copyToInt8Array(0, r, n);
        return r;
    }

    static void call(IHwBinder cb, int code, HwParcel q) throws RemoteException {
        HwParcel r = new HwParcel();
        try {
            cb.transact(code, q, r, 0);
            r.verifySuccess();
            q.releaseTemporaryStorage();
        } finally {
            r.release();
        }
    }

    /** IBluetoothHciCallbacks: 2 hciEventReceived, 3 aclDataReceived, 4 scoDataReceived. */
    static void up(IHwBinder cb, int code, byte[] d) throws RemoteException {
        HwParcel q = new HwParcel();
        q.writeInterfaceToken(CB);
        HwBlob b = new HwBlob(16);
        b.putInt32(8, d.length);
        b.putBool(12, false);
        HwBlob c = new HwBlob(d.length);
        c.putInt8Array(0, d);
        b.putBlob(0, c);
        q.writeBuffer(b);
        call(cb, code, q);
    }

    static void initialized(IHwBinder cb, int status) throws RemoteException {
        HwParcel q = new HwParcel();
        q.writeInterfaceToken(CB);
        q.writeInt32(status);
        call(cb, 1, q);
    }

    static void pump(Socket s, IHwBinder cb) {
        try (s) {
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 65536));
            while (true) {
                int t = in.readUnsignedByte(); // H4: 2 ACL, 3 SCO, 4 event
                int hl = t == 4 ? 2 : t == 2 ? 4 : 3;
                byte[] h = new byte[hl];
                in.readFully(h);
                int n = t == 2 ? (h[2] & 255) | (h[3] & 255) << 8 : h[hl - 1] & 255;
                byte[] d = Arrays.copyOf(h, hl + n);
                in.readFully(d, hl, n);
                up(cb, t == 4 ? 2 : t == 2 ? 3 : 4, d);
            }
        } catch (Throwable e) {
            log("pump ended: " + e);
        }
    }

    synchronized void send(int type, byte[] d) {
        try {
            byte[] f = new byte[d.length + 1];
            f[0] = (byte) type;
            System.arraycopy(d, 0, f, 1, d.length);
            out.write(f);
            out.flush();
        } catch (Exception e) {
            log("send failed: " + e);
        }
    }

    @Override
    public void onTransact(int code, HwParcel req, HwParcel rep, int flags) throws RemoteException {
        switch (code) {
            case 1: // initialize
            case 6: { // 1.1's initialize_1_1, whose callback extends 1.0's
                req.enforceInterface(code == 1 ? IFACE : IFACE11);
                IHwBinder cb = req.readStrongBinder();
                int mine = takeOver();
                rep.writeStatus(0);
                rep.send();
                new Thread(() -> serve(mine, cb)).start();
                return;
            }
            case 2: // sendHciCommand
            case 3: // sendAclData
            case 4: { // sendScoData
                req.enforceInterface(IFACE);
                byte[] d = vec(req);
                send(code - 1, d);
                rep.writeStatus(0);
                rep.send();
                return;
            }
            case 5: { // close
                req.enforceInterface(IFACE);
                log("close");
                takeOver();
                rep.writeStatus(0);
                rep.send();
                return;
            }
            case INTERFACE_CHAIN: {
                req.enforceInterface(BASE);
                rep.writeStatus(0);
                rep.writeStringVector(new ArrayList<>(v11 ? Arrays.asList(IFACE11, IFACE, BASE) : Arrays.asList(IFACE, BASE)));
                rep.send();
                return;
            }
            case INTERFACE_DESCRIPTOR:
                req.enforceInterface(BASE);
                rep.writeStatus(0);
                rep.writeString(v11 ? IFACE11 : IFACE);
                rep.send();
                return;
            case PING:
                req.enforceInterface(BASE);
                rep.writeStatus(0);
                rep.send();
                return;
            default:
                log("unhandled transaction " + code);
                rep.writeStatus(0);
                rep.send();
        }
    }
}
