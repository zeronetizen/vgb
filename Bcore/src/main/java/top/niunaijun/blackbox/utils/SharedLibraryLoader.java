package top.niunaijun.blackbox.utils;

import java.io.File;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import dalvik.system.BaseDexClassLoader;
import dalvik.system.DexFile;

/**
 * Standard uses-library semantics for guest processes: shared
 * library jars named in ApplicationInfo.sharedLibraryFiles must
 * be visible to the guest class loader, the same way the
 * platform puts them on the app dex path for a native install.
 * The platform loader built for a space package does not always
 * carry them, so append any missing jar to the guest loader
 * before guest code runs.
 */
public final class SharedLibraryLoader {

    private static final String TAG = "SharedLibraryLoader";

    private SharedLibraryLoader() {
    }

    public static void append(ClassLoader loader, String[] files, File optimizedDir) {
        if (loader == null || files == null || files.length == 0) {
            return;
        }
        ClassLoader target = loader;
        while (target != null && !(target instanceof BaseDexClassLoader)) {
            target = target.getParent();
        }
        if (target == null) {
            Slog.w(TAG, "no dex loader in chain for shared libraries");
            return;
        }
        StringBuilder chain = new StringBuilder();
        for (ClassLoader c = loader; c != null; c = c.getParent()) {
            chain.append(c).append('\n');
        }
        String existing = chain.toString();
        List<String> missing = new ArrayList<>();
        for (String file : files) {
            if (file == null || file.isEmpty()) continue;
            if (!new File(file).exists()) {
                Slog.w(TAG, "shared library file absent: " + file);
                continue;
            }
            if (!existing.contains(file)) {
                missing.add(file);
            }
        }
        Slog.w(TAG, "shared libraries files="
                + java.util.Arrays.toString(files)
                + " missing=" + missing
                + " loader=" + target.getClass().getName());
        if (missing.isEmpty()) {
            return;
        }
        for (String file : missing) {
            if (addDexPath(target, file) || appendElement(target, file, optimizedDir)) {
                Slog.w(TAG, "shared library on guest dex path: " + file);
            } else {
                Slog.w(TAG, "shared library append failed: " + file);
            }
        }
    }

    private static boolean addDexPath(ClassLoader loader, String file) {
        try {
            Method method = BaseDexClassLoader.class
                    .getDeclaredMethod("addDexPath", String.class);
            method.setAccessible(true);
            method.invoke(loader, file);
            return String.valueOf(loader).contains(file);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean appendElement(ClassLoader loader, String file, File optimizedDir) {
        try {
            Field pathListField = BaseDexClassLoader.class
                    .getDeclaredField("pathList");
            pathListField.setAccessible(true);
            Object pathList = pathListField.get(loader);
            Field elementsField = pathList.getClass()
                    .getDeclaredField("dexElements");
            elementsField.setAccessible(true);
            Object[] elements = (Object[]) elementsField.get(pathList);
            Class<?> elementClass = elements.getClass().getComponentType();
            File jar = new File(file);
            String optimized = null;
            if (optimizedDir != null) {
                optimizedDir.mkdirs();
                optimized = new File(optimizedDir,
                        jar.getName() + ".odex").getAbsolutePath();
            }
            DexFile dexFile = DexFile.loadDex(file, optimized, 0);
            Object element;
            try {
                element = elementClass.getConstructor(
                        File.class, boolean.class, File.class, DexFile.class)
                        .newInstance(jar, false, null, dexFile);
            } catch (NoSuchMethodException e) {
                element = elementClass.getConstructor(
                        DexFile.class, File.class)
                        .newInstance(dexFile, jar);
            }
            Object[] grown = (Object[]) Array.newInstance(
                    elementClass, elements.length + 1);
            System.arraycopy(elements, 0, grown, 0, elements.length);
            grown[elements.length] = element;
            elementsField.set(pathList, grown);
            return true;
        } catch (Throwable t) {
            Slog.w(TAG, "dex element append failed " + file + ": " + t);
            return false;
        }
    }
}
