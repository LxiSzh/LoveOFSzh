package com.lx.loveofszh.jni;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URL;
import java.util.Set;


public final class LosResDec {

    private LosResDec() {
    }


    private static native byte[] dec(String internalName, byte[] enc);

    private static final StackWalker WALKER =
            StackWalker.getInstance(Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE));


    public static InputStream openDecrypted(ClassLoader cl, String name) {
        if (cl == null || name == null) return null;


        try {
            Class<?> caller = WALKER.getCallerClass();
            if (caller == null || !"java.lang.ClassLoader".equals(caller.getName())) return null;
        } catch (Throwable t) {
            return null;
        }
        try {
            URL url = cl.getResource(name);
            if (url == null) return null;
            byte[] enc;
            try (InputStream is = url.openStream()) {
                if (is == null) return null;
                enc = is.readAllBytes();
            }
            String internal = name.substring(0, name.length() - 6);
            byte[] out = dec(internal, enc);
            if (out != null && out.length >= 4
                    && (out[0] & 0xFF) == 0xCA && (out[1] & 0xFF) == 0xFE
                    && (out[2] & 0xFF) == 0xBA && (out[3] & 0xFF) == 0xBE) {
                return new ByteArrayInputStream(out);
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }
}
