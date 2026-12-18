import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import java.util.UUID;

/**
 * Can an app that is not Knit still use Bluetooth? Runs as app_process, outside Knit's process: opens an LE L2CAP
 * listener, an RFCOMM listener, and connects RFCOMM to soft-air.py's neighbour, sending 256 KiB it acks with one byte.
 * GitHub #70 broke the first and the last (Android 10 leaked a listener slot per closed LE listener). Last line:
 *   NEIGHBOUR le_listen=ok|FAIL rfcomm_listen=ok|FAIL rfcomm_connect=ok|FAIL
 * args: neighbour address, RFCOMM channel.
 */
public class Neighbour {
    public static void main(String[] a) throws Exception {
        android.os.Looper.prepareMainLooper();
        BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
        String le = "FAIL", rl = "FAIL", rc = "FAIL";
        try {
            BluetoothServerSocket s = ad.listenUsingInsecureL2capChannel();
            le = "ok";
            s.close();
        } catch (Throwable e) {
            System.out.println("le listen: " + e);
        }
        try {
            BluetoothServerSocket s = ad.listenUsingInsecureRfcommWithServiceRecord("neighbour", UUID.randomUUID());
            rl = "ok";
            s.close();
        } catch (Throwable e) {
            System.out.println("rfcomm listen: " + e);
        }
        BluetoothDevice d = ad.getRemoteDevice(a[0]);
        BluetoothSocket c = (BluetoothSocket) BluetoothDevice.class.getMethod("createInsecureRfcommSocket", int.class)
                .invoke(d, Integer.parseInt(a[1]));
        long t = System.nanoTime();
        try {
            c.connect();
            long up = System.nanoTime();
            byte[] b = new byte[4096];
            for (int i = 0; i < 64; i++) c.getOutputStream().write(b);
            int r = c.getInputStream().read();
            if (r == 1) rc = "ok";
            System.out.println("rfcomm connect in " + (up - t) / 1000000 + " ms, 256 KiB acked in "
                    + (System.nanoTime() - up) / 1000000 + " ms");
        } catch (Throwable e) {
            System.out.println("rfcomm connect after " + (System.nanoTime() - t) / 1000000 + " ms: " + e);
        }
        try { c.close(); } catch (Throwable ignored) { }
        System.out.println("NEIGHBOUR le_listen=" + le + " rfcomm_listen=" + rl + " rfcomm_connect=" + rc);
        System.exit(0);
    }
}
