package t.b;
import android.app.Activity; import android.content.*; import android.os.*; import android.util.Log; import java.util.concurrent.Executor;
public class Main extends Activity {
    static final int AUTO = Context.BIND_AUTO_CREATE, IMP = Context.BIND_IMPORTANT;
    static final String[] NAMES = {"a_important", "b_auto_important", "c_then_dummy", "d_then_group", "e_with_activity", "f_new_main", "g_quick", "h_foreground_service", "i_twice", "j_never_released"};
    Handler h; Executor ex;
    final ServiceConnection[] main = new ServiceConnection[NAMES.length], boost = new ServiceConnection[NAMES.length];
    static ServiceConnection conn() { return new ServiceConnection() {
        public void onServiceConnected(ComponentName n, IBinder b) {} public void onServiceDisconnected(ComponentName n) {} }; }
    ServiceConnection bind(int i, int flags) { ServiceConnection c = conn(); bind(i, flags, c); return c; }
    void bind(int i, int flags, ServiceConnection c) {
        boolean ok = getApplicationContext().bindIsolatedService(new Intent(this, Helper.class), flags, NAMES[i], ex, c);
        if (!ok) Log.i("BT", "bind failed " + NAMES[i]);
    }
    void unbind(ServiceConnection c) { getApplicationContext().unbindService(c); }
    void raise(int i) {
        switch (i) {
        case 0: bind(i, IMP); break;
        case 1: bind(i, AUTO | IMP); break;
        case 2: { bind(i, IMP); ServiceConnection d = bind(i, AUTO); h.postDelayed(() -> unbind(d), 200); break; }
        case 3: { ServiceConnection c = bind(i, IMP); getApplicationContext().updateServiceGroup(c, 1, 1); break; }
        case 4: { bindIsolatedService(new Intent(this, Helper.class), IMP | Context.BIND_ADJUST_WITH_ACTIVITY, NAMES[i], ex, conn()); break; }
        case 5: { ServiceConnection old = main[i]; main[i] = bind(i, AUTO | IMP); unbind(old); break; }
        case 6: break;
        case 7: bind(i, IMP | Context.BIND_FOREGROUND_SERVICE | Context.BIND_INCLUDE_CAPABILITIES); break;
        case 8: { ServiceConnection c = bind(i, IMP); h.postDelayed(() -> { unbind(c); bind(i, IMP); }, 500); break; }
        }
    }
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        HandlerThread t = new HandlerThread("p"); t.start(); h = new Handler(t.getLooper()); ex = r -> h.post(r);
        h.post(() -> { for (int i = 0; i < NAMES.length; i++) { main[i] = bind(i, AUTO); boost[i] = bind(i, IMP); } });
        h.postDelayed(() -> { Log.i("BT", "release"); for (int i = 0; i < NAMES.length - 1; i++) { unbind(boost[i]); if (i == 6) bind(i, IMP); } }, 20000);
        h.postDelayed(() -> { Log.i("BT", "raise"); for (int i = 0; i < NAMES.length; i++) raise(i); }, 40000);
    }
}
