package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.net.wifi.WifiInfo;
import android.util.Log;

import java.lang.reflect.Method;

import black.android.net.wifi.BRIWifiManagerStub;
import black.android.net.wifi.BRWifiInfo;
import black.android.net.wifi.BRWifiSsid;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;


public class IWifiManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IWifiManagerProxy";

    public IWifiManagerProxy() {
        super(BRServiceManager.get().getService(Context.WIFI_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIWifiManagerStub.get().asInterface(BRServiceManager.get().getService(Context.WIFI_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.WIFI_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @ProxyMethod("getConnectionInfo")
    public static class GetConnectionInfo extends MethodHook {

        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            WifiInfo wifiInfo = (WifiInfo) method.invoke(who, args);
            if (wifiInfo == null) {
                return null;
            }
            // Device info answer surface: connection fields must agree with
            // the wifi switch state. Follow the host state as one set:
            // enabled -> host connection info as-is; disabled -> no ssid,
            // no bssid, rssi/link speed unknown, no network id.
            boolean enabled = isWifiEnabled(who);
            if (!enabled) {
                BRWifiInfo.get(wifiInfo)._set_mWifiSsid(null);
                BRWifiInfo.get(wifiInfo)._set_mSSID(null);
                BRWifiInfo.get(wifiInfo)._set_mBSSID(null);
                BRWifiInfo.get(wifiInfo)._set_mRssi(-127);
                BRWifiInfo.get(wifiInfo)._set_mLinkSpeed(-1);
                BRWifiInfo.get(wifiInfo)._set_mNetworkId(-1);
                BRWifiInfo.get(wifiInfo)._set_mFrequency(-1);
            }
            Log.d(TAG, "wifi connection info: enabled=" + enabled
                    + " ssidPresent=" + (wifiInfo.getSSID() != null
                    && !"<unknown ssid>".equals(wifiInfo.getSSID()))
                    + " rssi=" + wifiInfo.getRssi());
            return wifiInfo;
        }

        private boolean isWifiEnabled(Object who) {
            try {
                Method m = who.getClass().getMethod("isWifiEnabled");
                Object r = m.invoke(who);
                return r instanceof Boolean && (Boolean) r;
            } catch (Throwable t) {
                // Older signatures take a package name argument.
                try {
                    Method m = who.getClass().getMethod("isWifiEnabled", String.class);
                    Object r = m.invoke(who, top.niunaijun.blackbox.BlackBoxCore.getHostPkg());
                    return r instanceof Boolean && (Boolean) r;
                } catch (Throwable ignored) {
                    return false;
                }
            }
        }

        public static String intIP2StringIP(int ip) {
            return (ip & 0xFF) + "." +
                    ((ip >> 8) & 0xFF) + "." +
                    ((ip >> 16) & 0xFF) + "." +
                    (ip >> 24 & 0xFF);
        }

        public static int ip2Int(String ipString) {
            
            String[] ipSlices = ipString.split("\\.");
            int rs = 0;
            for (int i = 0; i < ipSlices.length; i++) {
                
                int intSlice = Integer.parseInt(ipSlices[i]) << 8 * i;
                
                rs = rs | intSlice;
            }
            return rs;
        }
    }
}
