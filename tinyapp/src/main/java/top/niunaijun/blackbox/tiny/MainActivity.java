package top.niunaijun.blackbox.tiny;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView tv = new TextView(this);
        tv.setText("tiny guest running pkg=" + getPackageName());
        tv.setTextSize(20);
        setContentView(tv);
        Log.i("TinyGuest", "started pkg=" + getPackageName()
                + " uid=" + android.os.Process.myUid());
    }
}
