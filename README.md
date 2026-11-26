# Java Hello World, Native Edition

Printing "Hello, World!" from Java by writing x86-64 machine code into memory
and calling it with the FFM API.

Requires x86-64 Linux and JDK 22+.

```console
$ java --enable-native-access=ALL-UNNAMED HelloWorld.java
Hello, World!
```

`hello.s` is the same program in assembly:

```console
$ as hello.s -o hello.o && ld hello.o -o hello && ./hello
Hello, World!
```

Each commit is one step of the post and runs on its own.
