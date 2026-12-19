package top.niunaijun.blackbox.probe;

import android.app.Application;
import android.content.Context;
import android.util.Log;


/** Custom Application that also acts as the Coil singleton factory,
 *  mirroring apps that register custom fetchers that way. */
public class ProbeApp extends Application
        implements coil3.SingletonImageLoader.Factory {
    public static volatile int onCreateCount;
    public static volatile int factoryCount;

    @Override
    public void onCreate() {
        super.onCreate();
        onCreateCount++;
        Log.d("ProbeResult", "dbg ProbeApp onCreate count=" + onCreateCount);
    }

    @Override
    public coil3.ImageLoader newImageLoader(Context context) {
        factoryCount++;
        Log.d("ProbeResult", "dbg ProbeApp newImageLoader count=" + factoryCount
                + " ctx=" + context.getClass().getName());
        return new coil3.ImageLoader.Builder(context).build();
    }
}
