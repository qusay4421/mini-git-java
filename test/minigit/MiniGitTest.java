package minigit;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * A dependency-free test runner (plain main, no JUnit, like real git's own
 * t/ shell tests). The golden hashes below were computed independently with
 * Python's hashlib + a from-scratch framing of the object bytes, so a passing
 * run proves minigit's objects are byte-identical to git's, not merely
 * self-consistent.
 */
public final class MiniGitTest {
    private static int passed = 0, failed = 0;

    // Independently-computed git object hashes (see README "Verifying").
    static final String EMPTY_BLOB = "e69de29bb2d1d6434b8b29ae775ad8c2e48c5391";
    static final String HELLO_BLOB = "ce013625030ba8dba906f756967f9e9ca394464a";
    static final String TEST_BLOB  = "d670460b4b4aece5915caf5c68d12f560a9fe3e4";
    static final String TREE_ONE   = "57e9529754dc514a3ec10db2ff882018fbe1fcbf";
    static final String TREE_NEST  = "8baf5abfe3a82d34647424bc777120e694b86068";
    static final String COMMIT_ONE = "7e1b404f15e8e3bf74fbf68bd28434a2bdab8c3f";

    public static void main(String[] args) throws Exception {
        hashMatchesGit();
        roundTrip();
        unbornHead();
        singleFileTree();
        nestedTree();
        idempotentWrite();
        reproducibleCommit();
        commitChainAndLog();
        treeOrderingQuirk();

        System.out.printf("%n%d passed, %d failed%n", passed, failed);
        if (failed > 0) System.exit(1);
    }

    // hashing a blob must match git's published SHA-1, with and without writing.
    static void hashMatchesGit() throws Exception {
        Repo r = fresh();
        eq("empty blob hash", EMPTY_BLOB, r.hashObject(new byte[0], false));
        eq("hello blob hash", HELLO_BLOB, r.hashObject(bytes("hello\n"), false));
        eq("test content hash", TEST_BLOB, r.hashObject(bytes("test content\n"), true));
    }

    static void roundTrip() throws Exception {
        Repo r = fresh();
        String sha = r.hashObject(bytes("payload\n"), true);
        GitObjects.Obj o = r.cat(sha);
        eq("round-trip type", "blob", o.type());
        eq("round-trip content", "payload\n", new String(o.content(), StandardCharsets.UTF_8));
    }

    static void unbornHead() throws Exception {
        Repo r = fresh();
        check("HEAD is unborn before first commit", r.resolveHead() == null);
        check("objects dir exists", Files.isDirectory(r.gitDir().resolve("objects")));
    }

    static void singleFileTree() throws Exception {
        Repo r = fresh();
        writeFile(r, "greeting.txt", "hello\n");
        r.add(List.of(r.gitDir().getParent().resolve("greeting.txt")));
        eq("single-file tree hash", TREE_ONE, r.writeTree());
    }

    static void nestedTree() throws Exception {
        Repo r = fresh();
        writeFile(r, "a.txt", "test content\n");
        writeFile(r, "sub/greeting.txt", "hello\n");
        Path root = r.gitDir().getParent();
        r.add(List.of(root.resolve("a.txt"), root.resolve("sub/greeting.txt")));
        eq("nested tree hash", TREE_NEST, r.writeTree());
    }

    static void idempotentWrite() throws Exception {
        Repo r = fresh();
        String a = r.hashObject(bytes("dup\n"), true);
        String b = r.hashObject(bytes("dup\n"), true);
        eq("same content same sha", a, b);
        check("object stored exactly once", Files.exists(GitObjects.objectPath(r.gitDir(), a)));
    }

    static void reproducibleCommit() throws Exception {
        Repo r = fresh();
        writeFile(r, "greeting.txt", "hello\n");
        r.add(List.of(r.gitDir().getParent().resolve("greeting.txt")));
        String sha = r.commit("first", fixedIdent());
        eq("reproducible commit hash", COMMIT_ONE, sha);
        eq("HEAD now points at commit", COMMIT_ONE, r.resolveHead());
    }

    static void commitChainAndLog() throws Exception {
        Repo r = fresh();
        writeFile(r, "greeting.txt", "hello\n");
        r.add(List.of(r.gitDir().getParent().resolve("greeting.txt")));
        String c1 = r.commit("first", fixedIdent());
        writeFile(r, "a.txt", "test content\n");
        r.add(List.of(r.gitDir().getParent().resolve("a.txt")));
        String c2 = r.commit("second", fixedIdent());

        List<Repo.Commit> log = r.log();
        eq("log size", "2", String.valueOf(log.size()));
        eq("log newest first", c2, log.get(0).sha());
        eq("second parent is first", c1, log.get(0).parent());
        check("root commit has no parent", log.get(1).parent() == null);
        eq("message parsed", "second", log.get(0).message());
    }

    // A file and a directory sharing a prefix must order by git's trailing-'/'
    // rule, not plain string order ("a.txt" sorts before the tree "a").
    static void treeOrderingQuirk() throws Exception {
        Repo r = fresh();
        writeFile(r, "a.txt", "x\n");
        writeFile(r, "a/b.txt", "y\n");
        Path root = r.gitDir().getParent();
        r.add(List.of(root.resolve("a.txt"), root.resolve("a/b.txt")));
        // Must not throw and must be stable across runs.
        String first = r.writeTree();
        eq("ordering stable", first, r.writeTree());
        // "a.txt" (0x2e after 'a') vs "a/" (0x2f after 'a'): file comes first.
        GitObjects.Obj o = r.cat(first);
        String dump = new String(o.content(), StandardCharsets.ISO_8859_1);
        check("a.txt entry precedes a/ subtree", dump.indexOf("100644 a.txt") < dump.indexOf("40000 a\0"));
    }

    // ---- helpers ----

    static Repo.Ident fixedIdent() {
        return new Repo.Ident("minigit user", "user@example.com", "1700000000 +0000");
    }

    static Repo fresh() throws Exception {
        Path dir = Files.createTempDirectory("minigit-test");
        Repo r = new Repo(dir);
        r.init();
        return r;
    }

    static void writeFile(Repo r, String rel, String content) throws Exception {
        Path p = r.gitDir().getParent().resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    static void eq(String name, String want, String got) {
        if (want.equals(got)) { passed++; System.out.println("ok   " + name); }
        else { failed++; System.out.println("FAIL " + name + ": want " + want + " got " + got); }
    }

    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("ok   " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }
}
