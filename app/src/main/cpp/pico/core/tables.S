.section .rodata,"a",%progbits
.balign 64
.global pico_tables
.hidden pico_tables
.type pico_tables,%object
pico_tables:
.incbin "out/tables.bin"
.size pico_tables, .-pico_tables
.section .note.GNU-stack,"",%progbits
