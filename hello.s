.intel_syntax noprefix
.global _start
_start:
    mov eax, 1                # system call 1: write
    mov edi, 1                # to stdout
    lea rsi, [rip + message]  # the message
    mov edx, 14               # 14 bytes long
    syscall
    mov eax, 60               # system call 60: exit
    xor edi, edi              # with status 0
    syscall
message:
    .ascii "Hello, World!\n"
