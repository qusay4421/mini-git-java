I built a small version control tool in Java to finally understand what git does under the hood.

It stores files as content-addressed objects (blobs, trees, commits) the same way git does: zlib-compressed, named by the SHA-1 of their bytes. The fun part is they came out byte-for-byte identical to real git, so I could copy minigit's objects into a real .git and have `git cat-file` and `git fsck` read them with no complaints. Getting the tree-entry ordering quirk right (git compares a directory name as if it ended in `/`) was what made the hashes line up.

20 tests, no dependencies, and the hashes are checked against git's published values.

https://github.com/qusay4421/mini-git-java
