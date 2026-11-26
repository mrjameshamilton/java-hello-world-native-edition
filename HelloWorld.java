import java.io.ByteArrayOutputStream;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.*;

public class HelloWorld {
    static final int PROT_READ = 1, PROT_WRITE = 2, PROT_EXEC = 4;
    static final int MAP_PRIVATE = 0x02, MAP_ANONYMOUS = 0x20;

    public static void main(String[] args) throws Throwable {
        byte[] bytes = new Code()
            .mov(EAX, 39)              // system call 39: getpid
            .syscall()
            .ret()                     // back to Java, with the result in rax
            .bytes();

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

    // Instructions refer to registers by number, each with a 32-bit and a
    // 64-bit name: for example, EAX is the low 32 bits of register 0, RAX
    // all 64. A prefix byte selects 64 bits.
    record Register(int id, int bits) {}

    static final Register EAX = new Register(0, 32), RAX = new Register(0, 64);
    static final Register EDX = new Register(2, 32), RSI = new Register(6, 64);
    static final Register EDI = new Register(7, 32);

    // A tiny x86-64 assembler: one method per instruction,
    // each appending the instruction's bytes.
    static class Code {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        void emit(int... bytes) {
            for (int b : bytes) out.write(b);
        }

        void emitInt(int value) { // 4 bytes, least significant first
            emit(value, value >> 8, value >> 16, value >> 24);
        }

        Code mov(Register dst, int value) { // mov r32, imm32
            if (dst.bits() != 32) {
                throw new UnsupportedOperationException(
                    "mov only supports 32-bit registers");
            }
            emit(0xB8 + dst.id()); // opcode: mov, plus the register number
            emitInt(value);        // the value, 4 bytes
            return this;
        }

        Code syscall() {
            emit(0x0F, 0x05); // opcode: syscall (2 bytes)
            return this;
        }

        Code ret() {
            emit(0xC3); // opcode: ret
            return this;
        }

        byte[] bytes() {
            return out.toByteArray();
        }
    }
}
