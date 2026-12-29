package com.dhuelin.dev.watchguru.security.apple;

import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/** Reads the contents of a .p8 file, the form Apple hands out every key in. */
public final class ApplePrivateKey {

    /** The length of a P-256 field element: Apple's keys are on that curve. */
    private static final int P256_BITS = 256;

    private ApplePrivateKey() {
    }

    /**
     * @param text the file as it is, or with its line breaks written as
     *             {@code \\n}, as a secret in one line has them
     * @throws GeneralSecurityException or IllegalArgumentException for
     *         anything else. Neither message is known never to quote its
     *         input, so log the type only
     */
    public static ECPrivateKey read(String text) throws GeneralSecurityException {
        String base64 = text
                .replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "")
                .replace("\\n", "")
                .replaceAll("\\s", "");
        ECPrivateKey key = (ECPrivateKey) KeyFactory.getInstance("EC")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
        if (key.getParams().getCurve().getField().getFieldSize() != P256_BITS) {
            throw new GeneralSecurityException("not a P-256 key");
        }
        return key;
    }
}
