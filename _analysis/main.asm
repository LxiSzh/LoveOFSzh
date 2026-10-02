0x00fe5c  bti      c                                         
0x00fe60  mov      x1, x0                                    
0x00fe64  adrp     x0, #0xf000                               
0x00fe68  adrp     x2, #0x30000                              
0x00fe6c  add      x0, x0, #0xe48                            
0x00fe70  add      x2, x2, #0x880                            
0x00fe74  b        #0x2bbd0                                   ; -> sub_2bbd0
0x00fe78  adrp     x8, #0x30000                              
0x00fe7c  mov      w9, #1                                    
0x00fe80  strb     w9, [x8, #0x888]                          
0x00fe84  ret                                                
0x00fe88  str      d14, [sp, #-0xa0]!                        
0x00fe8c  stp      d13, d12, [sp, #0x10]                     
0x00fe90  stp      d11, d10, [sp, #0x20]                     
0x00fe94  stp      d9, d8, [sp, #0x30]                       
0x00fe98  stp      x29, x30, [sp, #0x40]                     
0x00fe9c  add      x29, sp, #0x40                            
0x00fea0  stp      x28, x27, [sp, #0x50]                     
0x00fea4  stp      x26, x25, [sp, #0x60]                     
0x00fea8  stp      x24, x23, [sp, #0x70]                     
0x00feac  stp      x22, x21, [sp, #0x80]                     
0x00feb0  stp      x20, x19, [sp, #0x90]                     
0x00feb4  ldrb     w8, [x0]                                  
0x00feb8  cbz      w8, #0x1004c                              
0x00febc  mov      x19, x0                                   
0x00fec0  mov      w9, wzr                                   
0x00fec4  mov      w10, #3                                   
0x00fec8  mov      w12, w8                                   
0x00fecc  mov      x11, x0                                   
0x00fed0  cmp      w12, #0xdf                                
0x00fed4  add      w9, w9, #1                                
0x00fed8  csinc    x12, x10, xzr, hi                         
0x00fedc  add      x11, x11, x12                             
0x00fee0  ldrb     w12, [x11]                                
0x00fee4  cbnz     w12, #0xfed0                              
0x00fee8  cbz      w8, #0x10018                              
0x00feec  scvtf    s8, w9                                    
0x00fef0  movi     d12, #0000000000000000                    
0x00fef4  adrp     x20, #0x8000                              
0x00fef8  mov      w22, wzr                                  
0x00fefc  mov      w23, #3                                   
0x00ff00  mov      w24, #0x43b40000                          
0x00ff04  mov      w25, #0x42700000                          
0x00ff08  fmov     s9, #-1.00000000                          
0x00ff0c  fmov     s10, #5.00000000                          
0x00ff10  mov      w26, #0x24                                
0x00ff14  mov      w27, #6                                   
0x00ff18  mov      w28, #0x42f00000                          
0x00ff1c  fmov     s11, #1.00000000                          
0x00ff20  add      x20, x20, #0xc7c                           ; "[38;5;%dm%.*s"
0x00ff24  b        #0xff7c                                    ; -> sub_ff7c
0x00ff28  fmov     s1, s0                                    
0x00ff2c  movi     d0, #0000000000000000                     
0x00ff30  fmov     s2, #1.00000000                           
0x00ff34  fmul     s1, s1, s10                               
0x00ff38  fmul     s2, s2, s10                               
0x00ff3c  fmul     s0, s0, s10                               
0x00ff40  mov      x0, x20                                   
0x00ff44  mov      w2, w21                                   
0x00ff48  mov      x3, x19                                   
0x00ff4c  fcvtzs   w8, s1                                    
0x00ff50  fcvtzs   w9, s2                                    
0x00ff54  fcvtzs   w10, s0                                   
0x00ff58  mul      w8, w8, w27                               
0x00ff5c  madd     w8, w9, w26, w8                           
0x00ff60  add      w8, w8, w10                               
0x00ff64  add      w1, w8, #0x10                             
0x00ff68  bl       #0x2bbe0                                   ; printf
0x00ff6c  add      x19, x19, w21, uxtw                       
0x00ff70  add      w22, w22, #1                              
0x00ff74  ldrb     w8, [x19]                                 
0x00ff78  cbz      w8, #0x10018                              
0x00ff7c  scvtf    s0, w22                                   
0x00ff80  fmov     s1, w24                                   
0x00ff84  fmov     s14, w25                                  
0x00ff88  cmp      w8, #0xdf                                 
0x00ff8c  csinc    w21, w23, wzr, hi                         
0x00ff90  fmul     s0, s0, s1                                
0x00ff94  fmov     s1, #2.00000000                           
0x00ff98  fdiv     s13, s0, s8                               
0x00ff9c  fdiv     s0, s13, s14                              
0x00ffa0  bl       #0x2bbf0                                   ; fmodf
0x00ffa4  fadd     s0, s0, s9                                
0x00ffa8  fcmp     s13, s14                                  
0x00ffac  fabs     s0, s0                                    
0x00ffb0  fsub     s0, s11, s0                               
0x00ffb4  b.mi     #0xff28                                   
0x00ffb8  fmov     s1, w28                                   
0x00ffbc  fcmp     s13, s1                                   
0x00ffc0  fmov     s1, #1.00000000                           
0x00ffc4  b.pl     #0xffd4                                   
0x00ffc8  fmov     s2, s0                                    
0x00ffcc  movi     d0, #0000000000000000                     
0x00ffd0  b        #0xff34                                    ; -> sub_ff34
0x00ffd4  mov      w8, #0x43340000                           
0x00ffd8  movi     d2, #0000000000000000                     
0x00ffdc  fmov     s3, w8                                    
0x00ffe0  fcmp     s13, s3                                   
0x00ffe4  b.mi     #0xff34                                   
0x00ffe8  mov      w8, #0x43960000                           
0x00ffec  fmov     s1, w8                                    
0x00fff0  mov      w8, #0x43700000                           
0x00fff4  fcmp     s13, s1                                   
0x00fff8  fmov     s1, w8                                    
0x00fffc  fcsel    s2, s0, s11, mi                           
0x010000  fcsel    s3, s11, s0, mi                           
0x010004  fcmp     s13, s1                                   
0x010008  fcsel    s2, s12, s2, mi                           
0x01000c  fcsel    s1, s0, s12, mi                           
0x010010  fcsel    s0, s11, s3, mi                           
0x010014  b        #0xff34                                    ; -> sub_ff34
0x010018  ldp      x20, x19, [sp, #0x90]                     
0x01001c  adrp     x0, #0x7000                               
0x010020  ldp      x22, x21, [sp, #0x80]                     
0x010024  add      x0, x0, #0xb53                             ; "[0m"
0x010028  ldp      x24, x23, [sp, #0x70]                     
0x01002c  ldp      x26, x25, [sp, #0x60]                     
0x010030  ldp      x28, x27, [sp, #0x50]                     
0x010034  ldp      x29, x30, [sp, #0x40]                     
0x010038  ldp      d9, d8, [sp, #0x30]                       
0x01003c  ldp      d11, d10, [sp, #0x20]                     
0x010040  ldp      d13, d12, [sp, #0x10]                     
0x010044  ldr      d14, [sp], #0xa0                          
0x010048  b        #0x2bc00                                   ; -> sub_2bc00
0x01004c  ldp      x20, x19, [sp, #0x90]                     
0x010050  mov      w0, #0xa                                  
0x010054  ldp      x22, x21, [sp, #0x80]                     
0x010058  ldp      x24, x23, [sp, #0x70]                     
0x01005c  ldp      x26, x25, [sp, #0x60]                     
0x010060  ldp      x28, x27, [sp, #0x50]                     
0x010064  ldp      x29, x30, [sp, #0x40]                     
0x010068  ldp      d9, d8, [sp, #0x30]                       
0x01006c  ldp      d11, d10, [sp, #0x20]                     
0x010070  ldp      d13, d12, [sp, #0x10]                     
0x010074  ldr      d14, [sp], #0xa0                          
0x010078  b        #0x2bc10                                   ; -> sub_2bc10
0x01007c  sub      sp, sp, #0x110                            
0x010080  stp      x29, x30, [sp, #0xf0]                     
0x010084  add      x29, sp, #0xf0                            
0x010088  stp      x28, x19, [sp, #0x100]                    
0x01008c  stp      x4, x5, [x29, #-0x70]                     
0x010090  sub      x10, x29, #0x70                           
0x010094  stp      x6, x7, [x29, #-0x60]                     
0x010098  mov      x12, #-0x20                               
0x01009c  stp      q0, q1, [sp]                              
0x0100a0  mov      x13, sp                                   
0x0100a4  stp      q2, q3, [sp, #0x20]                       
0x0100a8  add      x10, x10, #0x20                           
0x0100ac  stp      q4, q5, [sp, #0x40]                       
0x0100b0  movk     x12, #0xff80, lsl #32                     
0x0100b4  stp      q6, q7, [sp, #0x60]                       
0x0100b8  mrs      x19, tpidr_el0                            
0x0100bc  ldr      x9, [x19, #0x28]                          
0x0100c0  add      x13, x13, #0x80                           
0x0100c4  sub      x11, x29, #0x28                           
0x0100c8  mov      x8, x3                                    
0x0100cc  mov      x3, x1                                    
0x0100d0  sub      x5, x29, #0x50                            
0x0100d4  stur     x9, [x29, #-8]                            
0x0100d8  add      x9, x29, #0x20                            
0x0100dc  stp      x13, x12, [x29, #-0x18]                   
0x0100e0  mov      x1, x2                                    
0x0100e4  mov      w2, wzr                                   
0x0100e8  mov      x4, x8                                    
0x0100ec  stp      x9, x10, [x29, #-0x28]                    
0x0100f0  ldp      q0, q1, [x11]                             
0x0100f4  stp      q0, q1, [x29, #-0x50]                     
0x0100f8  bl       #0x2bc40                                   ; __vsnprintf_chk
0x0100fc  ldr      x8, [x19, #0x28]                          
0x010100  ldur     x9, [x29, #-8]                            
0x010104  cmp      x8, x9                                    
0x010108  b.ne     #0x1011c                                  
0x01010c  ldp      x28, x19, [sp, #0x100]                    
0x010110  ldp      x29, x30, [sp, #0xf0]                     
0x010114  add      sp, sp, #0x110                            
0x010118  ret                                                
0x01011c  bl       #0x2bc30                                   ; __stack_chk_fail
0x010120  stp      x29, x30, [sp, #-0x40]!                   
0x010124  stp      x28, x23, [sp, #0x10]                     
0x010128  mov      x29, sp                                   
0x01012c  stp      x22, x21, [sp, #0x20]                     
0x010130  stp      x20, x19, [sp, #0x30]                     
0x010134  sub      sp, sp, #0x450                            
0x010138  mrs      x22, tpidr_el0                            
0x01013c  adrp     x3, #0x8000                               
0x010140  mov      x19, x1                                   
0x010144  ldr      x8, [x22, #0x28]                          
0x010148  mov      w4, w0                                    
0x01014c  add      x3, x3, #0x4e4                             ; "/proc/%d/maps"
0x010150  sub      x0, x29, #0x48                            
0x010154  mov      w1, #0x40                                 
0x010158  mov      w2, #0x40                                 
0x01015c  stur     x8, [x29, #-8]                            
0x010160  str      xzr, [sp]                                 
0x010164  bl       #0x1007c                                   ; -> sub_1007c
0x010168  adrp     x1, #0x8000                               
0x01016c  sub      x0, x29, #0x48                            
0x010170  add      x1, x1, #0xa38                             ; "r"
0x010174  bl       #0x2bca0                                   ; fopen
0x010178  cbz      x0, #0x10204                              
0x01017c  mov      x20, x0                                   
0x010180  add      x0, sp, #8                                
0x010184  mov      w1, #0x400                                
0x010188  mov      x2, x20                                   
0x01018c  bl       #0x2bcb0                                   ; fgets
0x010190  cbz      x0, #0x101f8                              
0x010194  adrp     x21, #0x7000                              
0x010198  mov      w23, wzr                                  
0x01019c  add      x21, x21, #0xcb7                           ; "[anon:.bss]"
0x0101a0  b        #0x101b8                                   ; -> sub_101b8
0x0101a4  add      x0, sp, #8                                
0x0101a8  mov      w1, #0x400                                
0x0101ac  mov      x2, x20                                   
0x0101b0  bl       #0x2bcb0                                   ; fgets
0x0101b4  cbz      x0, #0x101f8                              
0x0101b8  add      x0, sp, #8                                
0x0101bc  mov      x1, x19                                   
0x0101c0  bl       #0x2bcc0                                   ; strstr
0x0101c4  cmp      x0, #0                                    
0x0101c8  cset     w8, ne                                    
0x0101cc  orr      w23, w8, w23                              
0x0101d0  tbz      w23, #0, #0x101a4                         
0x0101d4  add      x0, sp, #8                                
0x0101d8  mov      x1, x21                                   
0x0101dc  bl       #0x2bcc0                                   ; strstr
0x0101e0  cbz      x0, #0x101a4                              
0x0101e4  adrp     x1, #0x7000                               
0x0101e8  add      x0, sp, #8                                
0x0101ec  add      x1, x1, #0xbf1                             ; "%lX"
0x0101f0  mov      x2, sp                                    
0x0101f4  bl       #0x2bcd0                                   ; sscanf
0x0101f8  mov      x0, x20                                   
0x0101fc  bl       #0x2bce0                                   ; fclose
0x010200  ldr      x0, [sp]                                  
0x010204  ldr      x8, [x22, #0x28]                          
0x010208  ldur     x9, [x29, #-8]                            
0x01020c  cmp      x8, x9                                    
0x010210  b.ne     #0x1022c                                  
0x010214  add      sp, sp, #0x450                            
0x010218  ldp      x20, x19, [sp, #0x30]                     
0x01021c  ldp      x22, x21, [sp, #0x20]                     
0x010220  ldp      x28, x23, [sp, #0x10]                     
0x010224  ldp      x29, x30, [sp], #0x40                     
0x010228  ret                                                
0x01022c  bl       #0x2bc30                                   ; __stack_chk_fail
0x010230  sub      sp, sp, #0x60                             
0x010234  stp      x29, x30, [sp, #0x30]                     
0x010238  add      x29, sp, #0x30                            
0x01023c  str      x21, [sp, #0x40]                          
0x010240  stp      x20, x19, [sp, #0x50]                     
0x010244  mrs      x19, tpidr_el0                            
0x010248  adrp     x9, #0x30000                              
0x01024c  ldr      x8, [x19, #0x28]                          
0x010250  stur     x8, [x29, #-8]                            
0x010254  ldrb     w8, [x9, #0x8a0]                          
0x010258  cmp      w8, #1                                    
0x01025c  b.ne     #0x10448                                  
0x010260  adrp     x8, #0x30000                              
0x010264  ldr      x8, [x8, #0x8a8]                          
0x010268  cbz      x8, #0x10448                              
0x01026c  adrp     x20, #0x30000                             
0x010270  mov      x9, sp                                    
0x010274  mov      w11, #8                                   
0x010278  add      x8, x8, #0x56c, lsl #12                   
0x01027c  add      x8, x8, #0xff0                            
0x010280  add      x2, sp, #8                                
0x010284  ldr      x10, [x20, #0x890]                        
0x010288  mov      w1, #0x801                                
0x01028c  str      x8, [sp, #0x10]                           
0x010290  ldr      w12, [x10, #0x14]                         
0x010294  stp      x9, x11, [sp, #0x18]                      
0x010298  ldr      w0, [x10, #0x10]                          
0x01029c  str      w12, [sp, #8]                             
0x0102a0  bl       #0x2bc90                                   ; ioctl
0x0102a4  cbnz     w0, #0x10448                              
0x0102a8  ldr      x8, [sp]                                  
0x0102ac  cbz      x8, #0x10448                              
0x0102b0  ldr      x9, [x20, #0x890]                         
0x0102b4  mov      x10, sp                                   
0x0102b8  mov      w11, #8                                   
0x0102bc  add      x8, x8, #0x30                             
0x0102c0  add      x2, sp, #8                                
0x0102c4  mov      w1, #0x801                                
0x0102c8  ldr      w12, [x9, #0x14]                          
0x0102cc  stp      x10, x11, [sp, #0x18]                     
0x0102d0  ldr      w0, [x9, #0x10]                           
0x0102d4  str      x8, [sp, #0x10]                           
0x0102d8  str      w12, [sp, #8]                             
0x0102dc  bl       #0x2bc90                                   ; ioctl
0x0102e0  cbnz     w0, #0x10448                              
0x0102e4  ldr      x8, [sp]                                  
0x0102e8  cbz      x8, #0x10448                              
0x0102ec  ldr      x9, [x20, #0x890]                         
0x0102f0  mov      x10, sp                                   
0x0102f4  mov      w11, #8                                   
0x0102f8  add      x8, x8, #0x4b8                            
0x0102fc  add      x2, sp, #8                                
0x010300  mov      w1, #0x801                                
0x010304  ldr      w12, [x9, #0x14]                          
0x010308  stp      x10, x11, [sp, #0x18]                     
0x01030c  ldr      w0, [x9, #0x10]                           
0x010310  str      x8, [sp, #0x10]                           
0x010314  str      w12, [sp, #8]                             
0x010318  bl       #0x2bc90                                   ; ioctl
0x01031c  cbnz     w0, #0x10448                              
0x010320  ldr      x8, [sp]                                  
0x010324  cbz      x8, #0x10448                              
0x010328  ldr      x9, [x20, #0x890]                         
0x01032c  mov      x10, sp                                   
0x010330  mov      w12, #8                                   
0x010334  mov      w11, #0x2af0                              
0x010338  add      x8, x8, x11                               
0x01033c  add      x2, sp, #8                                
0x010340  ldr      w11, [x9, #0x14]                          
0x010344  mov      w1, #0x801                                
0x010348  stp      x10, x12, [sp, #0x18]                     
0x01034c  ldr      w0, [x9, #0x10]                           
0x010350  str      x8, [sp, #0x10]                           
0x010354  str      w11, [sp, #8]                             
0x010358  bl       #0x2bc90                                   ; ioctl
0x01035c  cbnz     w0, #0x10448                              
0x010360  ldr      x8, [sp]                                  
0x010364  cbz      x8, #0x10448                              
0x010368  ldr      x9, [x20, #0x890]                         
0x01036c  mov      x10, sp                                   
0x010370  mov      w11, #8                                   
0x010374  add      x8, x8, #0x868                            
0x010378  add      x2, sp, #8                                
0x01037c  mov      w1, #0x801                                
0x010380  ldr      w12, [x9, #0x14]                          
0x010384  stp      x10, x11, [sp, #0x18]                     
0x010388  ldr      w0, [x9, #0x10]                           
0x01038c  str      x8, [sp, #0x10]                           
0x010390  str      w12, [sp, #8]                             
0x010394  bl       #0x2bc90                                   ; ioctl
0x010398  cbnz     w0, #0x10448                              
0x01039c  ldr      x8, [sp]                                  
0x0103a0  cbz      x8, #0x10448                              
0x0103a4  adds     x21, x8, #0xc2c                           
0x0103a8  b.eq     #0x10448                                  
0x0103ac  ldr      x8, [x20, #0x890]                         
0x0103b0  mov      x9, sp                                    
0x0103b4  mov      w10, #4                                   
0x0103b8  add      x2, sp, #8                                
0x0103bc  mov      w1, #0x801                                
0x0103c0  str      x21, [sp, #0x10]                          
0x0103c4  ldr      w11, [x8, #0x14]                          
0x0103c8  stp      x9, x10, [sp, #0x18]                      
0x0103cc  ldr      w0, [x8, #0x10]                           
0x0103d0  str      w11, [sp, #8]                             
0x0103d4  bl       #0x2bc90                                   ; ioctl
0x0103d8  movi     d0, #0000000000000000                     
0x0103dc  ldr      s1, [sp]                                  
0x0103e0  cmp      w0, #0                                    
0x0103e4  fcsel    s0, s1, s0, eq                            
0x0103e8  fcmp     s0, #0.0                                  
0x0103ec  b.eq     #0x10448                                  
0x0103f0  mov      w8, #0xcccd                               
0x0103f4  movk     w8, #0x3e4c, lsl #16                      
0x0103f8  fmov     s1, w8                                    
0x0103fc  fcmp     s0, s1                                    
0x010400  b.lt     #0x10418                                  
0x010404  mov      w9, #0x999a                               
0x010408  movk     w9, #0x3e99, lsl #16                      
0x01040c  fmov     s1, w9                                    
0x010410  fcmp     s0, s1                                    
0x010414  b.ls     #0x10448                                  
0x010418  ldr      x9, [x20, #0x890]                         
0x01041c  mov      x10, sp                                   
0x010420  mov      w11, #4                                   
0x010424  add      x2, sp, #8                                
0x010428  mov      w1, #0x802                                
0x01042c  str      x21, [sp, #0x10]                          
0x010430  ldr      w12, [x9, #0x14]                          
0x010434  str      w8, [sp]                                  
0x010438  stp      x10, x11, [sp, #0x18]                     
0x01043c  ldr      w0, [x9, #0x10]                           
0x010440  str      w12, [sp, #8]                             
0x010444  bl       #0x2bc90                                   ; ioctl
0x010448  ldr      x8, [x19, #0x28]                          
0x01044c  ldur     x9, [x29, #-8]                            
0x010450  cmp      x8, x9                                    
0x010454  b.ne     #0x1046c                                  
0x010458  ldp      x20, x19, [sp, #0x50]                     
0x01045c  ldp      x29, x30, [sp, #0x30]                     
0x010460  ldr      x21, [sp, #0x40]                          
0x010464  add      sp, sp, #0x60                             
0x010468  ret                                                
0x01046c  bl       #0x2bc30                                   ; __stack_chk_fail
0x010470  sub      sp, sp, #0x60                             
0x010474  stp      x29, x30, [sp, #0x30]                     
0x010478  add      x29, sp, #0x30                            
0x01047c  stp      x22, x21, [sp, #0x40]                     
0x010480  stp      x20, x19, [sp, #0x50]                     
0x010484  mrs      x19, tpidr_el0                            
0x010488  adrp     x9, #0x30000                              
0x01048c  ldr      x8, [x19, #0x28]                          
0x010490  stur     x8, [x29, #-8]                            
0x010494  ldrb     w8, [x9, #0x8b0]                          
0x010498  cmp      w8, #1                                    
0x01049c  b.ne     #0x10614                                  
0x0104a0  adrp     x20, #0x30000                             
0x0104a4  ldr      x8, [x20, #0x8a8]                         
0x0104a8  cbz      x8, #0x10614                              
0x0104ac  adrp     x21, #0x30000                             
0x0104b0  mov      x9, sp                                    
0x0104b4  mov      w11, #8                                   
0x0104b8  add      x8, x8, #0x56c, lsl #12                   
0x0104bc  add      x8, x8, #0xff0                            
0x0104c0  add      x2, sp, #8                                
0x0104c4  ldr      x10, [x21, #0x890]                        
0x0104c8  mov      w1, #0x801                                
0x0104cc  str      x8, [sp, #0x10]                           
0x0104d0  ldr      w12, [x10, #0x14]                         
0x0104d4  stp      x9, x11, [sp, #0x18]                      
0x0104d8  ldr      w0, [x10, #0x10]                          
0x0104dc  str      w12, [sp, #8]                             
0x0104e0  bl       #0x2bc90                                   ; ioctl
0x0104e4  cbnz     w0, #0x10614                              
0x0104e8  ldr      x8, [sp]                                  
0x0104ec  cbz      x8, #0x10614                              
0x0104f0  ldr      x9, [x21, #0x890]                         
0x0104f4  mov      x10, sp                                   
0x0104f8  mov      w11, #8                                   
0x0104fc  add      x8, x8, #0x30                             
0x010500  add      x2, sp, #8                                
0x010504  mov      w1, #0x801                                
0x010508  ldr      w12, [x9, #0x14]                          
0x01050c  stp      x10, x11, [sp, #0x18]                     
0x010510  ldr      w0, [x9, #0x10]                           
0x010514  str      x8, [sp, #0x10]                           
0x010518  str      w12, [sp, #8]                             
0x01051c  bl       #0x2bc90                                   ; ioctl
0x010520  cbnz     w0, #0x10614                              
0x010524  ldr      x8, [sp]                                  
0x010528  cbz      x8, #0x10614                              
0x01052c  ldr      x9, [x21, #0x890]                         
0x010530  mov      x10, sp                                   
0x010534  mov      w11, #8                                   
0x010538  add      x8, x8, #0x4b8                            
0x01053c  add      x2, sp, #8                                
0x010540  mov      w1, #0x801                                
0x010544  ldr      w12, [x9, #0x14]                          
0x010548  stp      x10, x11, [sp, #0x18]                     
0x01054c  ldr      w0, [x9, #0x10]                           
0x010550  str      x8, [sp, #0x10]                           
0x010554  str      w12, [sp, #8]                             
0x010558  bl       #0x2bc90                                   ; ioctl
0x01055c  cbnz     w0, #0x10614                              
0x010560  ldr      x8, [sp]                                  
0x010564  cbz      x8, #0x10614                              
0x010568  mov      w9, #0x1840                               
0x01056c  adds     x8, x8, x9                                
0x010570  b.eq     #0x10614                                  
0x010574  ldr      x9, [x21, #0x890]                         
0x010578  mov      x22, sp                                   
0x01057c  mov      w10, #4                                   
0x010580  add      x2, sp, #8                                
0x010584  mov      w1, #0x801                                
0x010588  str      x8, [sp, #0x10]                           
0x01058c  ldr      w11, [x9, #0x14]                          
0x010590  stp      x22, x10, [sp, #0x18]                     
0x010594  ldr      w0, [x9, #0x10]                           
0x010598  str      w11, [sp, #8]                             
0x01059c  bl       #0x2bc90                                   ; ioctl
0x0105a0  movi     d0, #0000000000000000                     
0x0105a4  ldr      s1, [sp]                                  
0x0105a8  cmp      w0, #0                                    
0x0105ac  ldr      x8, [x20, #0x8a8]                         
0x0105b0  mov      w10, #4                                   
0x0105b4  fcsel    s0, s1, s0, eq                            
0x0105b8  add      x9, x8, #0x193, lsl #12                   
0x0105bc  ldr      x8, [x21, #0x890]                         
0x0105c0  add      x9, x9, #0xa10                            
0x0105c4  fcmp     s0, #0.0                                  
0x0105c8  b.eq     #0x105f0                                  
0x0105cc  mov      w11, #0xcccd                              
0x0105d0  ldr      w12, [x8, #0x14]                          
0x0105d4  movk     w11, #0xbccc, lsl #16                     
0x0105d8  stp      x22, x10, [sp, #0x18]                     
0x0105dc  ldr      w0, [x8, #0x10]                           
0x0105e0  str      x9, [sp, #0x10]                           
0x0105e4  str      w12, [sp, #8]                             
0x0105e8  str      w11, [sp]                                 
0x0105ec  b        #0x10608                                   ; -> sub_10608
0x0105f0  ldr      w11, [x8, #0x14]                          
0x0105f4  stp      x22, x10, [sp, #0x18]                     
0x0105f8  ldr      w0, [x8, #0x10]                           
0x0105fc  str      x9, [sp, #0x10]                           
0x010600  str      wzr, [sp]                                 
0x010604  str      w11, [sp, #8]                             
0x010608  add      x2, sp, #8                                
0x01060c  mov      w1, #0x802                                
0x010610  bl       #0x2bc90                                   ; ioctl
0x010614  ldr      x8, [x19, #0x28]                          
0x010618  ldur     x9, [x29, #-8]                            
0x01061c  cmp      x8, x9                                    
0x010620  b.ne     #0x10638                                  
0x010624  ldp      x20, x19, [sp, #0x50]                     
0x010628  ldp      x22, x21, [sp, #0x40]                     
0x01062c  ldp      x29, x30, [sp, #0x30]                     
0x010630  add      sp, sp, #0x60                             
0x010634  ret                                                
0x010638  bl       #0x2bc30                                   ; __stack_chk_fail
0x01063c  sub      sp, sp, #0x60                             
0x010640  stp      x29, x30, [sp, #0x30]                     
0x010644  add      x29, sp, #0x30                            
0x010648  stp      x22, x21, [sp, #0x40]                     
0x01064c  stp      x20, x19, [sp, #0x50]                     
0x010650  mrs      x20, tpidr_el0                            
0x010654  adrp     x19, #0x7000                              
0x010658  ldr      x8, [x20, #0x28]                          
0x01065c  adrp     x21, #0x30000                             
0x010660  mov      w22, #0x3837                              
0x010664  add      x19, x19, #0xef3                           ; "%s"
0x010668  stur     x8, [x29, #-8]                            
0x01066c  ldrb     w8, [x21, #0x8b4]                         
0x010670  cmp      w8, #1                                    
0x010674  b.ne     #0x106a4                                  
0x010678  add      x1, sp, #8                                
0x01067c  mov      x0, x19                                   
0x010680  bl       #0x2bcf0                                   ; scanf
0x010684  cmp      w0, #1                                    
0x010688  b.ne     #0x106a4                                  
0x01068c  ldrh     w8, [sp, #8]                              
0x010690  ldrb     w9, [sp, #0xa]                            
0x010694  eor      w8, w8, w22                               
0x010698  orr      w8, w8, w9                                
0x01069c  cbnz     w8, #0x1066c                              
0x0106a0  strb     wzr, [x21, #0x8b4]                        
0x0106a4  ldr      x8, [x20, #0x28]                          
0x0106a8  ldur     x9, [x29, #-8]                            
0x0106ac  cmp      x8, x9                                    
0x0106b0  b.ne     #0x106cc                                  
0x0106b4  ldp      x20, x19, [sp, #0x50]                     
0x0106b8  mov      x0, xzr                                   
0x0106bc  ldp      x22, x21, [sp, #0x40]                     
0x0106c0  ldp      x29, x30, [sp, #0x30]                     
0x0106c4  add      sp, sp, #0x60                             
0x0106c8  ret                                                
0x0106cc  bl       #0x2bc30                                   ; __stack_chk_fail
0x0106d0  stp      d9, d8, [sp, #-0x40]!                     
0x0106d4  stp      x29, x30, [sp, #0x10]                     
0x0106d8  add      x29, sp, #0x10                            
0x0106dc  str      x21, [sp, #0x20]                          
0x0106e0  stp      x20, x19, [sp, #0x30]                     
0x0106e4  mov      w20, w1                                   
0x0106e8  mov      w21, w0                                   
0x0106ec  adrp     x0, #0x8000                               
0x0106f0  adrp     x1, #0x8000                               
0x0106f4  add      x0, x0, #0x661                             ; "范围配置.h"
0x0106f8  add      x1, x1, #0x765                             ; "w"
0x0106fc  fmov     s8, s1                                    
0x010700  fmov     s9, s0                                    
0x010704  bl       #0x2bca0                                   ; fopen
0x010708  cbz      x0, #0x10774                              
0x01070c  adrp     x1, #0x9000                               
0x010710  mov      w2, w21                                   
0x010714  add      x1, x1, #0x533                             ; "头部范围=%d
"
0x010718  mov      x19, x0                                   
0x01071c  bl       #0x2bd00                                   ; fprintf
0x010720  adrp     x1, #0x8000                               
0x010724  mov      x0, x19                                   
0x010728  add      x1, x1, #0x4f2                             ; "身体范围=%d
"
0x01072c  mov      w2, w20                                   
0x010730  bl       #0x2bd00                                   ; fprintf
0x010734  fcvt     d0, s9                                    
0x010738  adrp     x1, #0x9000                               
0x01073c  add      x1, x1, #0x9f                              ; "静态广角=%g
"
0x010740  mov      x0, x19                                   
0x010744  bl       #0x2bd00                                   ; fprintf
0x010748  fcvt     d0, s8                                    
0x01074c  adrp     x1, #0x8000                               
0x010750  add      x1, x1, #0x78                              ; "动态广角=%g
"
0x010754  mov      x0, x19                                   
0x010758  bl       #0x2bd00                                   ; fprintf
0x01075c  mov      x0, x19                                   
0x010760  ldr      x21, [sp, #0x20]                          
0x010764  ldp      x20, x19, [sp, #0x30]                     
0x010768  ldp      x29, x30, [sp, #0x10]                     
0x01076c  ldp      d9, d8, [sp], #0x40                       
0x010770  b        #0x2bce0                                   ; -> sub_2bce0
0x010774  ldp      x20, x19, [sp, #0x30]                     
0x010778  ldp      x29, x30, [sp, #0x10]                     
0x01077c  ldr      x21, [sp, #0x20]                          
0x010780  ldp      d9, d8, [sp], #0x40                       
0x010784  ret                                                
0x010788  sub      sp, sp, #0x100                            
0x01078c  stp      x29, x30, [sp, #0xa0]                     
0x010790  add      x29, sp, #0xa0                            
0x010794  stp      x28, x27, [sp, #0xb0]                     
0x010798  stp      x26, x25, [sp, #0xc0]                     
0x01079c  stp      x24, x23, [sp, #0xd0]                     
0x0107a0  stp      x22, x21, [sp, #0xe0]                     
0x0107a4  stp      x20, x19, [sp, #0xf0]                     
0x0107a8  mrs      x20, tpidr_el0                            
0x0107ac  adrp     x25, #0x30000                             
0x0107b0  ldr      x8, [x20, #0x28]                          
0x0107b4  mov      w9, #0x14                                 
0x0107b8  adrp     x0, #0x8000                               
0x0107bc  adrp     x1, #0x8000                               
0x0107c0  adrp     x26, #0x30000                             
0x0107c4  mov      w10, #0xa                                 
0x0107c8  stur     x8, [x29, #-8]                            
0x0107cc  mov      w8, #0x999a                               
0x0107d0  adrp     x22, #0x30000                             
0x0107d4  movk     w8, #0x3f99, lsl #16                      
0x0107d8  str      w9, [x25, #0x810]                         
0x0107dc  adrp     x21, #0x30000                             
0x0107e0  mov      w9, #0x42dc0000                           
0x0107e4  add      x0, x0, #0x661                             ; "范围配置.h"
0x0107e8  add      x1, x1, #0xa38                             ; "r"
0x0107ec  str      w10, [x26, #0x814]                        
0x0107f0  str      w8, [x22, #0x818]                         
0x0107f4  str      w9, [x21, #0x81c]                         
0x0107f8  bl       #0x2bca0                                   ; fopen
0x0107fc  cbz      x0, #0x10908                              
0x010800  mov      x19, x0                                   
0x010804  add      x0, sp, #0x18                             
0x010808  mov      w1, #0x80                                 
0x01080c  mov      x2, x19                                   
0x010810  str      x20, [sp, #8]                             
0x010814  bl       #0x2bcb0                                   ; fgets
0x010818  cbz      x0, #0x10948                              
0x01081c  adrp     x20, #0x8000                              
0x010820  adrp     x21, #0x8000                              
0x010824  adrp     x22, #0x8000                              
0x010828  mov      w23, wzr                                  
0x01082c  mov      w27, wzr                                  
0x010830  mov      w24, wzr                                  
0x010834  mov      w28, wzr                                  
0x010838  add      x20, x20, #0x89                            ; "头部范围=%d"
0x01083c  add      x21, x21, #0x99                            ; "身体范围=%d"
0x010840  add      x22, x22, #0x825                           ; "静态广角=%f"
0x010844  b        #0x10868                                   ; -> sub_10868
0x010848  ldr      w8, [sp, #0x14]                           
0x01084c  mov      w28, #1                                   
0x010850  str      w8, [x25, #0x810]                         
0x010854  add      x0, sp, #0x18                             
0x010858  mov      w1, #0x80                                 
0x01085c  mov      x2, x19                                   
0x010860  bl       #0x2bcb0                                   ; fgets
0x010864  cbz      x0, #0x10958                              
0x010868  add      x0, sp, #0x18                             
0x01086c  add      x2, sp, #0x14                             
0x010870  mov      x1, x20                                   
0x010874  str      xzr, [sp, #0x10]                          
0x010878  bl       #0x2bcd0                                   ; sscanf
0x01087c  cmp      w0, #1                                    
0x010880  b.eq     #0x10848                                  
0x010884  add      x0, sp, #0x18                             
0x010888  add      x2, sp, #0x14                             
0x01088c  mov      x1, x21                                   
0x010890  bl       #0x2bcd0                                   ; sscanf
0x010894  cmp      w0, #1                                    
0x010898  b.ne     #0x108ac                                  
0x01089c  ldr      w8, [sp, #0x14]                           
0x0108a0  mov      w24, #1                                   
0x0108a4  str      w8, [x26, #0x814]                         
0x0108a8  b        #0x10854                                   ; -> sub_10854
0x0108ac  add      x0, sp, #0x18                             
0x0108b0  add      x2, sp, #0x10                             
0x0108b4  mov      x1, x22                                   
0x0108b8  bl       #0x2bcd0                                   ; sscanf
0x0108bc  cmp      w0, #1                                    
0x0108c0  b.ne     #0x108d8                                  
0x0108c4  ldr      s0, [sp, #0x10]                           
0x0108c8  adrp     x8, #0x30000                              
0x0108cc  mov      w27, #1                                   
0x0108d0  str      s0, [x8, #0x818]                          
0x0108d4  b        #0x10854                                   ; -> sub_10854
0x0108d8  adrp     x1, #0x7000                               
0x0108dc  add      x0, sp, #0x18                             
0x0108e0  add      x2, sp, #0x10                             
0x0108e4  add      x1, x1, #0xd1c                             ; "动态广角=%f"
0x0108e8  bl       #0x2bcd0                                   ; sscanf
0x0108ec  cmp      w0, #1                                    
0x0108f0  b.ne     #0x10854                                  
0x0108f4  ldr      s0, [sp, #0x10]                           
0x0108f8  mov      w23, #1                                   
0x0108fc  adrp     x8, #0x30000                              
0x010900  str      s0, [x8, #0x81c]                          
0x010904  b        #0x10854                                   ; -> sub_10854
0x010908  ldr      w0, [x25, #0x810]                         
0x01090c  ldr      w1, [x26, #0x814]                         
0x010910  ldr      s0, [x22, #0x818]                         
0x010914  ldr      s1, [x21, #0x81c]                         
0x010918  bl       #0x106d0                                   ; -> sub_106d0
0x01091c  ldr      s0, [x22, #0x818]                         
0x010920  adrp     x0, #0x8000                               
0x010924  ldr      s1, [x21, #0x81c]                         
0x010928  add      x0, x0, #0xeca                             ; "[38;5;46m读取配置成功: 
头部范围=%d 身体范围=%d
静态广角=%g 动态广角=%g
[0m"
0x01092c  ldr      w1, [x25, #0x810]                         
0x010930  fcvt     d0, s0                                    
0x010934  ldr      w2, [x26, #0x814]                         
0x010938  fcvt     d1, s1                                    
0x01093c  bl       #0x2bbe0                                   ; printf
0x010940  ldr      x8, [x20, #0x28]                          
0x010944  b        #0x10a00                                   ; -> sub_10a00
0x010948  mov      w28, wzr                                  
0x01094c  mov      w24, wzr                                  
0x010950  mov      w27, wzr                                  
0x010954  mov      w23, wzr                                  
0x010958  mov      x0, x19                                   
0x01095c  bl       #0x2bce0                                   ; fclose
0x010960  ldr      x19, [sp, #8]                             
0x010964  adrp     x20, #0x30000                             
0x010968  adrp     x21, #0x30000                             
0x01096c  cbz      w28, #0x1097c                             
0x010970  cbz      w24, #0x1097c                             
0x010974  cbz      w27, #0x1097c                             
0x010978  cbnz     w23, #0x109d8                             
0x01097c  cbz      w28, #0x10994                             
0x010980  cbz      w24, #0x109a0                             
0x010984  cbz      w27, #0x109ac                             
0x010988  cbz      w23, #0x109bc                             
0x01098c  ldr      s1, [x20, #0x81c]                         
0x010990  b        #0x109c8                                   ; -> sub_109c8
0x010994  mov      w8, #0x14                                 
0x010998  str      w8, [x25, #0x810]                         
0x01099c  cbnz     w24, #0x10984                             
0x0109a0  mov      w8, #0xa                                  
0x0109a4  str      w8, [x26, #0x814]                         
0x0109a8  cbnz     w27, #0x10988                             
0x0109ac  mov      w8, #0x999a                               
0x0109b0  movk     w8, #0x3f99, lsl #16                      
0x0109b4  str      w8, [x21, #0x818]                         
0x0109b8  cbnz     w23, #0x1098c                             
0x0109bc  mov      w8, #0x42dc0000                           
0x0109c0  fmov     s1, w8                                    
0x0109c4  str      w8, [x20, #0x81c]                         
0x0109c8  ldr      w0, [x25, #0x810]                         
0x0109cc  ldr      w1, [x26, #0x814]                         
0x0109d0  ldr      s0, [x21, #0x818]                         
0x0109d4  bl       #0x106d0                                   ; -> sub_106d0
0x0109d8  ldr      s0, [x21, #0x818]                         
0x0109dc  adrp     x0, #0x8000                               
0x0109e0  ldr      s1, [x20, #0x81c]                         
0x0109e4  add      x0, x0, #0xeca                             ; "[38;5;46m读取配置成功: 
头部范围=%d 身体范围=%d
静态广角=%g 动态广角=%g
[0m"
0x0109e8  ldr      w1, [x25, #0x810]                         
0x0109ec  fcvt     d0, s0                                    
0x0109f0  ldr      w2, [x26, #0x814]                         
0x0109f4  fcvt     d1, s1                                    
0x0109f8  bl       #0x2bbe0                                   ; printf
0x0109fc  ldr      x8, [x19, #0x28]                          
0x010a00  ldur     x9, [x29, #-8]                            
0x010a04  cmp      x8, x9                                    
0x010a08  b.ne     #0x10a2c                                  
0x010a0c  ldp      x20, x19, [sp, #0xf0]                     
0x010a10  ldp      x22, x21, [sp, #0xe0]                     
0x010a14  ldp      x24, x23, [sp, #0xd0]                     
0x010a18  ldp      x26, x25, [sp, #0xc0]                     
0x010a1c  ldp      x28, x27, [sp, #0xb0]                     
0x010a20  ldp      x29, x30, [sp, #0xa0]                     
0x010a24  add      sp, sp, #0x100                            
0x010a28  ret                                                
0x010a2c  bl       #0x2bc30                                   ; __stack_chk_fail
0x010a30  sub      sp, sp, #0x60                             
0x010a34  stp      x29, x30, [sp, #0x30]                     
0x010a38  add      x29, sp, #0x30                            
0x010a3c  str      x21, [sp, #0x40]                          
0x010a40  stp      x20, x19, [sp, #0x50]                     
0x010a44  mrs      x19, tpidr_el0                            
0x010a48  adrp     x20, #0x30000                             
0x010a4c  ldr      x8, [x19, #0x28]                          
0x010a50  adrp     x9, #0x7000                               
0x010a54  add      x9, x9, #0xd2c                             ; "libUE4.so"
0x010a58  add      x2, sp, #8                                
0x010a5c  mov      w1, #0x803                                
0x010a60  stur     x8, [x29, #-8]                            
0x010a64  ldr      x8, [x20, #0x890]                         
0x010a68  ldr      w10, [x8, #0x14]                          
0x010a6c  stp      x9, xzr, [sp, #0x10]                      
0x010a70  ldr      w0, [x8, #0x10]                           
0x010a74  str      w10, [sp, #8]                             
0x010a78  bl       #0x2bc90                                   ; ioctl
0x010a7c  ldr      x8, [sp, #0x18]                           
0x010a80  cmp      w0, #0                                    
0x010a84  ccmp     x8, #0, #4, eq                            
0x010a88  b.ne     #0x10a9c                                  
0x010a8c  adrp     x0, #0x8000                               
0x010a90  add      x0, x0, #0x2f5                             ; "[38;5;196m修改失败
[0m"
0x010a94  bl       #0x2bbe0                                   ; printf
0x010a98  b        #0x10af4                                   ; -> sub_10af4
0x010a9c  ldr      x9, [x20, #0x890]                         
0x010aa0  add      x10, sp, #4                               
0x010aa4  mov      w12, #4                                   
0x010aa8  adrp     x21, #0x30000                             
0x010aac  mov      w11, #0x3b8                               
0x010ab0  add      x2, sp, #8                                
0x010ab4  movk     w11, #0x37c, lsl #16                      
0x010ab8  mov      w1, #0x802                                
0x010abc  add      x8, x8, x11                               
0x010ac0  ldr      w11, [x9, #0x14]                          
0x010ac4  stp      x10, x12, [sp, #0x18]                     
0x010ac8  ldr      s0, [x21, #0x818]                         
0x010acc  ldr      w0, [x9, #0x10]                           
0x010ad0  str      x8, [sp, #0x10]                           
0x010ad4  str      s0, [sp, #4]                              
0x010ad8  str      w11, [sp, #8]                             
0x010adc  bl       #0x2bc90                                   ; ioctl
0x010ae0  ldr      s0, [x21, #0x818]                         
0x010ae4  adrp     x0, #0x7000                               
0x010ae8  add      x0, x0, #0xd36                             ; "[38;5;46m修改成功 (静态广角=%g)
[0m"
0x010aec  fcvt     d0, s0                                    
0x010af0  bl       #0x2bbe0                                   ; printf
0x010af4  ldr      x8, [x19, #0x28]                          
0x010af8  ldur     x9, [x29, #-8]                            
0x010afc  cmp      x8, x9                                    
0x010b00  b.ne     #0x10b18                                  
0x010b04  ldp      x20, x19, [sp, #0x50]                     
0x010b08  ldp      x29, x30, [sp, #0x30]                     
0x010b0c  ldr      x21, [sp, #0x40]                          
0x010b10  add      sp, sp, #0x60                             
0x010b14  ret                                                
0x010b18  bl       #0x2bc30                                   ; __stack_chk_fail
0x010b1c  sub      sp, sp, #0x60                             
0x010b20  stp      x29, x30, [sp, #0x30]                     
0x010b24  add      x29, sp, #0x30                            
0x010b28  str      x21, [sp, #0x40]                          
0x010b2c  stp      x20, x19, [sp, #0x50]                     
0x010b30  mrs      x19, tpidr_el0                            
0x010b34  adrp     x9, #0x30000                              
0x010b38  ldr      x8, [x19, #0x28]                          
0x010b3c  stur     x8, [x29, #-8]                            
0x010b40  ldr      x8, [x9, #0x8a8]                          
0x010b44  cbz      x8, #0x10c9c                              
0x010b48  adrp     x20, #0x30000                             
0x010b4c  mov      x9, sp                                    
0x010b50  mov      w11, #8                                   
0x010b54  add      x8, x8, #0x56c, lsl #12                   
0x010b58  add      x8, x8, #0xff0                            
0x010b5c  add      x2, sp, #8                                
0x010b60  ldr      x10, [x20, #0x890]                        
0x010b64  mov      w1, #0x801                                
0x010b68  str      x8, [sp, #0x10]                           
0x010b6c  ldr      w12, [x10, #0x14]                         
0x010b70  stp      x9, x11, [sp, #0x18]                      
0x010b74  ldr      w0, [x10, #0x10]                          
0x010b78  str      w12, [sp, #8]                             
0x010b7c  bl       #0x2bc90                                   ; ioctl
0x010b80  cbnz     w0, #0x10c9c                              
0x010b84  ldr      x8, [sp]                                  
0x010b88  cbz      x8, #0x10c9c                              
0x010b8c  ldr      x9, [x20, #0x890]                         
0x010b90  mov      x10, sp                                   
0x010b94  mov      w11, #8                                   
0x010b98  add      x8, x8, #0x30                             
0x010b9c  add      x2, sp, #8                                
0x010ba0  mov      w1, #0x801                                
0x010ba4  ldr      w12, [x9, #0x14]                          
0x010ba8  stp      x10, x11, [sp, #0x18]                     
0x010bac  ldr      w0, [x9, #0x10]                           
0x010bb0  str      x8, [sp, #0x10]                           
0x010bb4  str      w12, [sp, #8]                             
0x010bb8  bl       #0x2bc90                                   ; ioctl
0x010bbc  cbnz     w0, #0x10c9c                              
0x010bc0  ldr      x8, [sp]                                  
0x010bc4  cbz      x8, #0x10c9c                              
0x010bc8  ldr      x9, [x20, #0x890]                         
0x010bcc  mov      x10, sp                                   
0x010bd0  mov      w11, #8                                   
0x010bd4  add      x8, x8, #0x4b8                            
0x010bd8  add      x2, sp, #8                                
0x010bdc  mov      w1, #0x801                                
0x010be0  ldr      w12, [x9, #0x14]                          
0x010be4  stp      x10, x11, [sp, #0x18]                     
0x010be8  ldr      w0, [x9, #0x10]                           
0x010bec  str      x8, [sp, #0x10]                           
0x010bf0  str      w12, [sp, #8]                             
0x010bf4  bl       #0x2bc90                                   ; ioctl
0x010bf8  cbnz     w0, #0x10c9c                              
0x010bfc  ldr      x8, [sp]                                  
0x010c00  cbz      x8, #0x10c9c                              
0x010c04  ldr      x9, [x20, #0x890]                         
0x010c08  mov      x10, sp                                   
0x010c0c  mov      w12, #8                                   
0x010c10  mov      w11, #0x1d88                              
0x010c14  add      x8, x8, x11                               
0x010c18  add      x2, sp, #8                                
0x010c1c  ldr      w11, [x9, #0x14]                          
0x010c20  mov      w1, #0x801                                
0x010c24  stp      x10, x12, [sp, #0x18]                     
0x010c28  ldr      w0, [x9, #0x10]                           
0x010c2c  str      x8, [sp, #0x10]                           
0x010c30  str      w11, [sp, #8]                             
0x010c34  bl       #0x2bc90                                   ; ioctl
0x010c38  cbnz     w0, #0x10c9c                              
0x010c3c  ldr      x8, [sp]                                  
0x010c40  cbz      x8, #0x10c9c                              
0x010c44  adds     x8, x8, #0x39c                            
0x010c48  b.eq     #0x10c9c                                  
0x010c4c  ldr      x9, [x20, #0x890]                         
0x010c50  mov      x10, sp                                   
0x010c54  mov      w11, #4                                   
0x010c58  adrp     x21, #0x30000                             
0x010c5c  add      x2, sp, #8                                
0x010c60  mov      w1, #0x802                                
0x010c64  ldr      w12, [x9, #0x14]                          
0x010c68  str      x8, [sp, #0x10]                           
0x010c6c  stp      x10, x11, [sp, #0x18]                     
0x010c70  ldr      s0, [x21, #0x81c]                         
0x010c74  ldr      w0, [x9, #0x10]                           
0x010c78  str      w12, [sp, #8]                             
0x010c7c  str      s0, [sp]                                  
0x010c80  bl       #0x2bc90                                   ; ioctl
0x010c84  ldr      s0, [x21, #0x81c]                         
0x010c88  adrp     x0, #0x9000                               
0x010c8c  add      x0, x0, #0x2e7                             ; "[38;5;46m修改成功 (动态广角=%g)
[0m"
0x010c90  fcvt     d0, s0                                    
0x010c94  bl       #0x2bbe0                                   ; printf
0x010c98  b        #0x10ca8                                   ; -> sub_10ca8
0x010c9c  adrp     x0, #0x8000                               
0x010ca0  add      x0, x0, #0x2f5                             ; "[38;5;196m修改失败
[0m"
0x010ca4  bl       #0x2bbe0                                   ; printf
0x010ca8  ldr      x8, [x19, #0x28]                          
0x010cac  ldur     x9, [x29, #-8]                            
0x010cb0  cmp      x8, x9                                    
0x010cb4  b.ne     #0x10ccc                                  
0x010cb8  ldp      x20, x19, [sp, #0x50]                     
0x010cbc  ldp      x29, x30, [sp, #0x30]                     
0x010cc0  ldr      x21, [sp, #0x40]                          
0x010cc4  add      sp, sp, #0x60                             
0x010cc8  ret                                                
0x010ccc  bl       #0x2bc30                                   ; __stack_chk_fail
0x010cd0  sub      sp, sp, #0x150                            
0x010cd4  str      d8, [sp, #0xe0]                           
0x010cd8  stp      x29, x30, [sp, #0xf0]                     
0x010cdc  add      x29, sp, #0xf0                            
0x010ce0  stp      x28, x27, [sp, #0x100]                    
0x010ce4  stp      x26, x25, [sp, #0x110]                    
0x010ce8  stp      x24, x23, [sp, #0x120]                    
0x010cec  stp      x22, x21, [sp, #0x130]                    
0x010cf0  stp      x20, x19, [sp, #0x140]                    
0x010cf4  mrs      x8, tpidr_el0                             
0x010cf8  adrp     x0, #0x9000                               
0x010cfc  str      x8, [sp, #8]                              
0x010d00  add      x0, x0, #0xb0                              ; "[38;5;46m输入 78+回车 停止
[0m"
0x010d04  ldr      x8, [x8, #0x28]                           
0x010d08  stur     x8, [x29, #-0x20]                         
0x010d0c  bl       #0x2bbe0                                   ; printf
0x010d10  adrp     x9, #0x30000                              
0x010d14  mov      w8, #1                                    
0x010d18  adrp     x2, #0x2f000                              
0x010d1c  add      x0, sp, #0x18                             
0x010d20  mov      x1, xzr                                   
0x010d24  mov      x3, xzr                                   
0x010d28  strb     w8, [x9, #0x8b4]                          
0x010d2c  ldr      x2, [x2, #0x560]                          
0x010d30  bl       #0x2bd10                                   ; pthread_create
0x010d34  ldr      x0, [sp, #0x18]                           
0x010d38  bl       #0x2bd20                                   ; pthread_detach
0x010d3c  adrp     x8, #0x30000                              
0x010d40  ldrb     w8, [x8, #0x888]                          
0x010d44  cmp      w8, #1                                    
0x010d48  b.eq     #0x11060                                  
0x010d4c  adrp     x8, #0x30000                              
0x010d50  ldrb     w8, [x8, #0x8b4]                          
0x010d54  cbz      w8, #0x11060                              
0x010d58  adrp     x8, #0x7000                               
0x010d5c  mov      w22, #0xb717                              
0x010d60  mov      x20, xzr                                  
0x010d64  sub      x26, x29, #0x40                           
0x010d68  adrp     x27, #0x30000                             
0x010d6c  mov      w21, #8                                   
0x010d70  mov      w28, #4                                   
0x010d74  sub      x24, x29, #0x4c                           
0x010d78  mov      w19, #0xc                                 
0x010d7c  movk     w22, #0x38d1, lsl #16                     
0x010d80  ldr      d8, [x8, #0xaa8]                          
0x010d84  str      wzr, [sp, #0x14]                          
0x010d88  adrp     x8, #0x30000                              
0x010d8c  ldr      w4, [x8, #0x89c]                          
0x010d90  cmp      w4, #1                                    
0x010d94  b.lt     #0x11054                                  
0x010d98  adrp     x3, #0x9000                               
0x010d9c  sub      x0, x29, #0x40                            
0x010da0  mov      w1, #0x20                                 
0x010da4  mov      w2, #0x20                                 
0x010da8  add      x3, x3, #0x52a                             ; "/proc/%d"
0x010dac  bl       #0x1007c                                   ; -> sub_1007c
0x010db0  sub      x0, x29, #0x40                            
0x010db4  add      x1, sp, #0x20                             
0x010db8  bl       #0x2bc20                                   ; stat
0x010dbc  cbnz     w0, #0x11054                              
0x010dc0  ldr      w8, [sp, #0x30]                           
0x010dc4  and      w8, w8, #0xf000                           
0x010dc8  cmp      w8, #4, lsl #12                           
0x010dcc  b.ne     #0x11054                                  
0x010dd0  adrp     x8, #0x30000                              
0x010dd4  ldr      x23, [x27, #0x890]                        
0x010dd8  mov      w9, #0x45b8                               
0x010ddc  add      x2, sp, #0x20                             
0x010de0  movk     w9, #0x61, lsl #16                        
0x010de4  mov      w1, #0x801                                
0x010de8  ldr      x8, [x8, #0x8a8]                          
0x010dec  add      x8, x8, x9                                
0x010df0  ldr      w9, [x23, #0x14]                          
0x010df4  stp      x26, x21, [sp, #0x30]                     
0x010df8  ldr      w0, [x23, #0x10]                          
0x010dfc  str      x8, [sp, #0x28]                           
0x010e00  str      w9, [sp, #0x20]                           
0x010e04  bl       #0x2bc90                                   ; ioctl
0x010e08  ldur     x8, [x29, #-0x40]                         
0x010e0c  cmp      w0, #0                                    
0x010e10  mov      w9, #0x3f8                                
0x010e14  add      x2, sp, #0x20                             
0x010e18  mov      w1, #0x801                                
0x010e1c  add      x8, x8, #0x3f8                            
0x010e20  csel     x8, x8, x9, eq                            
0x010e24  ldr      w9, [x23, #0x14]                          
0x010e28  stp      x26, x21, [sp, #0x30]                     
0x010e2c  ldr      w0, [x23, #0x10]                          
0x010e30  str      x8, [sp, #0x28]                           
0x010e34  str      w9, [sp, #0x20]                           
0x010e38  bl       #0x2bc90                                   ; ioctl
0x010e3c  cbnz     w0, #0x10e6c                              
0x010e40  ldur     x23, [x29, #-0x40]                        
0x010e44  cbz      x23, #0x10e6c                             
0x010e48  ldr      w8, [sp, #0x14]                           
0x010e4c  cbnz     w8, #0x10e5c                              
0x010e50  adrp     x0, #0x7000                               
0x010e54  add      x0, x0, #0xef6                             ; "[38;5;46m
[+] 加载成功
[0m"
0x010e58  bl       #0x2bbe0                                   ; printf
0x010e5c  mov      w8, #1                                    
0x010e60  mov      x20, x23                                  
0x010e64  str      w8, [sp, #0x14]                           
0x010e68  b        #0x10e70                                   ; -> sub_10e70
0x010e6c  cbz      x20, #0x11028                             
0x010e70  mov      w23, #4                                   
0x010e74  b        #0x10e7c                                   ; -> sub_10e7c
0x010e78  add      x23, x23, #4                              
0x010e7c  ldr      x8, [x27, #0x890]                         
0x010e80  and      x9, x23, #0xfffffffc                      
0x010e84  add      x25, x20, x9                              
0x010e88  add      x2, sp, #0x20                             
0x010e8c  mov      w1, #0x801                                
0x010e90  ldr      w9, [x8, #0x14]                           
0x010e94  stp      x26, x28, [sp, #0x30]                     
0x010e98  ldr      w0, [x8, #0x10]                           
0x010e9c  str      x25, [sp, #0x28]                          
0x010ea0  str      w9, [sp, #0x20]                           
0x010ea4  bl       #0x2bc90                                   ; ioctl
0x010ea8  cbnz     w0, #0x11020                              
0x010eac  ldur     w8, [x29, #-0x40]                         
0x010eb0  cbz      w8, #0x11020                              
0x010eb4  ldr      x8, [x27, #0x890]                         
0x010eb8  add      x2, sp, #0x20                             
0x010ebc  mov      w1, #0x801                                
0x010ec0  str      x25, [sp, #0x28]                          
0x010ec4  ldr      w9, [x8, #0x14]                           
0x010ec8  stp      x26, x21, [sp, #0x30]                     
0x010ecc  ldr      w0, [x8, #0x10]                           
0x010ed0  str      w9, [sp, #0x20]                           
0x010ed4  bl       #0x2bc90                                   ; ioctl
0x010ed8  cbnz     w0, #0x10e78                              
0x010edc  ldur     x8, [x29, #-0x40]                         
0x010ee0  cbz      x8, #0x10e78                              
0x010ee4  ldr      x9, [x27, #0x890]                         
0x010ee8  add      x25, x8, #0x9c                            
0x010eec  add      x2, sp, #0x20                             
0x010ef0  mov      w1, #0x801                                
0x010ef4  ldr      w8, [x9, #0x14]                           
0x010ef8  stp      x24, x19, [sp, #0x30]                     
0x010efc  ldr      w0, [x9, #0x10]                           
0x010f00  str      x25, [sp, #0x28]                          
0x010f04  str      w8, [sp, #0x20]                           
0x010f08  bl       #0x2bc90                                   ; ioctl
0x010f0c  cbnz     w0, #0x10e78                              
0x010f10  mov      w8, #-0x3e840000                          
0x010f14  ldur     s0, [x29, #-0x4c]                         
0x010f18  fmov     s2, w22                                   
0x010f1c  fmov     s1, w8                                    
0x010f20  fadd     s1, s0, s1                                
0x010f24  fabs     s1, s1                                    
0x010f28  fcmp     s1, s2                                    
0x010f2c  b.pl     #0x10f74                                  
0x010f30  adrp     x8, #0x30000                              
0x010f34  add      x2, sp, #0x20                             
0x010f38  mov      w1, #0x802                                
0x010f3c  str      x25, [sp, #0x28]                          
0x010f40  ldr      s0, [x8, #0x810]                          
0x010f44  mov      w8, #0x417c0000                           
0x010f48  scvtf    s0, s0                                    
0x010f4c  fmov     s1, w8                                    
0x010f50  ldr      x8, [x27, #0x890]                         
0x010f54  fadd     s0, s0, s1                                
0x010f58  ldr      w9, [x8, #0x14]                           
0x010f5c  stp      x26, x28, [sp, #0x30]                     
0x010f60  ldr      w0, [x8, #0x10]                           
0x010f64  str      w9, [sp, #0x20]                           
0x010f68  stur     s0, [x29, #-0x40]                         
0x010f6c  bl       #0x2bc90                                   ; ioctl
0x010f70  ldur     s0, [x29, #-0x4c]                         
0x010f74  mov      w8, #-0x3e740000                          
0x010f78  fmov     s1, w8                                    
0x010f7c  fadd     s0, s0, s1                                
0x010f80  fmov     s1, w22                                   
0x010f84  fabs     s0, s0                                    
0x010f88  fcmp     s0, s1                                    
0x010f8c  b.pl     #0x10e78                                  
0x010f90  mov      w8, #-0x3e7c0000                          
0x010f94  ldur     s0, [x29, #-0x48]                         
0x010f98  fmov     s1, w8                                    
0x010f9c  fadd     s0, s0, s1                                
0x010fa0  fmov     s1, w22                                   
0x010fa4  fabs     s0, s0                                    
0x010fa8  fcmp     s0, s1                                    
0x010fac  b.pl     #0x10e78                                  
0x010fb0  mov      w8, #-0x3df50000                          
0x010fb4  ldur     s0, [x29, #-0x44]                         
0x010fb8  fmov     s1, w8                                    
0x010fbc  fadd     s0, s0, s1                                
0x010fc0  fmov     s1, w22                                   
0x010fc4  fabs     s0, s0                                    
0x010fc8  fcmp     s0, s1                                    
0x010fcc  b.pl     #0x10e78                                  
0x010fd0  adrp     x8, #0x30000                              
0x010fd4  add      x2, sp, #0x20                             
0x010fd8  mov      w1, #0x802                                
0x010fdc  ldr      s0, [x8, #0x814]                          
0x010fe0  mov      w8, #0x420b0000                           
0x010fe4  scvtf    s0, s0                                    
0x010fe8  fmov     s1, w8                                    
0x010fec  ldr      x8, [x27, #0x890]                         
0x010ff0  dup      v2.2s, v0.s[0]                            
0x010ff4  fadd     s0, s0, s1                                
0x010ff8  ldr      w9, [x8, #0x14]                           
0x010ffc  stp      x25, x26, [sp, #0x28]                     
0x011000  str      x19, [sp, #0x38]                          
0x011004  ldr      w0, [x8, #0x10]                           
0x011008  fadd     v1.2s, v2.2s, v8.2s                       
0x01100c  stur     s0, [x29, #-0x38]                         
0x011010  str      w9, [sp, #0x20]                           
0x011014  stur     d1, [x29, #-0x40]                         
0x011018  bl       #0x2bc90                                   ; ioctl
0x01101c  b        #0x10e78                                   ; -> sub_10e78
0x011020  bl       #0x10230                                   ; -> sub_10230
0x011024  bl       #0x10470                                   ; -> sub_10470
0x011028  mov      w0, #0x49f0                               
0x01102c  movk     w0, #2, lsl #16                           
0x011030  bl       #0x2bd30                                   ; usleep
0x011034  adrp     x8, #0x30000                              
0x011038  ldrb     w8, [x8, #0x888]                          
0x01103c  cmp      w8, #1                                    
0x011040  b.eq     #0x11060                                  
0x011044  adrp     x8, #0x30000                              
0x011048  ldrb     w8, [x8, #0x8b4]                          
0x01104c  tbnz     w8, #0, #0x10d88                          
0x011050  b        #0x11060                                   ; -> sub_11060
0x011054  adrp     x0, #0x8000                               
0x011058  add      x0, x0, #0xb3f                             ; "[38;5;196m
游戏已退出，脚本停止
[0m"
0x01105c  bl       #0x2bbe0                                   ; printf
0x011060  adrp     x0, #0x8000                               
0x011064  add      x0, x0, #0x670                             ; "[38;5;226m
范围遍历已停止（回菜单）
[0m"
0x011068  bl       #0x2bbe0                                   ; printf
0x01106c  ldr      x8, [sp, #8]                              
0x011070  ldr      x8, [x8, #0x28]                           
0x011074  ldur     x9, [x29, #-0x20]                         
0x011078  cmp      x8, x9                                    
0x01107c  b.ne     #0x110a4                                  
0x011080  ldp      x20, x19, [sp, #0x140]                    
0x011084  ldp      x22, x21, [sp, #0x130]                    
0x011088  ldp      x24, x23, [sp, #0x120]                    
0x01108c  ldp      x26, x25, [sp, #0x110]                    
0x011090  ldp      x28, x27, [sp, #0x100]                    
0x011094  ldp      x29, x30, [sp, #0xf0]                     
0x011098  ldr      d8, [sp, #0xe0]                           
0x01109c  add      sp, sp, #0x150                            
0x0110a0  ret                                                
0x0110a4  bl       #0x2bc30                                   ; __stack_chk_fail
0x0110a8  stp      x29, x30, [sp, #-0x20]!                   
0x0110ac  stp      x20, x19, [sp, #0x10]                     
0x0110b0  mov      x29, sp                                   
0x0110b4  adrp     x0, #0x8000                               
0x0110b8  add      x0, x0, #0xa9                              ; "[2J[H"
0x0110bc  bl       #0x2bbe0                                   ; printf
0x0110c0  adrp     x0, #0x9000                               
0x0110c4  add      x0, x0, #0x544                             ; " ███╗   ███╗ █████╗ ███╗   ██╗████████╗ ██████╗ ██╗   ██╗"
0x0110c8  bl       #0xfe88                                    ; -> sub_fe88
0x0110cc  adrp     x0, #0x8000                               
0x0110d0  add      x0, x0, #0x312                             ; " ████╗ ████║██╔══██╗████╗  ██║╚══██╔══╝██╔═══██╗██║   ██║"
0x0110d4  bl       #0xfe88                                    ; -> sub_fe88
0x0110d8  adrp     x0, #0x9000                               
0x0110dc  add      x0, x0, #0x1b5                             ; " ██╔████╔██║███████║██╔██╗ ██║   ██║   ██║   ██║██║   ██║"
0x0110e0  bl       #0xfe88                                    ; -> sub_fe88
0x0110e4  adrp     x0, #0x7000                               
0x0110e8  add      x0, x0, #0xaba                             ; " ██║╚██╔╝██║██╔══██║██║╚██╗██║   ██║   ██║   ██║██║   ██║"
0x0110ec  bl       #0xfe88                                    ; -> sub_fe88
0x0110f0  adrp     x0, #0x8000                               
0x0110f4  add      x0, x0, #0xdf1                             ; " ██║ ╚═╝ ██║██║  ██║██║ ╚████║   ██║   ╚██████╔╝╚██████╔╝"
0x0110f8  bl       #0xfe88                                    ; -> sub_fe88
0x0110fc  adrp     x0, #0x7000                               
0x011100  add      x0, x0, #0xfc5                             ; " ╚═╝     ╚═╝╚═╝  ╚═╝╚═╝  ╚═══╝   ╚═╝    ╚═════╝  ╚═════╝ "
0x011104  bl       #0xfe88                                    ; -> sub_fe88
0x011108  mov      w0, #0xa                                  
0x01110c  bl       #0x2bc10                                   ; putchar
0x011110  adrp     x8, #0x2f000                              
0x011114  adrp     x0, #0x8000                               
0x011118  add      x0, x0, #0x835                             ; "当前PID：%d
"
0x01111c  ldr      x8, [x8, #0x558]                          
0x011120  ldr      w1, [x8]                                  
0x011124  bl       #0x2bbe0                                   ; printf
0x011128  adrp     x8, #0x30000                              
0x01112c  adrp     x0, #0x9000                               
0x011130  add      x0, x0, #0xd7                              ; "libUE4.so: 0x%lx
"
0x011134  ldr      x1, [x8, #0x8a8]                          
0x011138  bl       #0x2bbe0                                   ; printf
0x01113c  bl       #0x10788                                   ; -> sub_10788
0x011140  mov      w0, #0xa                                  
0x011144  bl       #0x2bc10                                   ; putchar
0x011148  adrp     x0, #0x8000                               
0x01114c  add      x0, x0, #0x7b5                             ; "========== 菜单 =========="
0x011150  bl       #0xfe88                                    ; -> sub_fe88
0x011154  adrp     x0, #0x8000                               
0x011158  add      x0, x0, #0xb75                             ; "1. 静态广角"
0x01115c  bl       #0x2bc00                                   ; puts
0x011160  adrp     x0, #0x7000                               
0x011164  add      x0, x0, #0xb58                             ; "2. 动态广角"
0x011168  bl       #0x2bc00                                   ; puts
0x01116c  adrp     x0, #0x8000                               
0x011170  add      x0, x0, #0x5e0                             ; "3. 遍历范围"
0x011174  bl       #0x2bc00                                   ; puts
0x011178  adrp     x8, #0x30000                              
0x01117c  adrp     x19, #0x8000                              
0x011180  adrp     x20, #0x8000                              
0x011184  add      x19, x19, #0x3b0                           ; "已关闭"
0x011188  add      x20, x20, #0x8df                           ; "已开启"
0x01118c  adrp     x0, #0x9000                               
0x011190  ldrb     w8, [x8, #0x8a0]                          
0x011194  add      x0, x0, #0x467                             ; "4. 手持聚点 [%s]
"
0x011198  cmp      w8, #0                                    
0x01119c  csel     x1, x20, x19, ne                          
0x0111a0  bl       #0x2bbe0                                   ; printf
0x0111a4  adrp     x8, #0x30000                              
0x0111a8  adrp     x0, #0x8000                               
0x0111ac  add      x0, x0, #0xc8b                             ; "5. 自动压枪 [%s]
"
0x0111b0  ldrb     w8, [x8, #0x8b0]                          
0x0111b4  cmp      w8, #0                                    
0x0111b8  csel     x1, x20, x19, ne                          
0x0111bc  bl       #0x2bbe0                                   ; printf
0x0111c0  adrp     x0, #0x8000                               
0x0111c4  add      x0, x0, #0x9f0                             ; "6. 退出"
0x0111c8  bl       #0x2bc00                                   ; puts
0x0111cc  adrp     x0, #0x9000                               
0x0111d0  add      x0, x0, #0x34c                             ; "
请选择: "
0x0111d4  bl       #0x2bbe0                                   ; printf
0x0111d8  adrp     x8, #0x2f000                              
0x0111dc  ldr      x8, [x8, #0x568]                          
0x0111e0  ldp      x20, x19, [sp, #0x10]                     
0x0111e4  add      x0, x8, #0x98                             
0x0111e8  ldp      x29, x30, [sp], #0x20                     
0x0111ec  b        #0x2bd40                                   ; -> sub_2bd40
0x0111f0  sub      sp, sp, #0x190                            
0x0111f4  stp      x29, x30, [sp, #0x130]                    
0x0111f8  add      x29, sp, #0x130                           
0x0111fc  stp      x28, x27, [sp, #0x140]                    
0x011200  stp      x26, x25, [sp, #0x150]                    
0x011204  stp      x24, x23, [sp, #0x160]                    
0x011208  stp      x22, x21, [sp, #0x170]                    
0x01120c  stp      x20, x19, [sp, #0x180]                    
0x011210  mrs      x23, tpidr_el0                            
0x011214  adrp     x19, #0x2f000                             
0x011218  ldr      x8, [x23, #0x28]                          
0x01121c  mov      w0, #2                                    
0x011220  add      x21, sp, #0x20                            
0x011224  stur     x8, [x29, #-0x10]                         
0x011228  ldr      x19, [x19, #0x550]                        
0x01122c  mov      x1, x19                                   
0x011230  bl       #0x2bd50                                   ; signal
0x011234  mov      w0, #0xf                                  
0x011238  mov      x1, x19                                   
0x01123c  bl       #0x2bd50                                   ; signal
0x011240  movi     v0.2d, #0000000000000000                  
0x011244  mov      w22, #0x6970                              
0x011248  adrp     x1, #0x7000                               
0x01124c  movk     w22, #0x6f64, lsl #16                     
0x011250  mov      w24, #0x2066                              
0x011254  add      x1, x1, #0xd64                             ; "com.tencent.ig"
0x011258  add      x0, sp, #0x20                             
0x01125c  mov      w2, #0x100                                
0x011260  stur     q0, [sp, #0x24]                           
0x011264  str      q0, [x21, #0xf0]                          
0x011268  stur     q0, [x21, #0xe4]                          
0x01126c  stur     q0, [x21, #0xd4]                          
0x011270  stur     q0, [x21, #0xc4]                          
0x011274  stur     q0, [x21, #0xb4]                          
0x011278  stur     q0, [x21, #0xa4]                          
0x01127c  stur     q0, [x21, #0x94]                          
0x011280  stur     q0, [x21, #0x84]                          
0x011284  stur     q0, [x21, #0x74]                          
0x011288  stur     q0, [sp, #0x84]                           
0x01128c  stur     q0, [sp, #0x74]                           
0x011290  stur     q0, [sp, #0x64]                           
0x011294  stur     q0, [sp, #0x54]                           
0x011298  stur     q0, [sp, #0x44]                           
0x01129c  stur     q0, [sp, #0x34]                           
0x0112a0  str      w22, [sp, #0x20]                          
0x0112a4  strh     w24, [sp, #0x24]                          
0x0112a8  bl       #0x2bc50                                   ; __strcat_chk
0x0112ac  adrp     x1, #0x8000                               
0x0112b0  add      x0, sp, #0x20                             
0x0112b4  add      x1, x1, #0xa38                             ; "r"
0x0112b8  bl       #0x2bc60                                   ; popen
0x0112bc  adrp     x19, #0x2f000                             
0x0112c0  adrp     x1, #0x7000                               
0x0112c4  add      x1, x1, #0xab7                             ; "%d"
0x0112c8  mov      x20, x0                                   
0x0112cc  ldr      x19, [x19, #0x558]                        
0x0112d0  mov      x2, x19                                   
0x0112d4  bl       #0x2bc70                                   ; fscanf
0x0112d8  mov      x0, x20                                   
0x0112dc  bl       #0x2bc80                                   ; pclose
0x0112e0  ldr      w0, [x19]                                 
0x0112e4  cmp      w0, #0                                    
0x0112e8  b.gt     #0x11470                                  
0x0112ec  movi     v0.2d, #0000000000000000                  
0x0112f0  adrp     x1, #0x8000                               
0x0112f4  add      x21, x21, #4                              
0x0112f8  add      x1, x1, #0xf2e                             ; "com.pubg.krmobile"
0x0112fc  add      x0, sp, #0x20                             
0x011300  mov      w2, #0x100                                
0x011304  str      w22, [sp, #0x20]                          
0x011308  stur     q0, [x21, #0xec]                          
0x01130c  stp      q0, q0, [x21, #0xd0]                      
0x011310  stp      q0, q0, [x21, #0xb0]                      
0x011314  stp      q0, q0, [x21, #0x90]                      
0x011318  stp      q0, q0, [x21, #0x70]                      
0x01131c  stp      q0, q0, [x21, #0x50]                      
0x011320  stp      q0, q0, [x21, #0x30]                      
0x011324  stp      q0, q0, [x21, #0x10]                      
0x011328  str      q0, [x21]                                 
0x01132c  strh     w24, [sp, #0x24]                          
0x011330  bl       #0x2bc50                                   ; __strcat_chk
0x011334  adrp     x1, #0x8000                               
0x011338  add      x0, sp, #0x20                             
0x01133c  add      x1, x1, #0xa38                             ; "r"
0x011340  bl       #0x2bc60                                   ; popen
0x011344  adrp     x1, #0x7000                               
0x011348  mov      x2, x19                                   
0x01134c  add      x1, x1, #0xab7                             ; "%d"
0x011350  mov      x20, x0                                   
0x011354  bl       #0x2bc70                                   ; fscanf
0x011358  mov      x0, x20                                   
0x01135c  bl       #0x2bc80                                   ; pclose
0x011360  ldr      w0, [x19]                                 
0x011364  cmp      w0, #0                                    
0x011368  b.gt     #0x11470                                  
0x01136c  movi     v0.2d, #0000000000000000                  
0x011370  mov      w22, #0x6970                              
0x011374  adrp     x1, #0x7000                               
0x011378  movk     w22, #0x6f64, lsl #16                     
0x01137c  mov      w24, #0x2066                              
0x011380  add      x1, x1, #0xcc3                             ; "com.rekoo.pubgm"
0x011384  add      x0, sp, #0x20                             
0x011388  mov      w2, #0x100                                
0x01138c  stur     q0, [x21, #0xec]                          
0x011390  stp      q0, q0, [x21, #0xd0]                      
0x011394  stp      q0, q0, [x21, #0xb0]                      
0x011398  stp      q0, q0, [x21, #0x90]                      
0x01139c  stp      q0, q0, [x21, #0x70]                      
0x0113a0  stp      q0, q0, [x21, #0x50]                      
0x0113a4  stp      q0, q0, [x21, #0x30]                      
0x0113a8  stp      q0, q0, [x21, #0x10]                      
0x0113ac  str      q0, [x21]                                 
0x0113b0  str      w22, [sp, #0x20]                          
0x0113b4  strh     w24, [sp, #0x24]                          
0x0113b8  bl       #0x2bc50                                   ; __strcat_chk
0x0113bc  adrp     x1, #0x8000                               
0x0113c0  add      x0, sp, #0x20                             
0x0113c4  add      x1, x1, #0xa38                             ; "r"
0x0113c8  bl       #0x2bc60                                   ; popen
0x0113cc  adrp     x1, #0x7000                               
0x0113d0  mov      x2, x19                                   
0x0113d4  add      x1, x1, #0xab7                             ; "%d"
0x0113d8  mov      x20, x0                                   
0x0113dc  bl       #0x2bc70                                   ; fscanf
0x0113e0  mov      x0, x20                                   
0x0113e4  bl       #0x2bc80                                   ; pclose
0x0113e8  ldr      w0, [x19]                                 
0x0113ec  cmp      w0, #0                                    
0x0113f0  b.gt     #0x11470                                  
0x0113f4  movi     v0.2d, #0000000000000000                  
0x0113f8  adrp     x1, #0x8000                               
0x0113fc  add      x1, x1, #0xa8f                             ; "com.vng.pubgmobile"
0x011400  add      x0, sp, #0x20                             
0x011404  mov      w2, #0x100                                
0x011408  str      w22, [sp, #0x20]                          
0x01140c  stur     q0, [x21, #0xec]                          
0x011410  stp      q0, q0, [x21, #0xd0]                      
0x011414  stp      q0, q0, [x21, #0xb0]                      
0x011418  stp      q0, q0, [x21, #0x90]                      
0x01141c  stp      q0, q0, [x21, #0x70]                      
0x011420  stp      q0, q0, [x21, #0x50]                      
0x011424  stp      q0, q0, [x21, #0x30]                      
0x011428  stp      q0, q0, [x21, #0x10]                      
0x01142c  str      q0, [x21]                                 
0x011430  strh     w24, [sp, #0x24]                          
0x011434  bl       #0x2bc50                                   ; __strcat_chk
0x011438  adrp     x1, #0x8000                               
0x01143c  add      x0, sp, #0x20                             
0x011440  add      x1, x1, #0xa38                             ; "r"
0x011444  bl       #0x2bc60                                   ; popen
0x011448  adrp     x1, #0x7000                               
0x01144c  mov      x2, x19                                   
0x011450  add      x1, x1, #0xab7                             ; "%d"
0x011454  mov      x20, x0                                   
0x011458  bl       #0x2bc70                                   ; fscanf
0x01145c  mov      x0, x20                                   
0x011460  bl       #0x2bc80                                   ; pclose
0x011464  ldr      w0, [x19]                                 
0x011468  cmp      w0, #0                                    
0x01146c  b.le     #0x1161c                                  
0x011470  adrp     x24, #0x30000                             
0x011474  adrp     x1, #0x7000                               
0x011478  adrp     x9, #0x30000                              
0x01147c  add      x1, x1, #0xd2c                             ; "libUE4.so"
0x011480  ldr      x8, [x24, #0x890]                         
0x011484  str      w0, [x9, #0x89c]                          
0x011488  str      w0, [x8, #0x14]                           
0x01148c  bl       #0x10120                                   ; -> sub_10120
0x011490  adrp     x25, #0x30000                             
0x011494  str      x0, [x25, #0x8a8]                         
0x011498  cbz      x0, #0x114b0                              
0x01149c  adrp     x26, #0x30000                             
0x0114a0  ldrb     w8, [x26, #0x888]                         
0x0114a4  tbz      w8, #0, #0x114f0                          
0x0114a8  mov      w0, wzr                                   
0x0114ac  b        #0x114c0                                   ; -> sub_114c0
0x0114b0  adrp     x0, #0x8000                               
0x0114b4  add      x0, x0, #0xcf7                             ; "[38;5;196m未找到 libUE4.so
[0m"
0x0114b8  bl       #0x2bbe0                                   ; printf
0x0114bc  mov      w0, #1                                    
0x0114c0  ldr      x8, [x23, #0x28]                          
0x0114c4  ldur     x9, [x29, #-0x10]                         
0x0114c8  cmp      x8, x9                                    
0x0114cc  b.ne     #0x1162c                                  
0x0114d0  ldp      x20, x19, [sp, #0x180]                    
0x0114d4  ldp      x22, x21, [sp, #0x170]                    
0x0114d8  ldp      x24, x23, [sp, #0x160]                    
0x0114dc  ldp      x26, x25, [sp, #0x150]                    
0x0114e0  ldp      x28, x27, [sp, #0x140]                    
0x0114e4  ldp      x29, x30, [sp, #0x130]                    
0x0114e8  add      sp, sp, #0x190                            
0x0114ec  ret                                                
0x0114f0  adrp     x19, #0x7000                              
0x0114f4  adrp     x27, #0x7000                              
0x0114f8  adrp     x28, #0x8000                              
0x0114fc  adrp     x21, #0x8000                              
0x011500  add      x19, x19, #0xef3                           ; "%s"
0x011504  add      x27, x27, #0xab0                           ; ""
0x011508  add      x28, x28, #0xa3a                           ; "[38;5;46m手持聚点已开启（需开启遍历范围才生效）黄通欢Zzz
[0m"
0x01150c  add      x21, x21, #0x5b1                           ; "[38;5;226m手持聚点已关闭
[0m"
0x011510  adrp     x22, #0x30000                             
0x011514  adrp     x20, #0x30000                             
0x011518  b        #0x11540                                   ; -> sub_11540
0x01151c  ldrb     w8, [x22, #0x8a0]                         
0x011520  cmp      w8, #0                                    
0x011524  eor      w8, w8, #1                                
0x011528  csel     x0, x21, x28, ne                          
0x01152c  strb     w8, [x22, #0x8a0]                         
0x011530  bl       #0x2bbe0                                   ; printf
0x011534  ldrb     w8, [x26, #0x888]                         
0x011538  cmp      w8, #1                                    
0x01153c  b.eq     #0x114a8                                  
0x011540  bl       #0x110a8                                   ; -> sub_110a8
0x011544  add      x1, sp, #0x10                             
0x011548  mov      x0, x19                                   
0x01154c  bl       #0x2bcf0                                   ; scanf
0x011550  add      x0, sp, #0x10                             
0x011554  bl       #0x2bd60                                   ; atoi
0x011558  cmp      w0, #6                                    
0x01155c  b.hi     #0x1158c                                  
0x011560  mov      w8, w0                                    
0x011564  adr      x9, #0x1151c                              
0x011568  ldrb     w10, [x27, x8]                            
0x01156c  add      x9, x9, x10, lsl #2                       
0x011570  br       x9                                        
0x011574  bl       #0x10a30                                   ; -> sub_10a30
0x011578  b        #0x11534                                   ; -> sub_11534
0x01157c  bl       #0x10b1c                                   ; -> sub_10b1c
0x011580  b        #0x11534                                   ; -> sub_11534
0x011584  bl       #0x10cd0                                   ; -> sub_10cd0
0x011588  b        #0x11534                                   ; -> sub_11534
0x01158c  adrp     x0, #0x8000                               
0x011590  add      x0, x0, #0x220                             ; "[38;5;196m无效选择
[0m"
0x011594  b        #0x11530                                   ; -> sub_11530
0x011598  ldrb     w8, [x20, #0x8b0]                         
0x01159c  cmp      w8, #1                                    
0x0115a0  b.ne     #0x115f8                                  
0x0115a4  ldr      x8, [x25, #0x8a8]                         
0x0115a8  mov      w10, #0x3a10                              
0x0115ac  movk     w10, #0x19, lsl #16                       
0x0115b0  ldr      x9, [x24, #0x890]                         
0x0115b4  add      x2, sp, #0x20                             
0x0115b8  mov      w1, #0x802                                
0x0115bc  add      x8, x8, x10                               
0x0115c0  strb     wzr, [x20, #0x8b0]                        
0x0115c4  ldr      w10, [x9, #0x14]                          
0x0115c8  str      wzr, [sp, #0xc]                           
0x0115cc  str      x8, [sp, #0x28]                           
0x0115d0  add      x8, sp, #0xc                              
0x0115d4  str      w10, [sp, #0x20]                          
0x0115d8  str      x8, [sp, #0x30]                           
0x0115dc  mov      w8, #4                                    
0x0115e0  str      x8, [sp, #0x38]                           
0x0115e4  ldr      w0, [x9, #0x10]                           
0x0115e8  bl       #0x2bc90                                   ; ioctl
0x0115ec  adrp     x0, #0x7000                               
0x0115f0  add      x0, x0, #0xe63                             ; "[38;5;226m自动压枪已关闭
[0m"
0x0115f4  b        #0x11530                                   ; -> sub_11530
0x0115f8  mov      w8, #1                                    
0x0115fc  adrp     x0, #0x9000                               
0x011600  add      x0, x0, #0x160                             ; "[38;5;46m自动压枪已开启（需开启遍历范围才生效）黄通欢Zzz
[0m"
0x011604  strb     w8, [x20, #0x8b0]                         
0x011608  b        #0x11530                                   ; -> sub_11530
0x01160c  adrp     x0, #0x8000                               
0x011610  add      x0, x0, #0xca1                             ; "[38;5;46m退出
[0m"
0x011614  bl       #0x2bbe0                                   ; printf
0x011618  b        #0x114a8                                   ; -> sub_114a8
0x01161c  adrp     x0, #0x8000                               
0x011620  add      x0, x0, #0xaa2                             ; "[38;5;196m未检测到游戏进程！[0m"
0x011624  bl       #0x2bc00                                   ; puts
0x011628  b        #0x114bc                                   ; -> sub_114bc
0x01162c  bl       #0x2bc30                                   ; __stack_chk_fail
0x011630  sub      sp, sp, #0x100                            
0x011634  stp      x29, x30, [sp, #0xa0]                     
0x011638  add      x29, sp, #0xa0                            
0x01163c  stp      x28, x27, [sp, #0xb0]                     
0x011640  stp      x26, x25, [sp, #0xc0]                     
0x011644  stp      x24, x23, [sp, #0xd0]                     
0x011648  stp      x22, x21, [sp, #0xe0]                     
0x01164c  stp      x20, x19, [sp, #0xf0]                     
0x011650  mrs      x26, tpidr_el0                            
0x011654  adrp     x0, #0x8000                               
0x011658  ldr      x8, [x26, #0x28]                          
0x01165c  add      x0, x0, #0x845                             ; "/dev"
0x011660  stur     x8, [x29, #-8]                            
0x011664  bl       #0x2bd70                                   ; opendir
0x011668  cbz      x0, #0x11898                              
0x01166c  mov      x19, x0                                   
0x011670  bl       #0x2bd80                                   ; readdir
0x011674  cbz      x0, #0x11890                              
0x011678  add      x8, sp, #0x18                             
0x01167c  adrp     x20, #0x7000                              
0x011680  adrp     x22, #0x9000                              
0x011684  adrp     x23, #0x8000                              
0x011688  adrp     x24, #0x8000                              
0x01168c  adrp     x25, #0x8000                              
0x011690  add      x20, x20, #0xcd3                           ; "."
0x011694  add      x8, x8, #0x68                             
0x011698  add      x22, x22, #0x245                           ; ".."
0x01169c  add      x23, x23, #0xb6f                           ; "%s/%s"
0x0116a0  add      x24, x24, #0x845                           ; "/dev"
0x0116a4  add      x25, x25, #0x8e9                           ; "wanbai"
0x0116a8  str      x8, [sp, #8]                              
0x0116ac  b        #0x116c4                                   ; -> sub_116c4
0x0116b0  mov      x0, x21                                   
0x0116b4  bl       #0x2bd90                                   ; free
0x0116b8  mov      x0, x19                                   
0x0116bc  bl       #0x2bd80                                   ; readdir
0x0116c0  cbz      x0, #0x11890                              
0x0116c4  add      x28, x0, #0x13                             ; "to "
0x0116c8  mov      x1, x20                                   
0x0116cc  mov      x0, x28                                   
0x0116d0  bl       #0x2bda0                                   ; strcmp
0x0116d4  cbz      w0, #0x116b8                              
0x0116d8  mov      x0, x28                                   
0x0116dc  mov      x1, x22                                   
0x0116e0  bl       #0x2bda0                                   ; strcmp
0x0116e4  cbz      w0, #0x116b8                              
0x0116e8  mov      x0, x28                                   
0x0116ec  bl       #0x2bdb0                                   ; strlen
0x0116f0  add      x27, x0, #6                                ; ->0x885e
0x0116f4  mov      x0, x27                                   
0x0116f8  bl       #0x2bdc0                                   ; malloc
0x0116fc  mov      x1, #-1                                   
0x011700  mov      x2, x27                                   
0x011704  mov      x3, x23                                   
0x011708  mov      x4, x24                                   
0x01170c  mov      x5, x28                                   
0x011710  mov      x21, x0                                   
0x011714  bl       #0x1007c                                   ; -> sub_1007c
0x011718  mov      x0, x28                                   
0x01171c  mov      x1, x25                                   
0x011720  bl       #0x2bda0                                   ; strcmp
0x011724  cbz      w0, #0x11884                              
0x011728  adrp     x1, #0x8000                               
0x01172c  mov      x0, x28                                   
0x011730  add      x1, x1, #0x503                             ; "CheckMe"
0x011734  bl       #0x2bda0                                   ; strcmp
0x011738  cbz      w0, #0x11884                              
0x01173c  adrp     x1, #0x8000                               
0x011740  mov      x0, x28                                   
0x011744  add      x1, x1, #0x6a6                             ; "Ckanri"
0x011748  bl       #0x2bda0                                   ; strcmp
0x01174c  cbz      w0, #0x11884                              
0x011750  adrp     x1, #0x8000                               
0x011754  mov      x0, x28                                   
0x011758  add      x1, x1, #0x767                             ; "lanran"
0x01175c  bl       #0x2bda0                                   ; strcmp
0x011760  cbz      w0, #0x11884                              
0x011764  adrp     x1, #0x8000                               
0x011768  mov      x0, x28                                   
0x01176c  add      x1, x1, #0xcb7                             ; "video188"
0x011770  bl       #0x2bda0                                   ; strcmp
0x011774  cbz      w0, #0x11884                              
0x011778  add      x1, sp, #0x18                             
0x01177c  mov      x0, x21                                   
0x011780  bl       #0x2bc20                                   ; stat
0x011784  tbnz     w0, #0x1f, #0x116b0                       
0x011788  adrp     x1, #0x8000                               
0x01178c  mov      x0, x28                                   
0x011790  add      x1, x1, #0x5d7                             ; "gpiochip"
0x011794  bl       #0x2bcc0                                   ; strstr
0x011798  cbnz     x0, #0x116b0                              
0x01179c  ldr      w8, [sp, #0x28]                           
0x0117a0  and      w8, w8, #0xf000                           
0x0117a4  orr      w8, w8, #0x4000                           
0x0117a8  cmp      w8, #6, lsl #12                           
0x0117ac  b.ne     #0x116b0                                  
0x0117b0  mov      x0, x28                                   
0x0117b4  mov      w1, #0x5f                                 
0x0117b8  bl       #0x2bdd0                                   ; strchr
0x0117bc  cbnz     x0, #0x116b0                              
0x0117c0  mov      x0, x28                                   
0x0117c4  mov      w1, #0x2d                                 
0x0117c8  bl       #0x2bdd0                                   ; strchr
0x0117cc  cbnz     x0, #0x116b0                              
0x0117d0  mov      x0, x28                                   
0x0117d4  mov      w1, #0x3a                                 
0x0117d8  bl       #0x2bdd0                                   ; strchr
0x0117dc  cbnz     x0, #0x116b0                              
0x0117e0  adrp     x1, #0x8000                               
0x0117e4  mov      x0, x28                                   
0x0117e8  add      x1, x1, #0x50b                             ; "stdin"
0x0117ec  bl       #0x2bda0                                   ; strcmp
0x0117f0  cbz      w0, #0x116b0                              
0x0117f4  adrp     x1, #0x7000                               
0x0117f8  mov      x0, x28                                   
0x0117fc  add      x1, x1, #0xb4c                             ; "stdout"
0x011800  bl       #0x2bda0                                   ; strcmp
0x011804  cbz      w0, #0x116b0                              
0x011808  adrp     x1, #0x8000                               
0x01180c  mov      x0, x28                                   
0x011810  add      x1, x1, #0x7d2                             ; "stderr"
0x011814  bl       #0x2bda0                                   ; strcmp
0x011818  cbz      w0, #0x116b0                              
0x01181c  mov      x0, x28                                   
0x011820  bl       #0x2bdb0                                   ; strlen
0x011824  mov      x28, x0                                   
0x011828  add      x0, sp, #0x10                             
0x01182c  bl       #0x2bde0                                   ; time
0x011830  ldr      x0, [sp, #8]                              
0x011834  bl       #0x2bdf0                                   ; localtime
0x011838  ldr      w8, [x0, #0x14]                           
0x01183c  cmp      w8, #0x51                                 
0x011840  b.lt     #0x116b0                                  
0x011844  ldr      x8, [sp, #0x60]                           
0x011848  ldr      x9, [sp, #0x80]                           
0x01184c  cmp      x8, x9                                    
0x011850  b.ne     #0x116b0                                  
0x011854  cmp      x28, #9                                   
0x011858  b.hi     #0x116b0                                  
0x01185c  ldr      w8, [sp, #0x28]                           
0x011860  and      w8, w8, #0xf000                           
0x011864  cmp      w8, #2, lsl #12                           
0x011868  b.ne     #0x116b0                                  
0x01186c  ldr      x8, [sp, #0x48]                           
0x011870  cbnz     x8, #0x116b0                              
0x011874  ldr      w8, [sp, #0x34]                           
0x011878  cbnz     w8, #0x116b0                              
0x01187c  ldr      w8, [sp, #0x30]                           
0x011880  cbnz     w8, #0x116b0                              
0x011884  mov      x0, x19                                   
0x011888  bl       #0x2be00                                   ; closedir
0x01188c  b        #0x1189c                                   ; -> sub_1189c
0x011890  mov      x0, x19                                   
0x011894  bl       #0x2be00                                   ; closedir
0x011898  mov      x21, xzr                                  
0x01189c  ldr      x8, [x26, #0x28]                          
0x0118a0  ldur     x9, [x29, #-8]                            
0x0118a4  cmp      x8, x9                                    
0x0118a8  b.ne     #0x118d0                                  
0x0118ac  mov      x0, x21                                   
0x0118b0  ldp      x20, x19, [sp, #0xf0]                     
0x0118b4  ldp      x22, x21, [sp, #0xe0]                     
0x0118b8  ldp      x24, x23, [sp, #0xd0]                     
0x0118bc  ldp      x26, x25, [sp, #0xc0]                     
0x0118c0  ldp      x28, x27, [sp, #0xb0]                     
0x0118c4  ldp      x29, x30, [sp, #0xa0]                     
0x0118c8  add      sp, sp, #0x100                            
0x0118cc  ret                                                
0x0118d0  bl       #0x2bc30                                   ; __stack_chk_fail
0x0118d4  stp      x29, x30, [sp, #-0x30]!                   
0x0118d8  str      x21, [sp, #0x10]                          
0x0118dc  mov      x29, sp                                   
0x0118e0  stp      x20, x19, [sp, #0x20]                     
0x0118e4  mov      w0, #0x18                                 
0x0118e8  bl       #0x11950                                   ; -> sub_11950
0x0118ec  mov      x19, x0                                   
0x0118f0  stp      xzr, xzr, [x0]                            
0x0118f4  bl       #0x11630                                   ; -> sub_11630
0x0118f8  mov      x20, x0                                   
0x0118fc  mov      w1, #2                                    
0x011900  bl       #0x2be10                                   ; __open_2
0x011904  mov      w21, w0                                   
0x011908  str      w0, [x19, #0x10]                          
0x01190c  mov      x0, x20                                   
0x011910  bl       #0x2bd90                                   ; free
0x011914  cmn      w21, #1                                   
0x011918  b.eq     #0x11934                                  
0x01191c  adrp     x8, #0x30000                              
0x011920  ldr      x21, [sp, #0x10]                          
0x011924  str      x19, [x8, #0x890]                         
0x011928  ldp      x20, x19, [sp, #0x20]                     
0x01192c  ldp      x29, x30, [sp], #0x30                     
0x011930  ret                                                
0x011934  mov      w0, wzr                                   
0x011938  bl       #0x2be20                                   ; exit
0x01193c  mov      x20, x0                                   
0x011940  mov      x0, x19                                   
0x011944  bl       #0x119cc                                   ; -> sub_119cc
0x011948  mov      x0, x20                                   
0x01194c  bl       #0x27c00                                   ; -> sub_27c00
0x011950  paciasp                                            
0x011954  stp      x29, x30, [sp, #-0x20]!                   
0x011958  str      x19, [sp, #0x10]                          
0x01195c  mov      x29, sp                                   
0x011960  cmp      x0, #0                                    
0x011964  csinc    x19, x0, xzr, ne                          
0x011968  mov      x0, x19                                   
0x01196c  bl       #0x2bdc0                                   ; malloc
0x011970  cbnz     x0, #0x11984                              
0x011974  bl       #0x11f04                                   ; -> sub_11f04
0x011978  cbz      x0, #0x11994                              
0x01197c  blr      x0                                        
0x011980  b        #0x11968                                   ; -> sub_11968
0x011984  ldr      x19, [sp, #0x10]                          
0x011988  ldp      x29, x30, [sp], #0x20                     
0x01198c  autiasp                                            
0x011990  ret                                                
0x011994  mov      w0, #8                                    
0x011998  bl       #0x11a04                                   ; -> sub_11a04
0x01199c  mov      x19, x0                                   
0x0119a0  bl       #0x27998                                   ; -> sub_27998
0x0119a4  adrp     x1, #0x2f000                              
0x0119a8  adrp     x2, #0x2f000                              
0x0119ac  mov      x0, x19                                   
0x0119b0  ldr      x1, [x1, #0x570]                          
0x0119b4  ldr      x2, [x2, #0x578]                          
0x0119b8  bl       #0x11a58                                   ; -> sub_11a58
0x0119bc  paciasp                                            
0x0119c0  str      x30, [sp, #-0x10]!                        
0x0119c4  bl       #0x11b80                                   ; -> sub_11b80
0x0119c8  bl       #0x11e4c                                   ; -> sub_11e4c