package io.github.zansatsu0.carplay;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.crypto.Cipher;

/**
 * Clean-room bridge to Honda MY16ADA's soldered Apple MFi 2.0C authentication
 * coprocessor on /dev/i2c-2 @ slave 0x10 via assets/mfi_i2c_helper.
 *
 * Respects Chainfire SuperSU interactive approval with a bounded watchdog timeout
 * so an un-approved root prompt never blocks the app or service.
 */
public final class MfiAuthBridge {

    private static final String TAG = "CarPlay-Gate";
    private static final String ASSET_NAME = "mfi_i2c_helper";

    public enum Status {
        NOT_RUN,
        PASS,
        AWAITING_SUPERSU,
        SUPERSU_DENIED,
        HELPER_ERROR,
        I2C_ERROR
    }

    public static final class ProbeResult {
        public Status status = Status.NOT_RUN;
        public String summary = "Not probed yet (requires 1-time SuperSU Grant)";
        public String helperVersion = "";
        public String infoLine = "";
        public String subjectDn = "";
        public String issuerDn = "";
        public String serialHex = "";
        public String validity = "";
        public int rsaBits = 0;
        public final List<String> extensionLines = new ArrayList<String>();
        public boolean signatureVerified = false;
        public String signatureScheme = "";
        public byte[] certificateDer;
        public String rawOutput = "";
    }

    private MfiAuthBridge() {}

