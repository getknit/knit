import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothServerSocket;

/**
 * The good-neighbour check's positive control: opens and closes LE L2CAP listeners, as 2.13.0–2.14.0's blinding
 * did. On Android 10 each close leaks a slot, so the neighbour check must fail after it; on 11 it must not.
 * args: count, pause in ms between them. Prints how many the stack refused.
 */
public class Churn {
    public static void main(String[] a) throws Exception {
        android.os.Looper.prepareMainLooper();
        BluetoothAdapter ad = BluetoothAdapter.getDefaultAdapter();
        int n = Integer.parseInt(a[0]), gap = Integer.parseInt(a[1]), ok = 0, bad = 0, first = -1;
        for (int i = 0; i < n; i++) {
            try {
                BluetoothServerSocket s = ad.listenUsingInsecureL2capChannel();
                ok++;
                s.close();
            } catch (Throwable e) {
                bad++;
                if (first < 0) {
                    first = i + 1;
                    System.out.println("churn first refusal at " + first + ": " + e);
                }
            }
            Thread.sleep(gap);
        }
        System.out.println("churn opened " + ok + ", refused " + bad);
        System.exit(0);
    }
}
