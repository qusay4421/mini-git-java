# mini-git-java

A small version control tool that stores files the way git actually does: as
zlib-compressed, SHA-1-addressed objects. It is small enough to read in one
sitting but the objects it writes are byte-for-byte identical to real git, so a
real `git` can read repositories minigit creates and vice versa.

It implements the core path from working files to a commit history:

```
init        create a repository (.minigit/)
add         stage files (writes blobs, updates the index)
commit      record the staged tree as a commit, advance the branch
log         walk commits from HEAD, newest first
write-tree  write the staged directory tree, print its sha
hash-object hash (and optionally store) a single file as a blob
cat-file    inspect any object by sha (-t type, -s size, -p pretty)
```

## Why this is more than a toy

The interesting part is the object model, and it is the same one git uses:

- **Content addressing.** Every object is named by the SHA-1 of
  `"{type} {size}\0{content}"`, then stored deflated under
  `objects/aa/bbbb...`. Identical content always hashes to the same name, so
  the store deduplicates for free and writing is idempotent. Writes go through
  a temp file and a rename so a crash can never leave a half-written object
  under a name that claims to be complete.
- **Three object types.** A *blob* is file bytes. A *tree* is a directory:
  a list of `mode name\0` entries each followed by a 20-byte raw SHA. A
  *commit* points at one tree plus zero or more parents and carries the author
  and message. Trees reference trees, so a commit is the root of an immutable
  DAG.
- **The tree ordering quirk.** git sorts tree entries by name but compares a
  directory as if its name had a trailing `/`. That changes the order when a
  file and a directory share a prefix (`a.txt` sorts before the subtree `a`).
  minigit replicates that exact comparison, which is what keeps a tree's bytes,
  and therefore its hash, equal to git's.
- **Unborn branch / HEAD.** A fresh repo has `HEAD` pointing at
  `refs/heads/main` before that ref exists. The first commit creates it. That
  is how git represents "initialized but no commits yet".

## Run it

Requires a JDK (built and tested on JDK 21). No build tool, no dependencies.

```bash
javac -d out src/minigit/*.java
alias minigit='java -cp out minigit.Main'

minigit init
echo 'hello' > greeting.txt
minigit add greeting.txt
minigit commit -m "first commit"
minigit log
minigit cat-file -p <tree-sha>
```

Author name, email, and date come from `MINIGIT_AUTHOR_NAME`,
`MINIGIT_AUTHOR_EMAIL`, and `MINIGIT_AUTHOR_DATE` (epoch + timezone, e.g.
`1700000000 +0000`); they fall back to placeholder values. Fixing them makes
commit hashes reproducible, which the tests rely on.

## Test it

```bash
javac -d out src/minigit/*.java test/minigit/*.java
java -cp out minigit.MiniGitTest
```

20 checks, no framework. The notable ones assert minigit's output against
**git's published hashes**, computed by a separate Python reference, not by
minigit itself:

- the empty blob is `e69de29...` and `hello\n` is `ce01362...` (git's own values),
- a one-file tree is `57e9529...` and a nested tree is `8baf5ab...`,
- a commit with fixed author/date reproduces a fixed sha,
- `log` returns commits newest-first with correct parent links,
- the file-vs-directory ordering quirk is exercised directly.

Because the hashes are derived independently, a green run means the bytes match
git, not just that minigit agrees with itself.

## Verifying compatibility with real git

If you have git installed, copy minigit's objects into a real repo and git will
read them:

```bash
minigit init && echo hello > greeting.txt && minigit add greeting.txt
sha=$(minigit hash-object greeting.txt)
mkdir /tmp/r && cd /tmp/r && git init -q
cp -r /path/to/.minigit/objects/* .git/objects/
git cat-file -p "$sha"   # prints: hello
git fsck --strict        # validates the objects
```

## Layout

```
src/minigit/GitObjects.java  hashing, zlib framing, object read/write
src/minigit/Repo.java        index, tree building, commits, refs, log
src/minigit/Main.java        CLI
test/minigit/MiniGitTest.java  golden-hash and behavior tests
```

## Next steps

This is the commit-creation core. Natural extensions: a `status`/`diff` against
the index, branch and `checkout` to materialize a tree back to the working
directory, packfiles for storage, and abbreviated-sha lookup.