    public static File stageHelperBinary(Context context) throws Exception {
        File filesDir = context.getFilesDir();
        if (!filesDir.exists()) {
            filesDir.mkdirs();
        }
        filesDir.setReadable(true, false);
        filesDir.setExecutable(true, false);
        File parent = filesDir.getParentFile();
        if (parent != null) {
            parent.setExecutable(true, false);
        }

        File out = new File(filesDir, ASSET_NAME);
        InputStream in = context.getAssets().open(ASSET_NAME);
        try {
            FileOutputStream fos = new FileOutputStream(out);
            try {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                }
            } finally {
                fos.close();
            }
        } finally {
            in.close();
        }
        out.setReadable(true, false);
        out.setExecutable(true, false);
        return out;
    }

    public static String checkHelperNonRoot(Context context) {
        try {
            File bin = stageHelperBinary(context);
            ExecOut out = runBounded(new String[]{bin.getAbsolutePath(), "-v"}, 2500L);
            if (!out.timedOut && out.exitCode == 0 && out.stdout.contains("MFI_HELPER_OK")) {
                return out.stdout.trim();
            }
            return "ERR exit=" + out.exitCode + " out=" + out.stdout.trim();
        } catch (Throwable t) {
            return "ERR " + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
    }

    public static ProbeResult probeHardwareWithRoot(Context context, long timeoutMs) {
        ProbeResult res = new ProbeResult();
        try {
            File bin = stageHelperBinary(context);
            res.helperVersion = checkHelperNonRoot(context);
            if (!res.helperVersion.startsWith("MFI_HELPER_OK")) {
                res.status = Status.HELPER_ERROR;
                res.summary = "ARMv7 helper self-check failed: " + res.helperVersion;
                return res;
            }

            ExecOut suOut = runBounded(new String[]{"su", "-c", bin.getAbsolutePath()}, timeoutMs);
            res.rawOutput = suOut.stdout;

            if (suOut.timedOut) {
                res.status = Status.AWAITING_SUPERSU;
                res.summary = "Awaiting 1-time SuperSU Grant on MY16ADA touchscreen ("
                        + (timeoutMs / 1000L) + "s timeout; helper staged & ready)";
                return res;
            }

            String text = suOut.stdout != null ? suOut.stdout.trim() : "";
            if (suOut.exitCode != 0 && !text.contains("MFI_ERR") && !text.contains("MFI_INFO")) {
                res.status = Status.SUPERSU_DENIED;
                res.summary = "su exited with code " + suOut.exitCode
                        + (text.length() > 0 ? (" (" + text + ")") : " (SuperSU denied or not approved)");
                return res;
            }

            if (text.contains("MFI_ERR")) {
                res.status = Status.I2C_ERROR;
                res.summary = "I2C MFi error: " + firstMatchingLine(text, "MFI_ERR");
                return res;
            }

            String info = firstMatchingLine(text, "MFI_INFO ");
            String certHex = valueAfterPrefix(text, "MFI_CERT_HEX=");
            String chalHex = valueAfterPrefix(text, "MFI_TEST_CHAL_HEX=");
            String sigHex = valueAfterPrefix(text, "MFI_TEST_SIG_HEX=");

            if (info == null || certHex == null || certHex.length() < 64) {
                res.status = Status.I2C_ERROR;
                res.summary = "Unexpected helper output (exit=" + suOut.exitCode + "): " + text;
                return res;
            }

            res.infoLine = info;
            res.certificateDer = hexToBytes(certHex);

            List<X509Certificate> certs = parseX509OrPkcs7Chain(res.certificateDer);
            if (certs.isEmpty()) {
                res.status = Status.I2C_ERROR;
                res.summary = "Read MFi blob (" + res.certificateDer.length + "B, " + info
                        + ") but no X.509 cert found; head=" + bytesToHexPrefix(res.certificateDer, 24);
                return res;
            }

            // Pick leaf certificate (first non-CA cert, or certs.get(0))
            X509Certificate cert = certs.get(0);
            for (X509Certificate c : certs) {
                if (c.getBasicConstraints() < 0) {
                    cert = c;
                    break;
                }
            }

            res.subjectDn = cert.getSubjectX500Principal().getName();
            res.issuerDn = cert.getIssuerX500Principal().getName();
            res.serialHex = cert.getSerialNumber().toString(16).toUpperCase(Locale.US);
            res.validity = cert.getNotBefore() + " -> " + cert.getNotAfter();

            PublicKey pub = cert.getPublicKey();
            if (pub instanceof RSAPublicKey) {
                res.rsaBits = ((RSAPublicKey) pub).getModulus().bitLength();
            }

            res.extensionLines.add("CHAIN_COUNT = " + certs.size()
                    + (isPkcs7SignedData(res.certificateDer) ? " (PKCS#7 SignedData container)" : " (Raw X.509)"));
            for (int ci = 0; ci < certs.size(); ci++) {
                X509Certificate c = certs.get(ci);
                res.extensionLines.add("CERT[" + ci + "] Subj=" + c.getSubjectX500Principal().getName()
                        + " | Issuer=" + c.getIssuerX500Principal().getName());
            }
            collectExtensions(cert, true, res.extensionLines);
            collectExtensions(cert, false, res.extensionLines);

            if (chalHex != null && sigHex != null && sigHex.length() >= 128) {
                byte[] chal = hexToBytes(chalHex);
                byte[] sig = hexToBytes(sigHex);
                verifyMfiRsaSignature(pub, chal, sig, res);
            }

            res.status = Status.PASS;
            res.summary = "PASS — " + info
                    + " | Subj=" + res.subjectDn
                    + " | RSA-" + res.rsaBits
                    + " | Sig=" + (res.signatureVerified ? ("VERIFIED (" + res.signatureScheme + ")") : "UNVERIFIED");
            return res;
        } catch (Throwable t) {
            Log.e(TAG, "MFi probe exception", t);
            res.status = Status.I2C_ERROR;
            res.summary = "Exception: " + t.getClass().getSimpleName() + ": " + t.getMessage();
            return res;
        }
    }

    public static byte[] signChallengeWithRoot(Context context, byte[] challenge, long timeoutMs) throws Exception {
        File bin = stageHelperBinary(context);
        String cmd = bin.getAbsolutePath() + " sign " + bytesToHex(challenge);
        ExecOut out = runBounded(new String[]{"su", "-c", cmd}, timeoutMs);
        if (out.timedOut) {
            throw new IllegalStateException("SuperSU prompt timed out");
        }
        String sigHex = valueAfterPrefix(out.stdout, "MFI_SIG_HEX=");
        if (out.exitCode != 0 || sigHex == null || sigHex.length() == 0) {
            throw new IllegalStateException("MFi sign failed: " + out.stdout.trim());
        }
        return hexToBytes(sigHex);
    }

    private static void verifyMfiRsaSignature(PublicKey pub, byte[] chal, byte[] sig, ProbeResult res) {
        try {
            Cipher rawRsa = Cipher.getInstance("RSA/ECB/NoPadding");
            rawRsa.init(Cipher.DECRYPT_MODE, pub);
            byte[] em = rawRsa.doFinal(sig);

            // Normalize to modulus byte length (BigInteger/JCE may strip leading 0x00)
            int modBytes = (res.rsaBits > 0) ? ((res.rsaBits + 7) / 8) : sig.length;
            if (em.length < modBytes) {
                byte[] padded = new byte[modBytes];
                System.arraycopy(em, 0, padded, modBytes - em.length, em.length);
                em = padded;
            }

            // Inspect PKCS#1 v1.5 Type 1 block: 00 01 FF ... FF 00 <payload>
            int sep = -1;
            if (em.length >= 16 && em[0] == 0x00 && em[1] == 0x01) {
                for (int i = 2; i < em.length; i++) {
                    if (em[i] == 0x00) {
                        sep = i;
                        break;
                    }
                    if ((em[i] & 0xFF) != 0xFF) {
                        break;
                    }
                }
            }

            if (sep > 8 && sep + 1 < em.length) {
                int plen = em.length - (sep + 1);
                byte[] payload = new byte[plen];
                System.arraycopy(em, sep + 1, payload, 0, plen);

                if (bytesEqual(payload, chal)) {
                    res.signatureVerified = true;
                    res.signatureScheme = "PKCS1v1.5-Raw20B";
                    return;
                }
                if (endsWith(payload, chal)) {
                    res.signatureVerified = true;
                    res.signatureScheme = "PKCS1v1.5-DigestInfo(" + plen + "B)";
                    return;
                }
                byte[] sha1 = MessageDigest.getInstance("SHA-1").digest(chal);
                if (bytesEqual(payload, sha1) || endsWith(payload, sha1)) {
                    res.signatureVerified = true;
                    res.signatureScheme = "PKCS1v1.5-InternalSHA1(" + plen + "B)";
                    return;
                }
                res.signatureScheme = "PKCS1v1.5-OtherPayload(" + bytesToHex(payload) + ")";
            } else {
                res.signatureScheme = "NonPKCS1Block(head=" + bytesToHexPrefix(em, 12) + ")";
            }
        } catch (Throwable t) {
            res.signatureScheme = "VerifyErr:" + t.getClass().getSimpleName();
        }
    }

    private static boolean isPkcs7SignedData(byte[] der) {
        if (der == null || der.length < 20) return false;
        // OID 1.2.840.113549.1.7.2 = 06 09 2A 86 48 86 F7 0D 01 07 02
        final byte[] oidSignedData = new byte[]{
                0x06, 0x09, 0x2A, (byte) 0x86, 0x48, (byte) 0x86,
                (byte) 0xF7, 0x0D, 0x01, 0x07, 0x02
        };
        for (int i = 0; i <= Math.min(32, der.length - oidSignedData.length); i++) {
            boolean match = true;
            for (int j = 0; j < oidSignedData.length; j++) {
                if (der[i + j] != oidSignedData[j]) {
                    match = false;
                    break;
                }
            }
            if (match) return true;
        }
        return false;
    }

    private static List<X509Certificate> parseX509OrPkcs7Chain(byte[] blob) {
        List<X509Certificate> out = new ArrayList<X509Certificate>();
        if (blob == null || blob.length < 64) return out;

        try {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            try {
                java.util.Collection<? extends java.security.cert.Certificate> col =
                        cf.generateCertificates(new ByteArrayInputStream(blob));
                if (col != null) {
                    for (java.security.cert.Certificate c : col) {
                        if (c instanceof X509Certificate) {
                            out.add((X509Certificate) c);
                        }
                    }
                }
            } catch (Throwable ignored) {}
            if (!out.isEmpty()) return out;

            // Scan DER buffer for self-contained X.509 SEQUENCE (30 82 <len_be> 30 ...)
            for (int i = 0; i + 8 < blob.length; i++) {
                if ((blob[i] & 0xFF) == 0x30
                        && (blob[i + 1] & 0xFF) == 0x82
                        && (blob[i + 4] & 0xFF) == 0x30) {
                    int seqLen = ((blob[i + 2] & 0xFF) << 8) | (blob[i + 3] & 0xFF);
                    int total = 4 + seqLen;
                    if (seqLen >= 200 && i + total <= blob.length) {
                        try {
                            java.security.cert.Certificate c = cf.generateCertificate(
                                    new ByteArrayInputStream(blob, i, total));
                            if (c instanceof X509Certificate) {
                                out.add((X509Certificate) c);
                                i += total - 1;
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void collectExtensions(X509Certificate cert, boolean critical, List<String> out) {
        Set<String> oids = critical ? cert.getCriticalExtensionOIDs() : cert.getNonCriticalExtensionOIDs();
        if (oids == null || oids.isEmpty()) return;
        List<String> sorted = new ArrayList<String>(oids);
        Collections.sort(sorted);
        for (String oid : sorted) {
            byte[] extVal = cert.getExtensionValue(oid);
            byte[] inner = unwrapOctetString(extVal);
            String tag = oid.startsWith("1.2.840.113635.") ? " [APPLE-MFI]" : "";
            out.add((critical ? "CRIT " : "EXT  ") + oid + tag + " = " + bytesToHex(inner));
        }
    }

    private static byte[] unwrapOctetString(byte[] der) {
        if (der == null || der.length < 2 || (der[0] & 0xFF) != 0x04) {
            return der != null ? der : new byte[0];
        }
        int len = der[1] & 0xFF;
        int hdr = 2;
        if ((len & 0x80) != 0) {
            int nbytes = len & 0x7F;
            if (2 + nbytes > der.length) return der;
            len = 0;
            for (int i = 0; i < nbytes; i++) {
                len = (len << 8) | (der[2 + i] & 0xFF);
            }
            hdr = 2 + nbytes;
        }
        if (hdr + len > der.length) return der;
        byte[] out = new byte[len];
        System.arraycopy(der, hdr, out, 0, len);
        return out;
    }

    private static final class ExecOut {
        int exitCode = -1;
        boolean timedOut = false;
        String stdout = "";
    }

    private static ExecOut runBounded(String[] cmd, long timeoutMs) throws Exception {
        final ExecOut res = new ExecOut();
        final Process proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        final ByteArrayOutputStream baos = new ByteArrayOutputStream();

        Thread reader = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    InputStream in = proc.getInputStream();
                    byte[] buf = new byte[1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        synchronized (baos) {
                            baos.write(buf, 0, n);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }, "mfi-helper-stdout");
        reader.setDaemon(true);
        reader.start();

        final int[] exitHolder = new int[]{Integer.MIN_VALUE};
        Thread waiter = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    exitHolder[0] = proc.waitFor();
                } catch (InterruptedException ignored) {}
            }
        }, "mfi-helper-wait");
        waiter.setDaemon(true);
        waiter.start();
        waiter.join(timeoutMs);

        if (exitHolder[0] == Integer.MIN_VALUE) {
            res.timedOut = true;
            try { proc.destroy(); } catch (Throwable ignored) {}
        } else {
            res.exitCode = exitHolder[0];
            reader.join(300L);
        }

        synchronized (baos) {
            res.stdout = new String(baos.toByteArray(), "UTF-8");
        }
        return res;
    }

    private static String firstMatchingLine(String text, String prefix) {
        if (text == null) return null;
        String[] lines = text.split("\\r?\\n");
        for (String line : lines) {
            String t = line.trim();
            if (t.startsWith(prefix)) return t;
        }
        return null;
    }

    private static String valueAfterPrefix(String text, String prefix) {
        String line = firstMatchingLine(text, prefix);
        return line != null ? line.substring(prefix.length()).trim() : null;
    }

    private static boolean bytesEqual(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) return false;
        }
        return true;
    }

    private static boolean endsWith(byte[] full, byte[] suffix) {
        if (full == null || suffix == null || full.length < suffix.length) return false;
        int off = full.length - suffix.length;
        for (int i = 0; i < suffix.length; i++) {
            if (full[off + i] != suffix[i]) return false;
        }
        return true;
    }

    public static byte[] hexToBytes(String hex) {
        int len = hex.length() & ~1;
        byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            int hi = Character.digit(hex.charAt(i), 16);
            int lo = Character.digit(hex.charAt(i + 1), 16);
            out[i / 2] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    public static String bytesToHex(byte[] b) {
        if (b == null) return "";
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte v : b) {
            sb.append(String.format(Locale.US, "%02X", v & 0xFF));
        }
        return sb.toString();
    }

    private static String bytesToHexPrefix(byte[] b, int max) {
        int n = Math.min(b.length, max);
        byte[] slice = new byte[n];
        System.arraycopy(b, 0, slice, 0, n);
        return bytesToHex(slice);
    }
}
