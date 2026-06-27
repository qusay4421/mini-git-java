package minigit;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * The content-addressable object layer. The on-disk format is the real git
 * format on purpose: "{type} {size}\0{content}", zlib-deflated, named by the
 * SHA-1 of the *uncompressed* bytes. That is what makes objects written here
 * readable by a real git, and lets the tests assert against git's published
 * hashes (e.g. the empty blob e69de29...) instead of a homegrown scheme.
 */
public final class GitObjects {
    private GitObjects() {}

    /** A loaded object: its type ("blob"/"tree"/"commit") and raw content bytes. */
    public record Obj(String type, byte[] content) {}

    /** SHA-1 over the framed bytes (header + content), returned as 40-char hex. */
    public static String hash(String type, byte[] content) {
        return toHex(rawHash(type, content));
    }

    /** SHA-1 as the 20 raw bytes that go inside a tree entry. */
    public static byte[] rawHash(String type, byte[] content) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(frame(type, content));
            return md.digest();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Write the object under objects/aa/bbbb... and return its hash. Writing is
     * skipped when the file already exists: identical content hashes to the same
     * name, so the store is naturally deduplicated and writes are idempotent.
     */
    public static String write(Path gitDir, String type, byte[] content) throws IOException {
        String sha = hash(type, content);
        Path p = objectPath(gitDir, sha);
        if (!Files.exists(p)) {
            Files.createDirectories(p.getParent());
            // temp-then-rename so a crash mid-write never leaves a half object
            // under a name that already implies "fully present".
            Path tmp = p.resolveSibling(p.getFileName() + ".tmp");
            Files.write(tmp, deflate(frame(type, content)));
            Files.move(tmp, p);
        }
        return sha;
    }

    public static Obj read(Path gitDir, String sha) throws IOException {
        byte[] raw = inflate(Files.readAllBytes(objectPath(gitDir, sha)));
        int nul = indexOf(raw, (byte) 0);
        if (nul < 0) throw new IOException("malformed object " + sha);
        String header = new String(raw, 0, nul, StandardCharsets.UTF_8);
        int sp = header.indexOf(' ');
        String type = header.substring(0, sp);
        byte[] content = new byte[raw.length - nul - 1];
        System.arraycopy(raw, nul + 1, content, 0, content.length);
        return new Obj(type, content);
    }

    public static Path objectPath(Path gitDir, String sha) {
        return gitDir.resolve("objects").resolve(sha.substring(0, 2)).resolve(sha.substring(2));
    }

    private static byte[] frame(String type, byte[] content) {
        byte[] header = (type + " " + content.length + "\0").getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[header.length + content.length];
        System.arraycopy(header, 0, out, 0, header.length);
        System.arraycopy(content, 0, out, header.length, content.length);
        return out;
    }

    static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(Character.forDigit((x >> 4) & 0xf, 16)).append(Character.forDigit(x & 0xf, 16));
        return sb.toString();
    }

    private static int indexOf(byte[] a, byte target) {
        for (int i = 0; i < a.length; i++) if (a[i] == target) return i;
        return -1;
    }

    private static byte[] deflate(byte[] data) {
        Deflater d = new Deflater();
        d.setInput(data);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        while (!d.finished()) out.write(buf, 0, d.deflate(buf));
        d.end();
        return out.toByteArray();
    }

    private static byte[] inflate(byte[] data) throws IOException {
        Inflater inf = new Inflater();
        inf.setInput(data);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        try {
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n == 0 && inf.needsInput()) break;
                out.write(buf, 0, n);
            }
        } catch (Exception e) {
            throw new IOException("inflate failed", e);
        } finally {
            inf.end();
        }
        return out.toByteArray();
    }
}
