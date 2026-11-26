import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.*;

public class HelloWorld {
    static final int PROT_READ = 1, PROT_WRITE = 2, PROT_EXEC = 4;
    static final int MAP_PRIVATE = 0x02, MAP_ANONYMOUS = 0x20;

    public static void main(String[] args) throws Throwable {
        byte[] bytes = {
            (byte) 0xB8, 42, 0, 0, 0, // mov eax, 42
            (byte) 0xC3,              // ret
        };

        var linker = Linker.nativeLinker();
        var libc = linker.defaultLookup();
        var mmap = linker.downcallHandle(
            libc.find("mmap").orElseThrow(),
            FunctionDescriptor.of(ADDRESS,
                ADDRESS, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_LONG));
        var mprotect = linker.downcallHandle(
            libc.find("mprotect").orElseThrow(),
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_INT));
        var munmap = linker.downcallHandle(
            libc.find("munmap").orElseThrow(),
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG));

        try (var arena = Arena.ofConfined()) {
            // A new page of memory, readable and writable, holding our bytes.
            // The page is unmapped when the arena is closed.
            long size = bytes.length;
            var page = ((MemorySegment) mmap.invokeExact(
                MemorySegment.NULL, size,
                PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0L))
                .reinterpret(size, arena,
                    segment -> unmap(munmap, segment, size));
            page.copyFrom(MemorySegment.ofArray(bytes));

            // Then readable and executable:
            // never writable and executable at once.
            if ((int) mprotect.invokeExact(page, size,
                    PROT_READ | PROT_EXEC) != 0) {
                throw new RuntimeException("mprotect failed");
            }

            var function = linker.downcallHandle(page,
                FunctionDescriptor.of(JAVA_INT));
            int result = (int) function.invokeExact();
            System.out.println(result);
        }
    }

    static void unmap(MethodHandle munmap, MemorySegment page, long size) {
        int result;
        try {
            result = (int) munmap.invokeExact(page, size);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
        if (result != 0) {
            throw new RuntimeException("munmap failed");
        }
    }
}
