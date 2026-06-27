package minigit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/** CLI front end. Commands mirror a subset of git's porcelain/plumbing names. */
public final class Main {
    public static void main(String[] args) {
        try {
            run(args);
        } catch (IllegalArgumentException e) {
            System.err.println("error: " + e.getMessage());
            System.exit(2);
        } catch (IOException e) {
            System.err.println("error: " + e.getMessage());
            System.exit(1);
        }
    }

    private static void run(String[] args) throws IOException {
        if (args.length == 0) { usage(); System.exit(2); return; }
        String cmd = args[0];
        Path cwd = Paths.get("").toAbsolutePath();
        switch (cmd) {
            case "init" -> {
                new Repo(cwd).init();
                System.out.println("initialized empty minigit repository in " + cwd.resolve(Repo.DIR));
            }
            case "hash-object" -> {
                boolean write = false;
                String file = null;
                for (int i = 1; i < args.length; i++) {
                    if (args[i].equals("-w")) write = true; else file = args[i];
                }
                if (file == null) throw new IllegalArgumentException("hash-object: need a file");
                Repo repo = Repo.discover(cwd);
                System.out.println(repo.hashObject(Files.readAllBytes(Paths.get(file)), write));
            }
            case "cat-file" -> {
                if (args.length < 3) throw new IllegalArgumentException("cat-file: usage cat-file (-t|-s|-p) <sha>");
                String flag = args[1], sha = args[2];
                GitObjects.Obj o = Repo.discover(cwd).cat(sha);
                switch (flag) {
                    case "-t" -> System.out.println(o.type());
                    case "-s" -> System.out.println(o.content().length);
                    case "-p" -> System.out.write(prettyPrint(o));
                    default -> throw new IllegalArgumentException("cat-file: unknown flag " + flag);
                }
                System.out.flush();
            }
            case "add" -> {
                if (args.length < 2) throw new IllegalArgumentException("add: need at least one file");
                List<Path> files = new ArrayList<>();
                for (int i = 1; i < args.length; i++) files.add(Paths.get(args[i]));
                Repo.discover(cwd).add(files);
            }
            case "write-tree" -> System.out.println(Repo.discover(cwd).writeTree());
            case "commit" -> {
                String msg = null;
                for (int i = 1; i < args.length - 1; i++)
                    if (args[i].equals("-m")) msg = args[i + 1];
                if (msg == null) throw new IllegalArgumentException("commit: -m <message> required");
                System.out.println(Repo.discover(cwd).commit(msg, ident()));
            }
            case "log" -> {
                for (Repo.Commit c : Repo.discover(cwd).log()) {
                    System.out.println("commit " + c.sha());
                    System.out.println("    " + c.message().replace("\n", "\n    "));
                    System.out.println();
                }
            }
            default -> { usage(); System.exit(2); }
        }
    }

    /** Author identity, overridable by env so commit hashes are reproducible in tests. */
    private static Repo.Ident ident() {
        String name = envOr("MINIGIT_AUTHOR_NAME", "minigit user");
        String email = envOr("MINIGIT_AUTHOR_EMAIL", "user@example.com");
        String when = System.getenv("MINIGIT_AUTHOR_DATE");
        if (when == null) {
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            when = now.toEpochSecond() + " " + now.format(DateTimeFormatter.ofPattern("xx"));
        }
        return new Repo.Ident(name, email, when);
    }

    private static String envOr(String k, String def) {
        String v = System.getenv(k);
        return v == null ? def : v;
    }

    /** Pretty form: trees get a human listing, other objects print their content. */
    private static byte[] prettyPrint(GitObjects.Obj o) {
        if (!o.type().equals("tree")) return o.content();
        StringBuilder sb = new StringBuilder();
        byte[] c = o.content();
        int i = 0;
        while (i < c.length) {
            int sp = i; while (c[sp] != ' ') sp++;
            String mode = new String(c, i, sp - i, StandardCharsets.UTF_8);
            int nul = sp + 1; while (c[nul] != 0) nul++;
            String name = new String(c, sp + 1, nul - sp - 1, StandardCharsets.UTF_8);
            byte[] sha = new byte[20];
            System.arraycopy(c, nul + 1, sha, 0, 20);
            String type = mode.equals("40000") ? "tree" : "blob";
            sb.append(mode).append(' ').append(type).append(' ')
              .append(GitObjects.toHex(sha)).append('\t').append(name).append('\n');
            i = nul + 1 + 20;
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void usage() {
        System.err.println("""
            minigit <command>
              init                       create a repository
              add <files...>             stage files
              commit -m <msg>            record staged files as a commit
              log                        show commit history
              write-tree                 write the staged tree, print its sha
              hash-object [-w] <file>    hash (and optionally store) a blob
              cat-file (-t|-s|-p) <sha>  inspect an object""");
    }
}
