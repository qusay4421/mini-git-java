package minigit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** A repository rooted at {@code workDir}, with its store under {@code .minigit}. */
public final class Repo {
    public static final String DIR = ".minigit";
    private final Path workDir;
    private final Path gitDir;

    public Repo(Path workDir) {
        this.workDir = workDir.toAbsolutePath().normalize();
        this.gitDir = this.workDir.resolve(DIR);
    }

    /** Walk up from {@code start} until a .minigit dir is found, like real git. */
    public static Repo discover(Path start) throws IOException {
        Path cur = start.toAbsolutePath().normalize();
        while (cur != null) {
            if (Files.isDirectory(cur.resolve(DIR))) return new Repo(cur);
            cur = cur.getParent();
        }
        throw new IOException("not a minigit repository (no " + DIR + " found)");
    }

    public Path gitDir() { return gitDir; }

    public void init() throws IOException {
        Files.createDirectories(gitDir.resolve("objects"));
        Files.createDirectories(gitDir.resolve("refs").resolve("heads"));
        // HEAD points at a branch ref that does not exist yet; that "unborn
        // branch" state is exactly how git represents a repo with no commits.
        Path head = gitDir.resolve("HEAD");
        if (!Files.exists(head)) Files.writeString(head, "ref: refs/heads/main\n");
        if (!Files.exists(indexPath())) Files.writeString(indexPath(), "");
    }

    // ---- objects ----

    public String hashObject(byte[] content, boolean write) throws IOException {
        return write ? GitObjects.write(gitDir, "blob", content)
                     : GitObjects.hash("blob", content);
    }

    public GitObjects.Obj cat(String sha) throws IOException {
        return GitObjects.read(gitDir, sha);
    }

    // ---- index / staging ----

    private Path indexPath() { return gitDir.resolve("index"); }

    /** Staged entries as path -> blob sha, kept sorted by path for stable trees. */
    public TreeMap<String, String> readIndex() throws IOException {
        TreeMap<String, String> idx = new TreeMap<>();
        if (!Files.exists(indexPath())) return idx;
        for (String line : Files.readAllLines(indexPath())) {
            if (line.isBlank()) continue;
            String[] parts = line.split(" ", 3); // mode sha path
            idx.put(parts[2], parts[1]);
        }
        return idx;
    }

    private void writeIndex(Map<String, String> idx) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : idx.entrySet())
            sb.append("100644 ").append(e.getValue()).append(' ').append(e.getKey()).append('\n');
        Files.writeString(indexPath(), sb.toString());
    }

    public void add(List<Path> files) throws IOException {
        TreeMap<String, String> idx = readIndex();
        for (Path f : files) {
            String rel = workDir.relativize(f.toAbsolutePath().normalize()).toString().replace('\\', '/');
            String sha = GitObjects.write(gitDir, "blob", Files.readAllBytes(f));
            idx.put(rel, sha);
        }
        writeIndex(idx);
    }

    // ---- trees ----

    /** Build (and store) the nested tree for the current index; return root sha. */
    public String writeTree() throws IOException {
        return writeTreeNode(buildTreeMap(readIndex()));
    }

    /** Nested directory map: a value is either a String (blob sha) or a Map (subtree). */
    @SuppressWarnings("unchecked")
    private TreeMap<String, Object> buildTreeMap(Map<String, String> idx) {
        TreeMap<String, Object> root = new TreeMap<>();
        for (Map.Entry<String, String> e : idx.entrySet()) {
            String[] segs = e.getKey().split("/");
            TreeMap<String, Object> node = root;
            for (int i = 0; i < segs.length - 1; i++)
                node = (TreeMap<String, Object>) node.computeIfAbsent(segs[i], k -> new TreeMap<String, Object>());
            node.put(segs[segs.length - 1], e.getValue());
        }
        return root;
    }

    @SuppressWarnings("unchecked")
    private String writeTreeNode(TreeMap<String, Object> node) throws IOException {
        // git sorts tree entries by name but compares directory names as if they
        // had a trailing '/'. Replicating that ordering is what keeps a tree's
        // bytes (and therefore its hash) identical to real git.
        List<String> names = new ArrayList<>(node.keySet());
        names.sort((a, b) -> {
            String ka = node.get(a) instanceof Map ? a + "/" : a;
            String kb = node.get(b) instanceof Map ? b + "/" : b;
            return ka.compareTo(kb);
        });
        var out = new java.io.ByteArrayOutputStream();
        for (String name : names) {
            Object v = node.get(name);
            String mode; byte[] sha;
            if (v instanceof Map) {
                mode = "40000";
                sha = hexToBytes(writeTreeNode((TreeMap<String, Object>) v));
            } else {
                mode = "100644";
                sha = hexToBytes((String) v);
            }
            out.writeBytes((mode + " " + name + "\0").getBytes(StandardCharsets.UTF_8));
            out.writeBytes(sha);
        }
        return GitObjects.write(gitDir, "tree", out.toByteArray());
    }

    // ---- refs / commits ----

    private String headRefPath() throws IOException {
        String head = Files.readString(gitDir.resolve("HEAD")).trim();
        return head.startsWith("ref: ") ? head.substring(5) : null;
    }

    /** Current commit sha, or null on an unborn branch (no commits yet). */
    public String resolveHead() throws IOException {
        String ref = headRefPath();
        Path p = gitDir.resolve(ref);
        return Files.exists(p) ? Files.readString(p).trim() : null;
    }

    public String commit(String message, Ident author) throws IOException {
        String tree = writeTree();
        String parent = resolveHead();
        StringBuilder sb = new StringBuilder();
        sb.append("tree ").append(tree).append('\n');
        if (parent != null) sb.append("parent ").append(parent).append('\n');
        String who = author.name() + " <" + author.email() + "> " + author.when();
        sb.append("author ").append(who).append('\n');
        sb.append("committer ").append(who).append('\n');
        sb.append('\n').append(message);
        if (!message.endsWith("\n")) sb.append('\n');
        String sha = GitObjects.write(gitDir, "commit", sb.toString().getBytes(StandardCharsets.UTF_8));
        Path ref = gitDir.resolve(headRefPath());
        Files.createDirectories(ref.getParent());
        Files.writeString(ref, sha + "\n");
        return sha;
    }

    /** Commits reachable from HEAD, newest first. */
    public List<Commit> log() throws IOException {
        List<Commit> out = new ArrayList<>();
        String sha = resolveHead();
        while (sha != null) {
            GitObjects.Obj o = GitObjects.read(gitDir, sha);
            Commit c = Commit.parse(sha, new String(o.content(), StandardCharsets.UTF_8));
            out.add(c);
            sha = c.parent();
        }
        return out;
    }

    public record Ident(String name, String email, String when) {}

    public record Commit(String sha, String tree, String parent, String message) {
        static Commit parse(String sha, String body) {
            String tree = null, parent = null;
            int blank = body.indexOf("\n\n");
            String header = blank < 0 ? body : body.substring(0, blank);
            String msg = blank < 0 ? "" : body.substring(blank + 2);
            for (String line : header.split("\n")) {
                if (line.startsWith("tree ")) tree = line.substring(5);
                else if (line.startsWith("parent ")) parent = line.substring(7);
            }
            return new Commit(sha, tree, parent, msg.stripTrailing());
        }
    }

    static byte[] hexToBytes(String hex) {
        byte[] b = new byte[hex.length() / 2];
        for (int i = 0; i < b.length; i++)
            b[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return b;
    }
}
