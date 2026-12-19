package top.niunaijun.blackbox.modtest;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/** Plain landing screen; the module entry does the real work. */
public class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView tv = new TextView(this);
        tv.setText("Module Test\nImport this package from the body "
                + "module store; scope: top.niunaijun.blackbox.probe");
        setContentView(tv);
    }
}
