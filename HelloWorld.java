import java.io.ByteArrayOutputStream;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.lang.foreign.ValueLayout.*;

public class HelloWorld {
    static final int PROT_READ = 1, PROT_WRITE = 2, PROT_EXEC = 4;
    static final int MAP_PRIVATE = 0x02, MAP_ANONYMOUS = 0x20;

    public static void main(String[] args) throws Throwable {
        var message = "Hello, World!\n";
        int length = message.getBytes(StandardCharsets.UTF_8).length;
        byte[] bytes = new Code()
            .lea(RAX, "message")       // the message
            .ret()                     // back to Java, with the address in rax
            .label("message")
            .string(message)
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
                FunctionDescriptor.of(ADDRESS));
            var address = (MemorySegment) function.invokeExact();
            byte[] text = address.reinterpret(length).toArray(JAVA_BYTE);
            System.out.print(new String(text, StandardCharsets.UTF_8));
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
        // prefix: the instruction uses 64-bit registers
        static final int REX_W = 0x48;

        // at: where the placeholder is; size: its length in bytes;
        // end: where the instruction ends (rip points there)
        record Fixup(String label, int at, int size, int end) {}

        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        // label -> its offset
        private final Map<String, Integer> labels = new HashMap<>();
        // distances to fill in once all labels are known
        private final List<Fixup> fixups = new ArrayList<>();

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

        Code lea(Register dst, String label) { // lea dst, [rip + label]
            if (dst.bits() == 64) emit(REX_W); // prefix: use all 64 bits of dst
            emit(0x8D);                         // opcode: lea
            // ModR/M: mod 00, reg = dst, rm 101 (with mod 00: rip + distance)
            emit(0b00_000_101 | dst.id() << 3);
            int at = out.size(), size = Integer.BYTES;
            // placeholder for the distance, filled in by bytes()
            out.writeBytes(new byte[size]);
            fixups.add(new Fixup(label, at, size, out.size()));
            return this;
        }

        Code syscall() {
            emit(0x0F, 0x05); // opcode: syscall (2 bytes)
            return this;
        }

        Code label(String name) {
            labels.put(name, out.size());
            return this;
        }

        Code string(String text) {
            out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
            return this;
        }

        Code ret() {
            emit(0xC3); // opcode: ret
            return this;
        }

        byte[] bytes() {
            byte[] code = out.toByteArray();
            for (var f : fixups) {
                // rip points at the end of the instruction
                int distance = labels.get(f.label()) - f.end();
                for (int i = 0; i < f.size(); i++) {
                    code[f.at() + i] = (byte) (distance >> (8 * i));
                }
            }
            return code;
        }
    }
}
