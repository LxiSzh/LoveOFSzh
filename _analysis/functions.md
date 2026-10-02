| # | 函数 | 大小 | 内部调用 | 调用的 libc | 引用字符串(节选) |
|---|---|---|---|---|---|
| 1 | sub_fe48 | 20 | 0 | - | - |
| 2 | sub_fe5c | 7024 | 21 | __open_2, __stack_chk_fail, __strcat_chk, __vsnprintf_chk, atoi, closedir, exit, fclose, fgets, fmodf, fopen, fprintf, free, fscanf, ioctl, localtime, malloc, opendir, pclose, popen, printf, pthread_create, pthread_detach, putchar, puts, readdir, scanf, signal, sscanf, stat, strchr, strcmp, strlen, strstr, time, usleep |  /  ╚═╝     ╚═╝╚═╝  ╚═╝╚═╝  ╚ /  ██║ ╚═╝ ██║██║  ██║██║ ╚█ /  ██║╚██╔╝██║██╔══██║██║╚██ /  ██╔████╔██║███████║██╔██╗ /  ███╗   ███╗ █████╗ ███╗   |
| 3 | sub_119cc | 8 | 0 | - | - |
| 4 | sub_119d4 | 12 | 0 | - | - |
| 5 | sub_119e0 | 248 | 9 | memset | - |
| 6 | sub_11ad8 | 864 | 11 | - | - |
| 7 | sub_11e38 | 116 | 5 | - | unexpected_handler unexpec |
| 8 | sub_11eac | 88 | 4 | - | terminate_handler unexpect / terminate_handler unexpect |
| 9 | sub_11f04 | 4496 | 28 | __stack_chk_fail, abort, android_set_abort_message, closelog, fputc, free, malloc, openlog, realloc, strlen, syslog, vasprintf, vfprintf | guard variable for  / invocation function for bl / libc++abi / reference temporary for  / terminating / terminating with %s except |
| 10 | sub_13094 | 8720 | 38 | __stack_chk_fail, malloc, memmove, realloc, strlen | VTT for  / __float128 / __int128 / _float128 / _int128 / ar_t |
| 11 | sub_152a4 | 1268 | 1 | malloc | covariant return thunk to  / non-virtual thunk to  / thread-local initializatio / virtual thunk to  |
| 12 | sub_15798 | 12 | 0 | - | - |
| 13 | sub_157a4 | 12 | 0 | - | - |
| 14 | sub_157b0 | 12 | 0 | - | - |
| 15 | sub_157bc | 232 | 1 | memmove, realloc | - |
| 16 | sub_158a4 | 8 | 0 | - | - |
| 17 | sub_158ac | 16 | 0 | - | - |
| 18 | sub_158bc | 372 | 1 | realloc | construction vtable for  |
| 19 | sub_15a30 | 4412 | 12 | __memmove_chk, __stack_chk_fail, free, malloc, memmove, realloc |  zero / auto / decltype( |
| 20 | sub_16b6c | 16 | 0 | - | - |
| 21 | sub_16b7c | 264 | 1 | realloc | - |
| 22 | sub_16c84 | 20 | 0 | - | - |
| 23 | sub_16c98 | 968 | 2 | malloc, memmove, realloc, strlen | - |
| 24 | sub_17060 | 19060 | 56 | __stack_chk_fail, __strlen_chk, free, malloc, memchr, memmove, realloc, strlen | 'block-literal' / __int128 / alignof ( / char / const_cast / dynamic_cast |
| 25 | sub_1bad4 | 192 | 1 | memmove, realloc | false / true |
| 26 | sub_1bb94 | 500 | 2 | __stack_chk_fail, memmove, realloc | - |
| 27 | sub_1bd88 | 700 | 2 | __stack_chk_fail, __vsnprintf_chk, memmove, realloc | - |
| 28 | sub_1c044 | 644 | 2 | __stack_chk_fail, memmove, realloc | %LaL |
| 29 | sub_1c2c8 | 268 | 1 | realloc | - |
| 30 | sub_1c3d4 | 1820 | 8 | __stack_chk_fail, __strlen_chk, free, malloc, memmove, realloc, strlen | - |
| 31 | sub_1caf0 | 832 | 1 | __stack_chk_fail, malloc, memmove, realloc | - |
| 32 | sub_1ce30 | 248 | 1 | realloc | typename  |
| 33 | sub_1cf28 | 304 | 1 | realloc | - |
| 34 | sub_1d058 | 368 | 2 | realloc | > typename  / template< |
| 35 | sub_1d1c8 | 444 | 1 | realloc | - |
| 36 | sub_1d384 | 20 | 0 | - | - |
| 37 | sub_1d398 | 348 | 1 | memmove, realloc | - |
| 38 | sub_1d4f4 | 656 | 3 | realloc | - |
| 39 | sub_1d784 | 376 | 1 | memmove, realloc | - |
| 40 | sub_1d8fc | 240 | 1 | memmove, realloc | - |
| 41 | sub_1d9ec | 8 | 0 | - | - |
| 42 | sub_1d9f4 | 1460 | 2 | __stack_chk_fail, memmove, realloc | - |
| 43 | sub_1dfa8 | 792 | 3 | __stack_chk_fail, __strlen_chk, memcpy, realloc | - |
| 44 | sub_1e2c0 | 880 | 1 | memmove, realloc | - |
| 45 | sub_1e630 | 380 | 1 | memmove, realloc | - |
| 46 | sub_1e7ac | 444 | 1 | memmove, realloc | - |
| 47 | sub_1e968 | 284 | 2 | realloc | - |
| 48 | sub_1ea84 | 576 | 2 | malloc, memmove, realloc | - |
| 49 | sub_1ecc4 | 408 | 1 | realloc | - |
| 50 | sub_1ee5c | 1764 | 10 | __stack_chk_fail, malloc, realloc | (anonymous namespace) |
| 51 | sub_1f540 | 20 | 0 | - | - |
| 52 | sub_1f554 | 2692 | 13 | __stack_chk_fail, malloc, realloc |  long / ator<=> / ator> / ator>= / ator? / ator[] |
| 53 | sub_1ffd8 | 1444 | 1 | malloc, realloc, strlen | operator  |
| 54 | sub_2057c | 224 | 1 | realloc | operator""  |
| 55 | sub_2065c | 200 | 1 | realloc | - |
| 56 | sub_20724 | 20 | 0 | - | - |
| 57 | sub_20738 | 284 | 1 | memmove, realloc | - |
| 58 | sub_20854 | 412 | 1 | realloc | - |
| 59 | sub_209f0 | 584 | 1 | realloc | - |
| 60 | sub_20c38 | 604 | 1 | realloc | - |
| 61 | sub_20e94 | 288 | 2 | realloc | - |
| 62 | sub_20fb4 | 376 | 1 | memmove, realloc | - |
| 63 | sub_2112c | 848 | 2 | realloc | ::operator  |
| 64 | sub_2147c | 316 | 1 | memmove, realloc | - |
| 65 | sub_215b8 | 580 | 1 | realloc | - |
| 66 | sub_217fc | 324 | 2 | __stack_chk_fail, realloc | sizeof...( |
| 67 | sub_21940 | 8 | 0 | - | - |
| 68 | sub_21948 | 12 | 0 | - | - |
| 69 | sub_21954 | 216 | 1 | realloc | - |
| 70 | sub_21a2c | 288 | 1 | realloc | __uuidof( |
| 71 | sub_21b4c | 716 | 1 | realloc | std::allocator / std::basic_iostream<char,  / std::basic_istream<char, s / std::basic_ostream<char, s / std::basic_string / std::basic_string<char, st |
| 72 | sub_21e18 | 48 | 0 | - | - |
| 73 | sub_21e48 | 264 | 1 | memmove, realloc | - |
| 74 | sub_21f50 | 352 | 1 | memmove, realloc | - |
| 75 | sub_220b0 | 220 | 2 | realloc | - |
| 76 | sub_2218c | 8 | 0 | - | - |
| 77 | sub_22194 | 584 | 1 | malloc, realloc | - |
| 78 | sub_223dc | 696 | 1 | realloc | std::allocator / std::basic_string / std::iostream / std::istream / std::ostream / std::string |
| 79 | sub_22694 | 48 | 0 | - | - |
| 80 | sub_226c4 | 8 | 0 | - | - |
| 81 | sub_226cc | 104 | 0 | - | - |
| 82 | sub_22734 | 104 | 0 | - | - |
| 83 | sub_2279c | 104 | 0 | - | - |
| 84 | sub_22804 | 76 | 0 | - | - |
| 85 | sub_22850 | 76 | 0 | - | - |
| 86 | sub_2289c | 76 | 0 | - | - |
| 87 | sub_228e8 | 320 | 2 | realloc | - |
| 88 | sub_22a28 | 180 | 0 | - | - |
| 89 | sub_22adc | 20 | 0 | - | - |
| 90 | sub_22af0 | 216 | 1 | realloc | - |
| 91 | sub_22bc8 | 20 | 0 | - | - |
| 92 | sub_22bdc | 8 | 0 | - | - |
| 93 | sub_22be4 | 12 | 0 | - | - |
| 94 | sub_22bf0 | 244 | 2 | realloc |  [enable_if: |
| 95 | sub_22ce4 | 8 | 0 | - | - |
| 96 | sub_22cec | 12 | 0 | - | - |
| 97 | sub_22cf8 | 1092 | 2 | realloc |  restrict /  volatile |
| 98 | sub_2313c | 372 | 1 | memmove, realloc | - |
| 99 | sub_232b0 | 4332 | 9 | __stack_chk_fail, malloc, realloc, strlen |  complex /  imaginary / enum / noexcept / noexcept( / struct |
| 100 | sub_2439c | 236 | 2 | realloc | - |
| 101 | sub_24488 | 8 | 0 | - | - |
| 102 | sub_24490 | 12 | 0 | - | - |
| 103 | sub_2449c | 1048 | 2 | realloc |  restrict /  volatile |
| 104 | sub_248b4 | 372 | 1 | memmove, realloc | - |
| 105 | sub_24a28 | 292 | 1 | memmove, realloc | - |
| 106 | sub_24b4c | 8 | 0 | - | - |
| 107 | sub_24b54 | 44 | 0 | - | - |
| 108 | sub_24b80 | 44 | 0 | - | - |
| 109 | sub_24bac | 424 | 1 | realloc |  restrict /  volatile |
| 110 | sub_24d54 | 20 | 0 | - | - |
| 111 | sub_24d68 | 728 | 1 | malloc, realloc | pixel vector[ |
| 112 | sub_25040 | 344 | 1 | realloc | - |
| 113 | sub_25198 | 160 | 1 | malloc | - |
| 114 | sub_25238 | 12 | 0 | - | - |
| 115 | sub_25244 | 12 | 0 | - | - |
| 116 | sub_25250 | 416 | 1 | realloc | - |
| 117 | sub_253f0 | 172 | 1 | malloc | - |
| 118 | sub_2549c | 704 | 1 | realloc | - |
| 119 | sub_2575c | 312 | 1 | memmove, realloc | - |
| 120 | sub_25894 | 8 | 0 | - | - |
| 121 | sub_2589c | 1176 | 1 | memmove, realloc | bjc_object / objc_object |
| 122 | sub_25d34 | 8 | 0 | - | - |
| 123 | sub_25d3c | 1084 | 2 | __strlen_chk, memcpy, memmove, realloc | - |
| 124 | sub_26178 | 176 | 1 | memmove, realloc | - |
| 125 | sub_26228 | 3468 | 25 | __stack_chk_fail, abort, posix_memalign, pthread_mutex_lock, pthread_mutex_unlock | - |
| 126 | sub_26fb4 | 308 | 1 | pthread_mutex_lock, pthread_mutex_unlock | - |
| 127 | sub_270e8 | 8 | 0 | - | - |
| 128 | sub_270f0 | 8 | 0 | - | - |
| 129 | sub_270f8 | 328 | 2 | __stack_chk_fail | - |
| 130 | sub_27240 | 116 | 0 | - | - |
| 131 | sub_272b4 | 1732 | 0 | __stack_chk_fail, strcmp | - |
| 132 | sub_27978 | 8 | 0 | - | - |
| 133 | sub_27980 | 8 | 0 | - | - |
| 134 | sub_27988 | 16 | 0 | - | std::bad_exception |
| 135 | sub_27998 | 24 | 0 | - | - |
| 136 | sub_279b0 | 8 | 0 | - | - |
| 137 | sub_279b8 | 16 | 0 | - | std::bad_alloc |
| 138 | sub_279c8 | 1052 | 8 | abort, fflush, fprintf | _Unwind_Resume / _Unwind_Resume() can't ret / during phase1 personality  / unwind_phase2 |
| 139 | sub_27de4 | 28 | 0 | - | - |
| 140 | sub_27e00 | 56 | 1 | - | - |
| 141 | sub_27e38 | 1800 | 4 | abort, fflush, fprintf, memcpy | CIE ID is not zero / CIE start does not match / CIE version is not 1 or 3 / FDE has zero length / FDE is really a CIE / getSLEB128 |
| 142 | sub_28540 | 8 | 0 | - | - |
| 143 | sub_28548 | 8 | 0 | - | - |
| 144 | sub_28550 | 632 | 0 | abort, fflush, fprintf | getRegister / setRegister / unsupported arm64 register |
| 145 | sub_287c8 | 20 | 0 | - | - |
| 146 | sub_287dc | 16 | 0 | - | - |
| 147 | sub_287ec | 224 | 2 | memset | - |
| 148 | sub_288cc | 68 | 0 | - | - |
| 149 | sub_28910 | 12 | 0 | - | - |
| 150 | sub_2891c | 592 | 3 | dl_iterate_phdr, memset, pthread_rwlock_rdlock, pthread_rwlock_unlock | - |
| 151 | sub_28b6c | 12 | 0 | - | - |
| 152 | sub_28b78 | 11104 | 11 | abort, fflush, fprintf, free, fwrite, malloc, memcpy, memset, pthread_rwlock_rdlock, pthread_rwlock_unlock, pthread_rwlock_wrlock |  unexpectedly returned / .so: 0x%lx / Can't binary search on var / DW_EH_PE_aligned pointer e / DW_EH_PE_datarel is invali / DW_EH_PE_funcrel pointer e |
| 153 | sub_2b6d8 | 48 | 0 | - | unknown register |
| 154 | sub_2b708 | 144 | 0 | - | - |
| 155 | sub_2b798 | 968 | 0 | __system_property_get, abort, free, getauxval, malloc, memcpy, memset, pthread_getspecific, pthread_key_create, pthread_mutex_lock, pthread_mutex_unlock, pthread_once, pthread_setspecific, realloc, strncmp | exynos9810 / ro.arch |
| 156 | sub_2bb60 | 56 | 0 | - | - |