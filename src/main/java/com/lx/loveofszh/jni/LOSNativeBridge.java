package com.lx.loveofszh.jni;

import com.lx.loveofszh.service.LOSEarlyWindowProvider;
import com.lx.loveofszh.service.TransformService;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;


public final class LOSNativeBridge {

    private static volatile boolean dllLoaded = false;


    public static native byte[] nativeDecrypt(String className, byte[] encrypted);


    public static synchronized boolean ensureLoaded() {
        if (dllLoaded) return true;
        synchronized (System.getProperties()) {
            String sharedPath = System.getProperty("los.native.loaded.path");
            if (sharedPath != null && !sharedPath.isEmpty()) return false;


            if (TransformService.isDllLoaded() || LOSEarlyWindowProvider.kgDllEarlyLoaded) {
                dllLoaded = true;
                return true;
            }
            try {
                String dllName = "los_klass_guard_x64.dll";
                Path tempDll = Files.createTempFile("los_klass_guard", ".dll");
                try (InputStream is = LOSNativeBridge.class.getClassLoader().getResourceAsStream(dllName)) {
                    if (is != null) {
                        Files.copy(is, tempDll, StandardCopyOption.REPLACE_EXISTING);
                    } else {
                        Path devPath = Paths.get("src", "main", "native", dllName);
                        if (Files.exists(devPath)) {
                            Files.copy(devPath, tempDll, StandardCopyOption.REPLACE_EXISTING);
                        } else {
                            return false;
                        }
                    }
                }
                System.load(tempDll.toAbsolutePath().toString());
                System.setProperty("los.native.loaded.path", tempDll.toAbsolutePath().toString());
                tempDll.toFile().deleteOnExit();
                dllLoaded = true;
                return true;
            } catch (Throwable t) {
                return false;
            }
        }
    }

    public static boolean isLoaded() {
        return dllLoaded;
    }

    public static void markLoaded() {
        dllLoaded = true;
    }
}
