package t.b;
import android.app.Service; import android.content.Intent; import android.os.*; import android.util.Log;
public class Helper extends Service {
    static java.lang.Process child;
    @Override public IBinder onBind(Intent i) {
        if (child == null) try { child = new ProcessBuilder("/system/bin/sleep", "1000").start(); } catch (Exception e) { Log.i("BT", "no child: " + e); }
        return new Binder();
    }
}
