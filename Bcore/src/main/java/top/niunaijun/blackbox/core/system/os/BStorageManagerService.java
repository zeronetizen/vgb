package top.niunaijun.blackbox.core.system.os;

import android.net.Uri;
import android.os.Process;
import android.os.RemoteException;
import android.os.storage.StorageVolume;

import java.io.File;

import black.android.os.storage.BRStorageManager;
import black.android.os.storage.BRStorageVolume;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.core.env.LogicalPaths;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.core.system.ISystemService;
import top.niunaijun.blackbox.core.system.user.BUserHandle;
import top.niunaijun.blackbox.fake.provider.FileProvider;
import top.niunaijun.blackbox.proxy.ProxyManifest;
import top.niunaijun.blackbox.utils.compat.BuildCompat;


public class BStorageManagerService extends IBStorageManagerService.Stub implements ISystemService {
    private static final BStorageManagerService sService = new BStorageManagerService();

    public static BStorageManagerService get() {
        return sService;
    }

    public BStorageManagerService() {
    }

    @Override
    public StorageVolume[] getVolumeList(int uid, String packageName, int flags, int userId) throws RemoteException {
        if (BRStorageManager.get().getVolumeList(0, 0) == null) {
            return null;
        }
        try {
            StorageVolume[] storageVolumes = BRStorageManager.get().getVolumeList(BUserHandle.getUserId(Process.myUid()), 0);
            if (storageVolumes == null)
                return null;
            for (StorageVolume storageVolume : storageVolumes) {
                // Volume path answer uses the logical storage root shape;
                // file access under it is redirected to the real root.
                BRStorageVolume.get(storageVolume)._set_mPath(LogicalPaths.externalRoot(userId));
                if (BuildCompat.isPie()) {
                    BRStorageVolume.get(storageVolume)._set_mInternalPath(LogicalPaths.externalRoot(userId));
                }
            }
            Slog.d("BStorageManagerService", "volume list answer root="
                    + LogicalPaths.externalRoot(userId) + " user=" + userId);
            return storageVolumes;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    @Override
    public Uri getUriForFile(String file) throws RemoteException {
        // Guests hand over logical directory paths; translate back to the
        // real file before building the provider uri.
        String real = file;
        if (file != null) {
            String pkg = null;
            int userId = 0;
            String[] parts = file.split("/");
            // /data/user/<user>/<pkg>/... or /data/data/<pkg>/...
            if (parts.length > 4 && "data".equals(parts[1]) && "user".equals(parts[2])) {
                try { userId = Integer.parseInt(parts[3]); } catch (NumberFormatException ignored) {}
                pkg = parts[4];
            } else if (parts.length > 3 && "data".equals(parts[1]) && "data".equals(parts[2])) {
                pkg = parts[3];
            }
            real = LogicalPaths.toReal(file, pkg, userId);
            if (!real.equals(file)) {
                Slog.d("BStorageManagerService", "getUriForFile path translated for " + pkg);
            }
        }
        return FileProvider.getUriForFile(BlackBoxCore.getContext(), ProxyManifest.getProxyFileProvider(), new File(real));
    }

    @Override
    public void systemReady() {

    }
}
