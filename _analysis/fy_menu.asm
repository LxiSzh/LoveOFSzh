0x041c60  cmp      w8, #0x610                                  
0x041c64  b.eq     #0x41c70                                    
0x041c68  cmp      w8, #0x688                                  
0x041c6c  b.ne     #0x41d2c                                    
0x041c70  stp      xzr, xzr, [x29, #-0xc0]                     
0x041c74  stur     xzr, [x29, #-0xb0]                          
0x041c78  adrp     x1, #0x740000                               
0x041c7c  sub      x0, x29, #0xc0                              
0x041c80  mov      w2, #0xc                                    
0x041c84  add      x1, x1, #0xcd7                               ; '路飞状态'
0x041c88  bl       #0x45704                                    
0x041c8c  ldurb    w8, [x29, #-0xc0]                           
0x041c90  ldur     x9, [x29, #-0xb0]                           
0x041c94  tst      w8, #1                                      
0x041c98  ldr      x8, [sp, #0xa0]                             
0x041c9c  csel     x0, x8, x9, eq                              
0x041ca0  mov      w2, #1                                      
0x041ca4  mov      x1, xzr                                     
0x041ca8  fmov     s0, #-1.00000000                            
0x041cac  bl       #0x4c5b4                                    
0x041cb0  ldurb    w9, [x29, #-0xc0]                           
0x041cb4  adrp     x8, #0xcb8000                               
0x041cb8  ldr      s1, [sp, #0x278]                            
0x041cbc  add      x8, x8, #0x210                               ; G_0xcb8210
0x041cc0  ldp      s3, s4, [x8]                                
0x041cc4  ldp      s5, s6, [x8, #8]                            
0x041cc8  adrp     x8, #0xcb8000                               
0x041ccc  fmov     s2, #-0.50000000                            
0x041cd0  add      x8, x8, #0x1e0                               ; G_0xcb81e0
0x041cd4  ldur     x10, [x29, #-0xb0]                          
0x041cd8  tst      w9, #1                                      
0x041cdc  ldr      x9, [sp, #0xa0]                             
0x041ce0  fmul     s0, s0, s2                                  
0x041ce4  ldr      s2, [sp, #0x27c]                            
0x041ce8  mov      x11, x8                                     
0x041cec  ldr      s16, [sp, #0x94]                            
0x041cf0  ldr      s7, [x8]                                    
0x041cf4  ldur     x8, [x8, #4]                                
0x041cf8  fadd     s1, s1, s0                                  
0x041cfc  ldr      s0, [x11, #0xc]                             
0x041d00  csel     x0, x9, x10, eq                             
0x041d04  fadd     s2, s2, s16                                 
0x041d08  str      s0, [sp, #0xc]                              
0x041d0c  ldr      s0, [sp, #0x90]                             
0x041d10  stur     x8, [sp, #4]                                
0x041d14  str      s7, [sp]                                    
0x041d18  bl       #0x3cd98                                    
0x041d1c  ldurb    w8, [x29, #-0xc0]                           
0x041d20  tbz      w8, #0, #0x41d2c                            
0x041d24  ldur     x0, [x29, #-0xb0]                           
0x041d28  bl       #0x3a930                                     ; _ZdlPv
0x041d2c  ldr      w8, [sp, #0x30]                             
0x041d30  add      w23, w23, w8                                
0x041d34  eor      w8, w8, #1                                  
0x041d38  add      w24, w24, w8                                
0x041d3c  adrp     x8, #0xcb8000                               
0x041d40  add      x8, x8, #0x148                               ; G_0xcb8148
0x041d44  ldrb     w8, [x8, #7]                                
0x041d48  cbz      w8, #0x41ea0                                
0x041d4c  bl       #0x4268c                                    
0x041d50  mov      x1, x0                                      
0x041d54  mov      x0, x27                                     
0x041d58  bl       #0xd9898                                    
0x041d5c  tbz      w0, #0, #0x41ea0                            
0x041d60  ldr      x8, [x27, #0x208]                           
0x041d64  cbz      x8, #0x41f6c                                
0x041d68  mov      x0, x27                                     
0x041d6c  mov      x1, x22                                     
0x041d70  bl       #0x102bf8                                   
0x041d74  mov      v15.16b, v0.16b                             
0x041d78  str      xzr, [sp, #0xd0]                            
0x041d7c  mov      x0, x27                                     
0x041d80  bl       #0xffc14                                    
0x041d84  stp      s0, s1, [x29, #-0xc0]                       
0x041d88  stur     s2, [x29, #-0xb8]                           
0x041d8c  sub      x1, x29, #0xc0                              
0x041d90  mov      w2, #1                                      
0x041d94  add      x3, sp, #0xd0                               
0x041d98  mov      x0, x21                                     
0x041d9c  bl       #0x12988c                                   
0x041da0  tbz      w0, #0, #0x41ea0                            
0x041da4  mov      w8, #0xe                                    
0x041da8  stp      xzr, xzr, [x29, #-0xc0]                     
0x041dac  sturb    w8, [x29, #-0xc0]                           
0x041db0  ldr      x8, [sp, #0xa0]                             
0x041db4  mov      w9, #0x78                                   
0x041db8  stur     xzr, [x29, #-0xb0]                          
0x041dbc  strb     w9, [x8, #6]                                
0x041dc0  mov      w9, #0x6f42                                 
0x041dc4  strh     w9, [x8, #4]                                
0x041dc8  mov      w9, #0x6f4c                                 
0x041dcc  movk     w9, #0x746f, lsl #16                        
0x041dd0  str      w9, [x8]                                    
0x041dd4  sturb    wzr, [x29, #-0xb8]                          
0x041dd8  adrp     x1, #0x963000                               
0x041ddc  sub      x0, x29, #0xc0                              
0x041de0  add      x1, x1, #0xbc4                              
0x041de4  mov      x2, xzr                                     
0x041de8  bl       #0x45704                                    
0x041dec  fdiv     s0, s15, s8                                 
0x041df0  fcvtzs   w0, s0                                      
0x041df4  add      x8, sp, #0xe8                               
0x041df8  bl       #0x3abb0                                     ; _ZNSt6__ndk19to_stringEi
0x041dfc  ldrb     w8, [sp, #0xe8]                             
0x041e00  ldp      x10, x9, [sp, #0xf0]                        
0x041e04  lsr      w11, w8, #1                                 
0x041e08  tst      w8, #1                                      
0x041e0c  ldr      x8, [sp, #0x98]                             
0x041e10  csel     x2, x11, x10, eq                            
0x041e14  csel     x1, x8, x9, eq                              
0x041e18  sub      x0, x29, #0xc0                              
0x041e1c  bl       #0x45704                                    
0x041e20  ldrb     w8, [sp, #0xe8]                             
0x041e24  tbz      w8, #0, #0x41e30                            
0x041e28  ldr      x0, [sp, #0xf8]                             
0x041e2c  bl       #0x3a930                                     ; _ZdlPv
0x041e30  adrp     x1, #0xacb000                               
0x041e34  sub      x0, x29, #0xc0                              
0x041e38  mov      w2, #1                                      
0x041e3c  add      x1, x1, #0xcd6                               ; 'M'
0x041e40  bl       #0x45704                                    
0x041e44  adrp     x8, #0xcb8000                               
0x041e48  ldr      s0, [x8, #0x14]                             
0x041e4c  ldr      x8, [sp, #0xd0]                             
0x041e50  ldurb    w9, [x29, #-0xc0]                           
0x041e54  ldur     x10, [x29, #-0xb0]                          
0x041e58  fmov     s1, #22.00000000                            
0x041e5c  str      x8, [sp, #0xe8]                             
0x041e60  ldr      x8, [sp, #0xa0]                             
0x041e64  tst      w9, #1                                      
0x041e68  fdiv     s0, s0, s1                                  
0x041e6c  csel     x4, x8, x10, eq                             
0x041e70  add      x2, sp, #0xe8                               
0x041e74  mov      w3, #-0xff0001                              
0x041e78  fmov     s1, wzr                                     
0x041e7c  mov      x0, x20                                     
0x041e80  mov      x1, xzr                                     
0x041e84  mov      x5, xzr                                     
0x041e88  mov      x6, xzr                                     
0x041e8c  bl       #0x72530                                    
0x041e90  ldurb    w8, [x29, #-0xc0]                           
0x041e94  tbz      w8, #0, #0x41ea0                            
0x041e98  ldur     x0, [x29, #-0xb0]                           
0x041e9c  bl       #0x3a930                                     ; _ZdlPv
0x041ea0  adrp     x8, #0xcb8000                               
0x041ea4  ldrb     w8, [x8, #0x148]                            
0x041ea8  cbz      w8, #0x41f6c                                
0x041eac  bl       #0x42750                                    
0x041eb0  mov      x1, x0                                      
0x041eb4  mov      x0, x27                                     
0x041eb8  bl       #0xd9898                                    
0x041ebc  tbz      w0, #0, #0x41f6c                            
0x041ec0  stp      xzr, xzr, [x29, #-0xc0]                     
0x041ec4  stur     xzr, [x29, #-0xb0]                          
0x041ec8  adrp     x1, #0x740000                               
0x041ecc  sub      x0, x29, #0xc0                              
0x041ed0  mov      w2, #0xd                                    
0x041ed4  add      x1, x1, #0xce4                               ; '剩余人数:'
0x041ed8  bl       #0x45704                                    
0x041edc  ldr      w0, [x27, #0xbd4]                           
0x041ee0  add      x8, sp, #0xe8                               
0x041ee4  bl       #0x3abb0                                     ; _ZNSt6__ndk19to_stringEi
0x041ee8  ldrb     w8, [sp, #0xe8]                             
0x041eec  ldp      x10, x9, [sp, #0xf0]                        
0x041ef0  lsr      w11, w8, #1                                 
0x041ef4  tst      w8, #1                                      
0x041ef8  ldr      x8, [sp, #0x98]                             
0x041efc  csel     x2, x11, x10, eq                            
0x041f00  csel     x1, x8, x9, eq                              
0x041f04  sub      x0, x29, #0xc0                              
0x041f08  bl       #0x45704                                    
0x041f0c  ldrb     w8, [sp, #0xe8]                             
0x041f10  tbz      w8, #0, #0x41f1c                            
0x041f14  ldr      x0, [sp, #0xf8]                             
0x041f18  bl       #0x3a930                                     ; _ZdlPv
0x041f1c  adrp     x8, #0xcb8000                               
0x041f20  ldr      w8, [x8, #0x1a4]                            
0x041f24  adrp     x9, #0xcb8000                               
0x041f28  add      x9, x9, #0x1e0                               ; G_0xcb81e0
0x041f2c  mov      x11, x9                                     
0x041f30  ldp      s1, s2, [x9]                                
0x041f34  ldurb    w9, [x29, #-0xc0]                           
0x041f38  ldur     x10, [x29, #-0xb0]                          
0x041f3c  sub      w0, w8, #0x5aa                              
0x041f40  ldr      x8, [sp, #0xa0]                             
0x041f44  ldp      s3, s4, [x11, #8]                           
0x041f48  tst      w9, #1                                      
0x041f4c  csel     x2, x8, x10, eq                             
0x041f50  mov      w1, #0xa5                                   
0x041f54  fmov     s0, #30.00000000                            
0x041f58  bl       #0x3cb9c                                    
0x041f5c  ldurb    w8, [x29, #-0xc0]                           
0x041f60  tbz      w8, #0, #0x41f6c                            
0x041f64  ldur     x0, [x29, #-0xb0]                           
0x041f68  bl       #0x3a930                                     ; _ZdlPv
0x041f6c  ldur     x8, [x29, #-0xd0]                           
0x041f70  add      x26, x26, #1                                
0x041f74  sub      x8, x8, x19                                 
0x041f78  asr      x8, x8, #3                                  
0x041f7c  cmp      x8, x26                                     
0x041f80  b.hi     #0x409e0                                    
0x041f84  b        #0x4077c                                    
0x041f88  bl       #0x3ac40                                     ; __stack_chk_fail
0x041f8c  b        #0x42074                                    
0x041f90  mov      x20, x0                                     
0x041f94  cbz      x19, #0x42478                               
0x041f98  b        #0x424ac                                    
0x041f9c  mov      x20, x0                                     
0x041fa0  cbz      x19, #0x42478                               
0x041fa4  b        #0x424ac                                    
0x041fa8  mov      x20, x0                                     
0x041fac  cbz      x19, #0x42478                               
0x041fb0  b        #0x424ac                                    
0x041fb4  mov      x20, x0                                     
0x041fb8  cbz      x19, #0x42478                               
0x041fbc  b        #0x424ac                                    
0x041fc0  mov      x20, x0                                     
0x041fc4  cbz      x19, #0x42478                               
0x041fc8  b        #0x424ac                                    
0x041fcc  mov      x20, x0                                     
0x041fd0  cbz      x19, #0x42478                               
0x041fd4  b        #0x424ac                                    
0x041fd8  mov      x20, x0                                     
0x041fdc  cbz      x19, #0x42478                               
0x041fe0  b        #0x424ac                                    
0x041fe4  mov      x20, x0                                     
0x041fe8  cbz      x19, #0x42478                               
0x041fec  b        #0x424ac                                    
0x041ff0  mov      x20, x0                                     
0x041ff4  cbz      x19, #0x42478                               
0x041ff8  b        #0x424ac                                    
0x041ffc  mov      x20, x0                                     
0x042000  cbz      x19, #0x42478                               
0x042004  b        #0x424ac                                    
0x042008  mov      x20, x0                                     
0x04200c  cbz      x19, #0x42478                               
0x042010  b        #0x424ac                                    
0x042014  mov      x20, x0                                     
0x042018  cbz      x19, #0x42478                               
0x04201c  b        #0x424ac                                    
0x042020  b        #0x4241c                                    
0x042024  ldrb     w8, [sp, #0xd0]                             
0x042028  mov      x20, x0                                     
0x04202c  tbz      w8, #0, #0x42078                            
0x042030  ldr      x0, [sp, #0xe0]                             
0x042034  bl       #0x3a930                                     ; _ZdlPv
0x042038  ldrb     w8, [sp, #0xe8]                             
0x04203c  tbnz     w8, #0, #0x42408                            
0x042040  b        #0x4246c                                    
0x042044  mov      x20, x0                                     
0x042048  cbz      x19, #0x42478                               
0x04204c  b        #0x424ac                                    
0x042050  mov      x20, x0                                     
0x042054  cbz      x19, #0x42478                               
0x042058  b        #0x424ac                                    
0x04205c  mov      x20, x0                                     
0x042060  cbz      x19, #0x42478                               
0x042064  b        #0x424ac                                    
0x042068  mov      x20, x0                                     
0x04206c  cbz      x19, #0x42478                               
0x042070  b        #0x424ac                                    
0x042074  mov      x20, x0                                     
0x042078  ldrb     w8, [sp, #0xe8]                             
0x04207c  tbnz     w8, #0, #0x42408                            
0x042080  b        #0x4246c                                    
0x042084  mov      x20, x0                                     
0x042088  cbz      x19, #0x42478                               
0x04208c  b        #0x424ac                                    
0x042090  mov      x20, x0                                     
0x042094  cbz      x19, #0x42478                               
0x042098  b        #0x424ac                                    
0x04209c  mov      x20, x0                                     
0x0420a0  cbz      x19, #0x42478                               
0x0420a4  b        #0x424ac                                    
0x0420a8  b        #0x4241c                                    
0x0420ac  b        #0x423fc                                    
0x0420b0  b        #0x4241c                                    
0x0420b4  mov      x20, x0                                     
0x0420b8  cbz      x19, #0x42478                               
0x0420bc  b        #0x424ac                                    
0x0420c0  mov      x20, x0                                     
0x0420c4  cbz      x19, #0x42478                               
0x0420c8  b        #0x424ac                                    
0x0420cc  mov      x20, x0                                     
0x0420d0  cbz      x19, #0x42478                               
0x0420d4  b        #0x424ac                                    
0x0420d8  mov      x20, x0                                     
0x0420dc  cbz      x19, #0x42478                               
0x0420e0  b        #0x424ac                                    
0x0420e4  mov      x20, x0                                     
0x0420e8  cbz      x19, #0x42478                               
0x0420ec  b        #0x424ac                                    
0x0420f0  mov      x20, x0                                     
0x0420f4  cbz      x19, #0x42478                               
0x0420f8  b        #0x424ac                                    
0x0420fc  mov      x20, x0                                     
0x042100  cbz      x19, #0x42478                               
0x042104  b        #0x424ac                                    
0x042108  b        #0x4241c                                    
0x04210c  mov      x20, x0                                     
0x042110  cbz      x19, #0x42478                               
0x042114  b        #0x424ac                                    
0x042118  mov      x20, x0                                     
0x04211c  cbz      x19, #0x42478                               
0x042120  b        #0x424ac                                    
0x042124  mov      x20, x0                                     
0x042128  cbz      x19, #0x42478                               
0x04212c  b        #0x424ac                                    
0x042130  mov      x20, x0                                     
0x042134  cbz      x19, #0x42478                               
0x042138  b        #0x424ac                                    
0x04213c  mov      x20, x0                                     
0x042140  cbz      x19, #0x42478                               
0x042144  b        #0x424ac                                    
0x042148  b        #0x4241c                                    
0x04214c  mov      x20, x0                                     
0x042150  cbz      x19, #0x42478                               
0x042154  b        #0x424ac                                    
0x042158  mov      x20, x0                                     
0x04215c  cbz      x19, #0x42478                               
0x042160  b        #0x424ac                                    
0x042164  mov      x20, x0                                     
0x042168  cbz      x19, #0x42478                               
0x04216c  b        #0x424ac                                    
0x042170  mov      x20, x0                                     
0x042174  cbz      x19, #0x42478                               
0x042178  b        #0x424ac                                    
0x04217c  mov      x20, x0                                     
0x042180  cbz      x19, #0x42478                               
0x042184  b        #0x424ac                                    
0x042188  mov      x20, x0                                     
0x04218c  cbz      x19, #0x42478                               
0x042190  b        #0x424ac                                    
0x042194  mov      x20, x0                                     
0x042198  cbz      x19, #0x42478                               
0x04219c  b        #0x424ac                                    
0x0421a0  mov      x20, x0                                     
0x0421a4  cbz      x19, #0x42478                               
0x0421a8  b        #0x424ac                                    
0x0421ac  mov      x20, x0                                     
0x0421b0  cbz      x19, #0x42478                               
0x0421b4  b        #0x424ac                                    
0x0421b8  mov      x20, x0                                     
0x0421bc  cbz      x19, #0x42478                               
0x0421c0  b        #0x424ac                                    
0x0421c4  mov      x20, x0                                     
0x0421c8  cbz      x19, #0x42478                               
0x0421cc  b        #0x424ac                                    
0x0421d0  mov      x20, x0                                     
0x0421d4  cbz      x19, #0x42478                               
0x0421d8  b        #0x424ac                                    
0x0421dc  mov      x20, x0                                     
0x0421e0  cbz      x19, #0x42478                               
0x0421e4  b        #0x424ac                                    
0x0421e8  mov      x20, x0                                     
0x0421ec  cbz      x19, #0x42478                               
0x0421f0  b        #0x424ac                                    
0x0421f4  mov      x20, x0                                     
0x0421f8  cbz      x19, #0x42478                               
0x0421fc  b        #0x424ac                                    
0x042200  mov      x20, x0                                     
0x042204  cbz      x19, #0x42478                               
0x042208  b        #0x424ac                                    
0x04220c  mov      x20, x0                                     
0x042210  cbz      x19, #0x42478                               
0x042214  b        #0x424ac                                    
0x042218  mov      x20, x0                                     
0x04221c  cbz      x19, #0x42478                               
0x042220  b        #0x424ac                                    
0x042224  mov      x20, x0                                     
0x042228  cbz      x19, #0x42478                               
0x04222c  b        #0x424ac                                    
0x042230  mov      x20, x0                                     
0x042234  cbz      x19, #0x42478                               
0x042238  b        #0x424ac                                    
0x04223c  mov      x20, x0                                     
0x042240  cbz      x19, #0x42478                               
0x042244  b        #0x424ac                                    
0x042248  mov      x20, x0                                     
0x04224c  cbz      x19, #0x42478                               
0x042250  b        #0x424ac                                    
0x042254  mov      x20, x0                                     
0x042258  cbz      x19, #0x42478                               
0x04225c  b        #0x424ac                                    
0x042260  mov      x20, x0                                     
0x042264  cbz      x19, #0x42478                               
0x042268  b        #0x424ac                                    
0x04226c  mov      x20, x0                                     
0x042270  cbz      x19, #0x42478                               
0x042274  b        #0x424ac                                    
0x042278  mov      x20, x0                                     
0x04227c  cbz      x19, #0x42478                               
0x042280  b        #0x424ac                                    
0x042284  mov      x20, x0                                     
0x042288  cbz      x19, #0x42478                               
0x04228c  b        #0x424ac                                    
0x042290  mov      x20, x0                                     
0x042294  cbz      x19, #0x42478                               
0x042298  b        #0x424ac                                    
0x04229c  mov      x20, x0                                     
0x0422a0  cbz      x19, #0x42478                               
0x0422a4  b        #0x424ac                                    
0x0422a8  mov      x20, x0                                     
0x0422ac  cbz      x19, #0x42478                               
0x0422b0  b        #0x424ac                                    
0x0422b4  mov      x20, x0                                     
0x0422b8  cbz      x19, #0x42478                               
0x0422bc  b        #0x424ac                                    
0x0422c0  mov      x20, x0                                     
0x0422c4  cbz      x19, #0x42478                               
0x0422c8  b        #0x424ac                                    
0x0422cc  mov      x20, x0                                     
0x0422d0  cbz      x19, #0x42478                               
0x0422d4  b        #0x424ac                                    
0x0422d8  mov      x20, x0                                     
0x0422dc  cbz      x19, #0x42478                               
0x0422e0  b        #0x424ac                                    
0x0422e4  mov      x20, x0                                     
0x0422e8  cbz      x19, #0x42478                               
0x0422ec  b        #0x424ac                                    
0x0422f0  mov      x20, x0                                     
0x0422f4  cbz      x19, #0x42478                               
0x0422f8  b        #0x424ac                                    
0x0422fc  mov      x20, x0                                     
0x042300  cbz      x19, #0x42478                               
0x042304  b        #0x424ac                                    
0x042308  mov      x20, x0                                     
0x04230c  cbz      x19, #0x42478                               
0x042310  b        #0x424ac                                    
0x042314  mov      x20, x0                                     
0x042318  cbz      x19, #0x42478                               
0x04231c  b        #0x424ac                                    
0x042320  mov      x20, x0                                     
0x042324  cbz      x19, #0x42478                               
0x042328  b        #0x424ac                                    
0x04232c  mov      x20, x0                                     
0x042330  cbz      x19, #0x42478                               
0x042334  b        #0x424ac                                    
0x042338  mov      x20, x0                                     
0x04233c  cbz      x19, #0x42478                               
0x042340  b        #0x424ac                                    
0x042344  mov      x20, x0                                     
0x042348  cbz      x19, #0x42478                               
0x04234c  b        #0x424ac                                    
0x042350  mov      x20, x0                                     
0x042354  cbz      x19, #0x42478                               
0x042358  b        #0x424ac                                    
0x04235c  mov      x20, x0                                     
0x042360  cbz      x19, #0x42478                               
0x042364  b        #0x424ac                                    
0x042368  mov      x20, x0                                     
0x04236c  cbz      x19, #0x42478                               
0x042370  b        #0x424ac                                    
0x042374  mov      x20, x0                                     
0x042378  cbz      x19, #0x42478                               
0x04237c  b        #0x424ac                                    
0x042380  mov      x20, x0                                     
0x042384  cbz      x19, #0x42478                               
0x042388  b        #0x424ac                                    
0x04238c  mov      x20, x0                                     
0x042390  cbz      x19, #0x42478                               
0x042394  b        #0x424ac                                    
0x042398  mov      x20, x0                                     
0x04239c  cbz      x19, #0x42478                               
0x0423a0  b        #0x424ac                                    
0x0423a4  mov      x20, x0                                     
0x0423a8  cbz      x19, #0x42478                               
0x0423ac  b        #0x424ac                                    
0x0423b0  mov      x20, x0                                     
0x0423b4  cbz      x19, #0x42478                               
0x0423b8  b        #0x424ac                                    
0x0423bc  mov      x20, x0                                     
0x0423c0  cbz      x19, #0x42478                               
0x0423c4  b        #0x424ac                                    
0x0423c8  mov      x20, x0                                     
0x0423cc  cbz      x19, #0x42478                               
0x0423d0  b        #0x424ac                                    
0x0423d4  b        #0x4241c                                    
0x0423d8  b        #0x423fc                                    
0x0423dc  b        #0x4241c                                    
0x0423e0  mov      x20, x0                                     
0x0423e4  cbz      x19, #0x42478                               
0x0423e8  b        #0x424ac                                    
0x0423ec  b        #0x4241c                                    
0x0423f0  mov      x20, x0                                     
0x0423f4  cbz      x19, #0x42478                               
0x0423f8  b        #0x424ac                                    
0x0423fc  ldrb     w8, [sp, #0xe8]                             
0x042400  mov      x20, x0                                     
0x042404  tbz      w8, #0, #0x4246c                            
0x042408  ldr      x0, [sp, #0xf8]                             
0x04240c  bl       #0x3a930                                     ; _ZdlPv
0x042410  ldurb    w8, [x29, #-0xc0]                           
0x042414  tbz      w8, #0, #0x42474                            
0x042418  b        #0x42428                                    
0x04241c  mov      x20, x0                                     
0x042420  ldurb    w8, [x29, #-0xc0]                           
0x042424  tbz      w8, #0, #0x42474                            
0x042428  ldur     x0, [x29, #-0xb0]                           
0x04242c  bl       #0x3a930                                     ; _ZdlPv
0x042430  cbz      x19, #0x42478                               
0x042434  b        #0x424ac                                    
0x042438  mov      x20, x0                                     
0x04243c  cbz      x19, #0x42478                               
0x042440  b        #0x424ac                                    
0x042444  mov      x20, x0                                     
0x042448  cbz      x19, #0x42478                               
0x04244c  b        #0x424ac                                    
0x042450  mov      x20, x0                                     
0x042454  cbz      x19, #0x42478                               
0x042458  b        #0x424ac                                    
0x04245c  mov      x20, x0                                     
0x042460  cbz      x19, #0x42478                               
0x042464  b        #0x424ac                                    
0x042468  mov      x20, x0                                     
0x04246c  ldurb    w8, [x29, #-0xc0]                           
0x042470  tbnz     w8, #0, #0x42428                            
0x042474  cbnz     x19, #0x424ac                               
0x042478  mov      x0, x20                                     
0x04247c  bl       #0x737ebc                                   
0x042480  mov      x20, x0                                     
0x042484  cbz      x19, #0x42478                               
0x042488  b        #0x424ac                                    
0x04248c  mov      x20, x0                                     
0x042490  cbz      x19, #0x42478                               
0x042494  b        #0x424ac                                    
0x042498  mov      x20, x0                                     
0x04249c  cbz      x19, #0x42478                               
0x0424a0  b        #0x424ac                                    
0x0424a4  mov      x20, x0                                     
0x0424a8  cbz      x19, #0x42478                               
0x0424ac  mov      x0, x19                                     
0x0424b0  stur     x19, [x29, #-0xd0]                          
0x0424b4  bl       #0x3a930                                     ; _ZdlPv
0x0424b8  mov      x0, x20                                     
0x0424bc  bl       #0x737ebc                                   
0x0424c0  sub      sp, sp, #0x40                               
0x0424c4  stp      x20, x19, [sp, #0x20]                       
0x0424c8  stp      x29, x30, [sp, #0x30]                       
0x0424cc  add      x29, sp, #0x30                              
0x0424d0  mrs      x19, tpidr_el0                              
0x0424d4  ldr      x8, [x19, #0x28]                            
0x0424d8  adrp     x20, #0xcb8000                              
0x0424dc  str      x8, [sp, #0x18]                             
0x0424e0  ldr      x8, [x20, #0x630]                           
0x0424e4  cbnz     x8, #0x42540                                
0x0424e8  mov      w0, #0x40                                   
0x0424ec  bl       #0x3a700                                     ; _Znwm
0x0424f0  adrp     x9, #0x740000                               
0x0424f4  adrp     x8, #0x740000                               
0x0424f8  add      x9, x9, #0xf25                               ; 'Class ShadowTrackerExtra.STExtraPlayerController'
0x0424fc  ldr      q0, [x8, #0x860]                            
0x042500  ldp      q1, q2, [x9]                                
0x042504  ldr      q3, [x9, #0x20]                             
0x042508  str      x0, [sp, #0x10]                             
0x04250c  str      q0, [sp]                                    
0x042510  str      q1, [x0]                                    
0x042514  stp      q2, q3, [x0, #0x10]                         
0x042518  strb     wzr, [x0, #0x30]                            
0x04251c  mov      x0, sp                                      
0x042520  bl       #0x449d0                                    
0x042524  ldrb     w9, [sp]                                    
0x042528  mov      x8, x0                                      
0x04252c  str      x0, [x20, #0x630]                           
0x042530  tbz      w9, #0, #0x42540                            
0x042534  ldr      x0, [sp, #0x10]                             
0x042538  bl       #0x3a930                                     ; _ZdlPv
0x04253c  ldr      x8, [x20, #0x630]                           
0x042540  ldr      x9, [x19, #0x28]                            
0x042544  ldr      x10, [sp, #0x18]                            
0x042548  cmp      x9, x10                                     
0x04254c  b.ne     #0x42564                                    
0x042550  ldp      x29, x30, [sp, #0x30]                       
0x042554  ldp      x20, x19, [sp, #0x20]                       
0x042558  mov      x0, x8                                      
0x04255c  add      sp, sp, #0x40                               
0x042560  ret                                                  
0x042564  bl       #0x3ac40                                     ; __stack_chk_fail
0x042568  ldrb     w8, [sp]                                    
0x04256c  mov      x19, x0                                     
0x042570  tbz      w8, #0, #0x4257c                            
0x042574  ldr      x0, [sp, #0x10]                             
0x042578  bl       #0x3a930                                     ; _ZdlPv
0x04257c  mov      x0, x19                                     
0x042580  bl       #0x737ebc                                   
0x042584  sub      sp, sp, #0x60                               
0x042588  stp      x24, x23, [sp, #0x20]                       
0x04258c  stp      x22, x21, [sp, #0x30]                       
0x042590  stp      x20, x19, [sp, #0x40]                       
0x042594  stp      x29, x30, [sp, #0x50]                       
0x042598  add      x29, sp, #0x50                              
0x04259c  mrs      x24, tpidr_el0                              
0x0425a0  ldr      x8, [x24, #0x28]                            
0x0425a4  mov      x19, x0                                     
0x0425a8  mov      x0, x1                                      
0x0425ac  mov      x20, x1                                     
0x0425b0  str      x8, [sp, #0x18]                             
0x0425b4  stp      xzr, xzr, [sp]                              
0x0425b8  str      xzr, [sp, #0x10]                            
0x0425bc  bl       #0x3ab60                                     ; strlen
0x0425c0  mov      x21, x0                                     
0x0425c4  cmn      x0, #0x10                                   
0x0425c8  b.hs     #0x42664                                    
0x0425cc  cmp      x21, #0x17                                  
0x0425d0  b.hs     #0x425ec                                    
0x0425d4  mov      x9, sp                                      
0x0425d8  lsl      w8, w21, #1                                 
0x0425dc  orr      x22, x9, #1                                 
0x0425e0  strb     w8, [sp]                                    
0x0425e4  cbnz     x21, #0x4260c                               
0x0425e8  b        #0x4261c                                    
0x0425ec  add      x8, x21, #0x10                              
0x0425f0  and      x23, x8, #0xfffffffffffffff0                
0x0425f4  mov      x0, x23                                     
0x0425f8  bl       #0x3a700                                     ; _Znwm
0x0425fc  orr      x8, x23, #1                                 
0x042600  mov      x22, x0                                     
0x042604  stp      x21, x0, [sp, #8]                           
0x042608  str      x8, [sp]                                    
0x04260c  mov      x0, x22                                     
0x042610  mov      x1, x20                                     
0x042614  mov      x2, x21                                     
0x042618  bl       #0x3a330                                     ; memcpy
0x04261c  strb     wzr, [x22, x21]                             
0x042620  mov      x1, sp                                      
0x042624  mov      x0, x19                                     
0x042628  bl       #0x459f8                                    
0x04262c  ldrb     w8, [sp]                                    
0x042630  tbz      w8, #0, #0x4263c                            
0x042634  ldr      x0, [sp, #0x10]                             
0x042638  bl       #0x3a930                                     ; _ZdlPv
0x04263c  ldr      x8, [x24, #0x28]                            
0x042640  ldr      x9, [sp, #0x18]                             
0x042644  cmp      x8, x9                                      
0x042648  b.ne     #0x4266c                                    
0x04264c  ldp      x29, x30, [sp, #0x50]                       
0x042650  ldp      x20, x19, [sp, #0x40]                       
0x042654  ldp      x22, x21, [sp, #0x30]                       
0x042658  ldp      x24, x23, [sp, #0x20]                       
0x04265c  add      sp, sp, #0x60                               
0x042660  ret                                                  
0x042664  mov      x0, sp                                      
0x042668  bl       #0x451f4                                    
0x04266c  bl       #0x3ac40                                     ; __stack_chk_fail
0x042670  ldrb     w8, [sp]                                    
0x042674  mov      x19, x0                                     
0x042678  tbz      w8, #0, #0x42684                            
0x04267c  ldr      x0, [sp, #0x10]                             
0x042680  bl       #0x3a930                                     ; _ZdlPv
0x042684  mov      x0, x19                                     
0x042688  bl       #0x737ebc                                   
0x04268c  sub      sp, sp, #0x40                               
0x042690  stp      x20, x19, [sp, #0x20]                       
0x042694  stp      x29, x30, [sp, #0x30]                       
0x042698  add      x29, sp, #0x30                              
0x04269c  mrs      x19, tpidr_el0                              
0x0426a0  ldr      x8, [x19, #0x28]                            
0x0426a4  adrp     x20, #0xcb8000                              
0x0426a8  str      x8, [sp, #0x18]                             
0x0426ac  ldr      x8, [x20, #0x638]                           
0x0426b0  cbnz     x8, #0x4270c                                
0x0426b4  mov      w0, #0x30                                   
0x0426b8  bl       #0x3a700                                     ; _Znwm
0x0426bc  adrp     x9, #0x740000                               
0x0426c0  adrp     x8, #0x740000                               
0x0426c4  add      x9, x9, #0xf78                               ; 'Class ShadowTrackerExtra.PickUpListWrapperActor'
0x0426c8  ldr      q0, [x8, #0x800]                            
0x0426cc  ldur     q1, [x9, #0x1f]                             
0x0426d0  ldp      q2, q3, [x9]                                
0x0426d4  str      x0, [sp, #0x10]                             
0x0426d8  str      q0, [sp]                                    
0x0426dc  stur     q1, [x0, #0x1f]                             
0x0426e0  stp      q2, q3, [x0]                                
0x0426e4  strb     wzr, [x0, #0x2f]                            
0x0426e8  mov      x0, sp                                      
0x0426ec  bl       #0x449d0                                    
0x0426f0  ldrb     w9, [sp]                                    
0x0426f4  mov      x8, x0                                      
0x0426f8  str      x0, [x20, #0x638]                           
0x0426fc  tbz      w9, #0, #0x4270c                            
0x042700  ldr      x0, [sp, #0x10]                             
0x042704  bl       #0x3a930                                     ; _ZdlPv
0x042708  ldr      x8, [x20, #0x638]                           
0x04270c  ldr      x9, [x19, #0x28]                            
0x042710  ldr      x10, [sp, #0x18]                            
0x042714  cmp      x9, x10                                     
0x042718  b.ne     #0x42730                                    
0x04271c  ldp      x29, x30, [sp, #0x30]                       
0x042720  ldp      x20, x19, [sp, #0x20]                       
0x042724  mov      x0, x8                                      
0x042728  add      sp, sp, #0x40                               
0x04272c  ret                                                  
0x042730  bl       #0x3ac40                                     ; __stack_chk_fail
0x042734  ldrb     w8, [sp]                                    
0x042738  mov      x19, x0                                     
0x04273c  tbz      w8, #0, #0x42748                            
0x042740  ldr      x0, [sp, #0x10]                             
0x042744  bl       #0x3a930                                     ; _ZdlPv
0x042748  mov      x0, x19                                     
0x04274c  bl       #0x737ebc                                   
0x042750  sub      sp, sp, #0x40                               
0x042754  stp      x20, x19, [sp, #0x20]                       
0x042758  stp      x29, x30, [sp, #0x30]                       
0x04275c  add      x29, sp, #0x30                              
0x042760  mrs      x19, tpidr_el0                              
0x042764  ldr      x8, [x19, #0x28]                            
0x042768  adrp     x20, #0xcb8000                              
0x04276c  str      x8, [sp, #0x18]                             
0x042770  ldr      x8, [x20, #0x640]                           
0x042774  cbnz     x8, #0x427d0                                
0x042778  mov      w0, #0x30                                   
0x04277c  bl       #0x3a700                                     ; _Znwm
0x042780  adrp     x9, #0x740000                               
0x042784  adrp     x8, #0x740000                               
0x042788  add      x9, x9, #0xfa8                               ; 'Class ShadowTrackerExtra.STExtraGameStateBase'
0x04278c  ldr      q0, [x8, #0x870]                            
0x042790  ldur     q1, [x9, #0x1d]                             
0x042794  ldp      q2, q3, [x9]                                
0x042798  str      x0, [sp, #0x10]                             
0x04279c  str      q0, [sp]                                    
0x0427a0  stur     q1, [x0, #0x1d]                             
0x0427a4  stp      q2, q3, [x0]                                
0x0427a8  strb     wzr, [x0, #0x2d]                            
0x0427ac  mov      x0, sp                                      
0x0427b0  bl       #0x449d0                                    
0x0427b4  ldrb     w9, [sp]                                    
0x0427b8  mov      x8, x0                                      
0x0427bc  str      x0, [x20, #0x640]                           
0x0427c0  tbz      w9, #0, #0x427d0                            
0x0427c4  ldr      x0, [sp, #0x10]                             
0x0427c8  bl       #0x3a930                                     ; _ZdlPv
0x0427cc  ldr      x8, [x20, #0x640]                           
0x0427d0  ldr      x9, [x19, #0x28]                            
0x0427d4  ldr      x10, [sp, #0x18]                            
0x0427d8  cmp      x9, x10                                     
0x0427dc  b.ne     #0x427f4                                    
0x0427e0  ldp      x29, x30, [sp, #0x30]                       
0x0427e4  ldp      x20, x19, [sp, #0x20]                       
0x0427e8  mov      x0, x8                                      
0x0427ec  add      sp, sp, #0x40                               
0x0427f0  ret                                                  
0x0427f4  bl       #0x3ac40                                     ; __stack_chk_fail
0x0427f8  ldrb     w8, [sp]                                    
0x0427fc  mov      x19, x0                                     
0x042800  tbz      w8, #0, #0x4280c                            
0x042804  ldr      x0, [sp, #0x10]                             
0x042808  bl       #0x3a930                                     ; _ZdlPv
0x04280c  mov      x0, x19                                     
0x042810  bl       #0x737ebc                                   
0x042814  sub      sp, sp, #0x110                              
0x042818  stp      d9, d8, [sp, #0xa0]                         
0x04281c  str      x28, [sp, #0xb0]                            
0x042820  stp      x26, x25, [sp, #0xc0]                       
0x042824  stp      x24, x23, [sp, #0xd0]                       
0x042828  stp      x22, x21, [sp, #0xe0]                       
0x04282c  stp      x20, x19, [sp, #0xf0]                       
0x042830  stp      x29, x30, [sp, #0x100]                      
0x042834  add      x29, sp, #0x100                             
0x042838  mrs      x23, tpidr_el0                              
0x04283c  ldr      x8, [x23, #0x28]                            
0x042840  adrp     x22, #0xcb8000                              
0x042844  add      x22, x22, #0x1a4                             ; G_0xcb81a4
0x042848  mov      w2, #0x3057                                 
0x04284c  mov      x3, x22                                     
0x042850  mov      x19, x1                                     
0x042854  mov      x20, x0                                     
0x042858  stur     x8, [x29, #-0x68]                           
0x04285c  bl       #0x3b7f0                                     ; eglQuerySurface
0x042860  adrp     x21, #0xcb8000                              
0x042864  add      x21, x21, #0x1a8                             ; G_0xcb81a8
0x042868  mov      w2, #0x3056                                 
0x04286c  mov      x0, x20                                     
0x042870  mov      x1, x19                                     
0x042874  mov      x3, x21                                     
0x042878  bl       #0x3b7f0                                     ; eglQuerySurface
0x04287c  ldr      w8, [x22]                                   
0x042880  cmp      w8, #1                                      
0x042884  b.lt     #0x43be0                                    
0x042888  ldr      w8, [x21]                                   
0x04288c  cmp      w8, #0                                      
0x042890  b.le     #0x43be0                                    
0x042894  adrp     x21, #0xcb8000                              
0x042898  ldr      x8, [x21, #0x1b0]                           
0x04289c  cbz      x8, #0x43be0                                
0x0428a0  ldr      x0, [x8, #0x48]                             
0x0428a4  bl       #0x3ac60                                     ; ANativeWindow_getWidth
0x0428a8  ldr      x8, [x21, #0x1b0]                           
0x0428ac  scvtf    s0, w0                                      
0x0428b0  adrp     x9, #0xcb8000                               
0x0428b4  str      s0, [x9, #0x19c]                            
0x0428b8  ldr      x0, [x8, #0x48]                             
0x0428bc  bl       #0x3a3e0                                     ; ANativeWindow_getHeight
0x0428c0  ldr      x8, [x21, #0x1b0]                           
0x0428c4  scvtf    s0, w0                                      
0x0428c8  adrp     x9, #0xcb8000                               
0x0428cc  str      s0, [x9, #0x1a0]                            
0x0428d0  ldr      x0, [x8, #0x20]                             
0x0428d4  bl       #0x3acb0                                     ; AConfiguration_getDensity
0x0428d8  adrp     x24, #0xcb8000                              
0x0428dc  ldr      w10, [x24, #0x1a4]                          
0x0428e0  scvtf    s0, w0                                      
0x0428e4  adrp     x8, #0xcb8000                               
0x0428e8  adrp     x25, #0xcb8000                              
0x0428ec  str      s0, [x8, #0x14]                             
0x0428f0  ldr      w8, [x25, #0x1a8]                           
0x0428f4  cmp      w10, #0                                     
0x0428f8  cinc     w10, w10, lt                                
0x0428fc  asr      w10, w10, #1                                
0x042900  adrp     x9, #0xcb8000                               
0x042904  scvtf    s0, w10                                     
0x042908  adrp     x26, #0xcb8000                              
0x04290c  str      s0, [x9, #0x194]                            
0x042910  ldrb     w9, [x26, #0x1b8]                           
0x042914  cmp      w8, #0                                      
0x042918  cinc     w8, w8, lt                                  
0x04291c  asr      w8, w8, #1                                  
0x042920  scvtf    s0, w8                                      
0x042924  adrp     x8, #0xcb8000                               
0x042928  str      s0, [x8, #0x198]                            
0x04292c  cbnz     w9, #0x42a20                                
0x042930  adrp     x0, #0x740000                               
0x042934  add      x0, x0, #0xcf2                               ; '1.85 WIP'
0x042938  mov      w1, #0x1558                                 
0x04293c  mov      w2, #0x418                                  
0x042940  mov      w3, #8                                      
0x042944  mov      w4, #0x10                                   
0x042948  mov      w5, #0x14                                   
0x04294c  mov      w6, #2                                      
0x042950  bl       #0x60ad0                                    
0x042954  mov      x0, xzr                                     
0x042958  bl       #0x4f074                                    
0x04295c  bl       #0x50b7c                                    
0x042960  mov      x21, x0                                     
0x042964  str      xzr, [x0, #0x18]                            
0x042968  mov      x0, xzr                                     
0x04296c  bl       #0x6d148                                    
0x042970  adrp     x0, #0x740000                               
0x042974  add      x0, x0, #0xcfb                               ; '#version 300 es'
0x042978  bl       #0xac378                                    
0x04297c  add      x0, sp, #0x10                               
0x042980  bl       #0x743b8                                    
0x042984  mov      w8, #0x41b00000                             
0x042988  str      w8, [sp, #0x24]                             
0x04298c  ldr      x22, [x21, #0xa0]                           
0x042990  mov      x0, x22                                     
0x042994  bl       #0x7c4c4                                    
0x042998  adrp     x1, #0x740000                               
0x04299c  mov      w2, #0x157c                                 
0x0429a0  mov      x4, x0                                      
0x0429a4  add      x1, x1, #0xff8                              
0x0429a8  fmov     s0, #25.00000000                            
0x0429ac  movk     w2, #0x1f, lsl #16                          
0x0429b0  mov      x0, x22                                     
0x0429b4  mov      x3, xzr                                     
0x0429b8  bl       #0x75230                                    
0x0429bc  ldr      x0, [x21, #0xa0]                            
0x0429c0  add      x1, sp, #0x10                               
0x0429c4  bl       #0x74e44                                    
0x0429c8  bl       #0x4b420                                    
0x0429cc  adrp     x8, #0x740000                               
0x0429d0  ldr      q0, [x8, #0x880]                            
0x0429d4  movi     v1.2s, #0x3f, lsl #24                       
0x0429d8  str      wzr, [x0, #0x10]                            
0x0429dc  str      wzr, [x0, #0x44]                            
0x0429e0  stur     q0, [x0, #0x74]                             
0x0429e4  str      d1, [x0, #0x20]                             
0x0429e8  bl       #0x4b420                                    
0x0429ec  adrp     x8, #0x740000                               
0x0429f0  ldr      s0, [x8, #0xbb8]                            
0x0429f4  bl       #0x473b8                                    
0x0429f8  adrp     x1, #0x3d000                                
0x0429fc  add      x1, x1, #0x98c                               ; sub_3d98c
0x042a00  add      x0, sp, #8                                  
0x042a04  bl       #0x44328                                    
0x042a08  add      x0, sp, #8                                  
0x042a0c  bl       #0x3b130                                     ; _ZNSt6__ndk16thread6detachEv
0x042a10  mov      w8, #1                                      
0x042a14  add      x0, sp, #8                                  
0x042a18  strb     w8, [x26, #0x1b8]                           
0x042a1c  bl       #0x3b3d0                                     ; _ZNSt6__ndk16threadD1Ev
0x042a20  bl       #0x50b7c                                    
0x042a24  bl       #0xac554                                    
0x042a28  ldr      w0, [x24, #0x1a4]                           
0x042a2c  ldr      w1, [x25, #0x1a8]                           
0x042a30  bl       #0xab12c                                    
0x042a34  bl       #0x51dec                                    
0x042a38  bl       #0x50cc8                                    
0x042a3c  bl       #0x402b4                                    
0x042a40  adrp     x21, #0xcb8000                              
0x042a44  add      x21, x21, #0x148                             ; G_0xcb8148
0x042a48  ldrb     w8, [x21, #0x15]                            
0x042a4c  cbz      w8, #0x42b48                                
0x042a50  bl       #0x5e85c                                    
0x042a54  movi     v0.2s, #0xc0, lsl #24                       
0x042a58  add      x0, sp, #0x10                               
0x042a5c  mov      w1, wzr                                     
0x042a60  str      d0, [sp, #0x10]                             
0x042a64  bl       #0x55d94                                    
0x042a68  adrp     x8, #0x740000                               
0x042a6c  ldr      q0, [x8, #0x890]                            
0x042a70  mov      w0, #5                                      
0x042a74  add      x1, sp, #0x10                               
0x042a78  str      q0, [sp, #0x10]                             
0x042a7c  bl       #0x4b774                                    
0x042a80  fmov     s0, wzr                                     
0x042a84  bl       #0x5fc9c                                    
0x042a88  adrp     x8, #0xcb8000                               
0x042a8c  add      x8, x8, #0x418                               ; G_0xcb8418
0x042a90  ldarb    w8, [x8]                                    
0x042a94  tbz      w8, #0, #0x43c98                            
0x042a98  adrp     x8, #0xcb8000                               
0x042a9c  add      x8, x8, #0x408                               ; G_0xcb8408
0x042aa0  ldrb     w9, [x8, #0xd]                              
0x042aa4  cbz      w9, #0x42b0c                                
0x042aa8  ldrb     w10, [x8, #8]                               
0x042aac  adrp     x9, #0x740000                               
0x042ab0  ldrb     w13, [x8, #0xa]                             
0x042ab4  mov      w11, #0xed                                  
0x042ab8  ldr      d0, [x9, #0x9b0]                            
0x042abc  ldrb     w9, [x8, #0xb]                              
0x042ac0  ldrb     w12, [x8, #9]                               
0x042ac4  eor      w10, w10, w11                               
0x042ac8  ldrb     w11, [x8, #0xc]                             
0x042acc  ldr      d1, [x8]                                    
0x042ad0  mov      w14, #0xd3                                  
0x042ad4  eor      w13, w13, w14                               
0x042ad8  mov      w14, #0x15                                  
0x042adc  eor      w9, w9, w14                                 
0x042ae0  mov      w14, #0x97                                  
0x042ae4  eor      w11, w11, w14                               
0x042ae8  strb     w10, [x8, #8]                               
0x042aec  eor      w10, w12, #0x11111111                       
0x042af0  eor      v0.8b, v1.8b, v0.8b                         
0x042af4  strb     w10, [x8, #9]                               
0x042af8  strb     w13, [x8, #0xa]                             
0x042afc  strb     w9, [x8, #0xb]                              
0x042b00  strb     w11, [x8, #0xc]                             
0x042b04  str      d0, [x8]                                    
0x042b08  strb     wzr, [x8, #0xd]                             
0x042b0c  adrp     x0, #0xcb8000                               
0x042b10  add      x0, x0, #0x408                               ; G_0xcb8408
0x042b14  mov      w2, #0x2b                                   
0x042b18  mov      x1, xzr                                     
0x042b1c  bl       #0x55dc0                                    
0x042b20  tbz      w0, #0, #0x42b3c                            
0x042b24  adrp     x0, #0x740000                               
0x042b28  add      x2, x21, #0x11                               ; G_0xcb8159
0x042b2c  add      x0, x0, #0xd0b                               ; '忽略倒地'
0x042b30  add      x1, sp, #0x10                               
0x042b34  str      xzr, [sp, #0x10]                            
0x042b38  bl       #0x8dd9c                                    
0x042b3c  mov      w0, #1                                      
0x042b40  bl       #0x4b8e4                                    
0x042b44  bl       #0x5ba20                                    
0x042b48  adrp     x8, #0x740000                               
0x042b4c  ldr      d0, [x8, #0x9b8]                            
0x042b50  add      x0, sp, #0x10                               
0x042b54  mov      w1, #1                                      
0x042b58  str      d0, [sp, #0x10]                             
0x042b5c  bl       #0x55d94                                    
0x042b60  adrp     x8, #0xcb8000                               
0x042b64  add      x8, x8, #0x440                               ; G_0xcb8440
0x042b68  ldarb    w8, [x8]                                    
0x042b6c  tbz      w8, #0, #0x43c20                            
0x042b70  adrp     x8, #0xcb8000                               
0x042b74  add      x8, x8, #0x420                               ; G_0xcb8420
0x042b78  ldrb     w9, [x8, #0x1f]                             
0x042b7c  cbz      w9, #0x42c58                                
0x042b80  ldrb     w10, [x8, #0x10]                            
0x042b84  ldrb     w15, [x8, #0x17]                            
0x042b88  adrp     x9, #0x740000                               
0x042b8c  ldrb     w12, [x8, #0x14]                            
0x042b90  eor      w10, w10, #0xfffffffb                       
0x042b94  mov      w16, #0x2b                                  
0x042b98  ldr      q0, [x9, #0x8b0]                            
0x042b9c  ldrb     w9, [x8, #0x1c]                             
0x042ba0  strb     w10, [x8, #0x10]                            
0x042ba4  ldrb     w10, [x8, #0x13]                            
0x042ba8  ldrb     w14, [x8, #0x15]                            
0x042bac  eor      w15, w15, w16                               
0x042bb0  ldrb     w16, [x8, #0x1d]                            
0x042bb4  mov      w13, #0xeb                                  
0x042bb8  ldrb     w11, [x8, #0x11]                            
0x042bbc  eor      w12, w12, w13                               
0x042bc0  eor      w9, w9, w13                                 
0x042bc4  mov      w13, #0x3b                                  
0x042bc8  eor      w10, w10, #0x11111111                       
0x042bcc  eor      w14, w14, w13                               
0x042bd0  eor      w13, w16, w13                               
0x042bd4  ldrb     w16, [x8, #0x12]                            
0x042bd8  strb     w10, [x8, #0x13]                            
0x042bdc  ldrb     w10, [x8, #0x16]                            
0x042be0  eor      w11, w11, #0xffffffc1                       
0x042be4  strb     w11, [x8, #0x11]                            
0x042be8  eor      w11, w16, #0xfffffff1                       
0x042bec  eor      w10, w10, #0xffffffef                       
0x042bf0  strb     w11, [x8, #0x12]                            
0x042bf4  ldrb     w11, [x8, #0x18]                            
0x042bf8  strb     w10, [x8, #0x16]                            
0x042bfc  ldrb     w10, [x8, #0x19]                            
0x042c00  strb     w12, [x8, #0x14]                            
0x042c04  eor      w11, w11, #0xfffffffb                       
0x042c08  ldr      q1, [x8]                                    
0x042c0c  eor      w10, w10, #0xffffffc1                       
0x042c10  ldrb     w12, [x8, #0x1a]                            
0x042c14  strb     w11, [x8, #0x18]                            
0x042c18  ldrb     w11, [x8, #0x1b]                            
0x042c1c  strb     w10, [x8, #0x19]                            
0x042c20  ldrb     w10, [x8, #0x1e]                            
0x042c24  eor      w12, w12, #0xfffffff1                       
0x042c28  eor      w11, w11, #0x11111111                       
0x042c2c  eor      v0.16b, v1.16b, v0.16b                      
0x042c30  eor      w10, w10, #0xffffffef                       
0x042c34  strb     w14, [x8, #0x15]                            
0x042c38  strb     w15, [x8, #0x17]                            
0x042c3c  strb     w12, [x8, #0x1a]                            
0x042c40  strb     w11, [x8, #0x1b]                            
0x042c44  strb     w9, [x8, #0x1c]                             
0x042c48  strb     w13, [x8, #0x1d]                            
0x042c4c  strb     w10, [x8, #0x1e]                            
0x042c50  str      q0, [x8]                                    
0x042c54  strb     wzr, [x8, #0x1f]                            
0x042c58  adrp     x0, #0xcb8000                               
0x042c5c  add      x0, x0, #0x420                               ; G_0xcb8420
0x042c60  mov      x1, xzr                                     
0x042c64  mov      w2, wzr                                     
0x042c68  bl       #0x55dc0                                    
0x042c6c  tbz      w0, #0, #0x43bac                            
0x042c70  adrp     x8, #0x740000                               
0x042c74  ldr      d0, [x8, #0x9c8]                            
0x042c78  adrp     x0, #0x740000                               
0x042c7c  mov      w3, #8                                      
0x042c80  add      x0, x0, #0xd18                               ; '##左侧菜单标题'
0x042c84  add      x1, sp, #8                                  
0x042c88  mov      w2, #1                                      
0x042c8c  movk     w3, #0x80, lsl #16                          
0x042c90  str      d0, [sp, #8]                                
0x042c94  bl       #0x5d29c                                    
0x042c98  adrp     x8, #0x740000                               
0x042c9c  ldr      d8, [x8, #0x9d0]                            
0x042ca0  adrp     x0, #0x740000                               
0x042ca4  add      x0, x0, #0xd2f                               ; '绘制'
0x042ca8  add      x1, sp, #8                                  
0x042cac  str      d8, [sp, #8]                                
0x042cb0  bl       #0x8dd20                                    
0x042cb4  tbz      w0, #0, #0x42cd8                            
0x042cb8  adrp     x8, #0xcb8000                               
0x042cbc  adrp     x9, #0xcb8000                               
0x042cc0  adrp     x10, #0xcb8000                              
0x042cc4  adrp     x11, #0xcb8000                              
0x042cc8  strb     wzr, [x8, #0x3d8]                           
0x042ccc  strb     wzr, [x9, #0x3d9]                           
0x042cd0  strb     wzr, [x10, #0x3da]                          
0x042cd4  strb     wzr, [x11, #0x3db]                          
0x042cd8  adrp     x0, #0x740000                               
0x042cdc  add      x0, x0, #0xdc7                               ; '追踪'
0x042ce0  add      x1, sp, #8                                  
0x042ce4  str      d8, [sp, #8]                                
0x042ce8  bl       #0x8dd20                                    
0x042cec  tbz      w0, #0, #0x42d14                            
0x042cf0  adrp     x8, #0xcb8000                               
0x042cf4  mov      w9, #1                                      
0x042cf8  adrp     x10, #0xcb8000                              
0x042cfc  adrp     x11, #0xcb8000                              
0x042d00  adrp     x12, #0xcb8000                              
0x042d04  strb     w9, [x8, #0x3d8]                            
0x042d08  strb     w9, [x10, #0x3d9]                           
0x042d0c  strb     wzr, [x11, #0x3da]                          
0x042d10  strb     wzr, [x12, #0x3db]                          
0x042d14  adrp     x0, #0x740000                               
0x042d18  add      x0, x0, #0xdfe                               ; '内存'
0x042d1c  add      x1, sp, #8                                  
0x042d20  str      d8, [sp, #8]                                
0x042d24  bl       #0x8dd20                                    
0x042d28  tbz      w0, #0, #0x42d50                            
0x042d2c  adrp     x8, #0xcb8000                               
0x042d30  mov      w9, #1                                      
0x042d34  adrp     x10, #0xcb8000                              
0x042d38  adrp     x11, #0xcb8000                              
0x042d3c  adrp     x12, #0xcb8000                              
0x042d40  strb     w9, [x8, #0x3d8]                            
0x042d44  strb     wzr, [x10, #0x3d9]                          
0x042d48  strb     w9, [x11, #0x3da]                           
0x042d4c  strb     wzr, [x12, #0x3db]                          
0x042d50  adrp     x0, #0x740000                               
0x042d54  add      x0, x0, #0xe25                               ; '设置'
0x042d58  add      x1, sp, #8                                  
0x042d5c  str      d8, [sp, #8]                                
0x042d60  bl       #0x8dd20                                    
0x042d64  tbz      w0, #0, #0x42d8c                            
0x042d68  adrp     x8, #0xcb8000                               
0x042d6c  mov      w9, #1                                      
0x042d70  adrp     x10, #0xcb8000                              
0x042d74  adrp     x11, #0xcb8000                              
0x042d78  adrp     x12, #0xcb8000                              
0x042d7c  strb     w9, [x8, #0x3d8]                            
0x042d80  strb     wzr, [x10, #0x3d9]                          
0x042d84  strb     wzr, [x11, #0x3da]                          
0x042d88  strb     w9, [x12, #0x3db]                           
0x042d8c  bl       #0x5d380                                    
0x042d90  fmov     s1, #-1.00000000                            
0x042d94  fmov     s0, wzr                                     
0x042d98  bl       #0x612dc                                    
0x042d9c  adrp     x8, #0xcb8000                               
0x042da0  ldrb     w8, [x8, #0x3d8]                            
0x042da4  tbnz     w8, #0, #0x42f58                            
0x042da8  adrp     x0, #0x740000                               
0x042dac  movi     d9, #0000000000000000                       
0x042db0  add      x0, x0, #0xd2d                               ; '##绘制'
0x042db4  add      x1, sp, #8                                  
0x042db8  mov      w2, #1                                      
0x042dbc  mov      w3, #0x800000                               
0x042dc0  str      d9, [sp, #8]                                
0x042dc4  bl       #0x5d29c                                    
0x042dc8  adrp     x0, #0x740000                               
0x042dcc  add      x0, x0, #0xd36                               ; '绘制人数'
0x042dd0  mov      x1, x21                                     
0x042dd4  bl       #0x8f4f8                                    
0x042dd8  fmov     s8, #-1.00000000                            
0x042ddc  fmov     s0, wzr                                     
0x042de0  mov      v1.16b, v8.16b                              
0x042de4  bl       #0x612dc                                    
0x042de8  adrp     x0, #0x740000                               
0x042dec  add      x1, x21, #1                                  ; G_0xcb8149
0x042df0  add      x0, x0, #0xd43                               ; '绘制射线'
0x042df4  bl       #0x8f4f8                                    
0x042df8  fmov     s0, wzr                                     
0x042dfc  mov      v1.16b, v8.16b                              
0x042e00  bl       #0x612dc                                    
0x042e04  adrp     x0, #0x740000                               
0x042e08  add      x1, x21, #2                                  ; G_0xcb814a
0x042e0c  add      x0, x0, #0xd50                               ; '绘制骨骼'
0x042e10  bl       #0x8f4f8                                    
0x042e14  adrp     x0, #0x740000                               
0x042e18  add      x1, x21, #3                                  ; G_0xcb814b
0x042e1c  add      x0, x0, #0xd5d                               ; '绘制血量'
0x042e20  bl       #0x8f4f8                                    
0x042e24  fmov     s0, wzr                                     
0x042e28  mov      v1.16b, v8.16b                              
0x042e2c  bl       #0x612dc                                    
0x042e30  adrp     x0, #0x740000                               
0x042e34  add      x1, x21, #5                                  ; G_0xcb814d
0x042e38  add      x0, x0, #0xd6a                               ; '绘制距离'
0x042e3c  bl       #0x8f4f8                                    
0x042e40  fmov     s0, wzr                                     
0x042e44  mov      v1.16b, v8.16b                              
0x042e48  bl       #0x612dc                                    
0x042e4c  adrp     x0, #0x740000                               
0x042e50  add      x1, x21, #4                                  ; G_0xcb814c
0x042e54  add      x0, x0, #0xd77                               ; '绘制信息'
0x042e58  bl       #0x8f4f8                                    
0x042e5c  adrp     x0, #0x740000                               
0x042e60  add      x1, x21, #6                                  ; G_0xcb814e
0x042e64  add      x0, x0, #0xd84                               ; '路飞提醒'
0x042e68  bl       #0x8f4f8                                    
0x042e6c  fmov     s0, wzr                                     
0x042e70  mov      v1.16b, v8.16b                              
0x042e74  bl       #0x612dc                                    
0x042e78  adrp     x0, #0x740000                               
0x042e7c  add      x1, x21, #7                                  ; G_0xcb814f
0x042e80  add      x0, x0, #0xd91                               ; '绘制盒子'
0x042e84  bl       #0x8f4f8                                    
0x042e88  fmov     s0, wzr                                     
0x042e8c  mov      v1.16b, v8.16b                              
0x042e90  bl       #0x612dc                                    
0x042e94  adrp     x0, #0x740000                               
0x042e98  add      x1, x21, #8                                  ; G_0xcb8150
0x042e9c  add      x0, x0, #0xd9e                               ; '隐藏人机'
0x042ea0  bl       #0x8f4f8                                    
0x042ea4  adrp     x0, #0x740000                               
0x042ea8  add      x0, x0, #0xdab                               ; '保存配置'
0x042eac  add      x1, sp, #8                                  
0x042eb0  str      d9, [sp, #8]                                
0x042eb4  bl       #0x8dd20                                    
0x042eb8  tbz      w0, #0, #0x42ef8                            
0x042ebc  adrp     x0, #0x740000                               
0x042ec0  add      x0, x0, #0xbe4                               ; '/data/data/com.tencent.igce/configurations.h'
0x042ec4  mov      w1, #0x41                                   
0x042ec8  mov      w2, #0x3f                                   
0x042ecc  bl       #0x3a230                                     ; open
0x042ed0  adrp     x1, #0xcb8000                               
0x042ed4  add      x1, x1, #0x148                               ; G_0xcb8148
0x042ed8  mov      w2, #0x30                                   
0x042edc  mov      w22, w0                                     
0x042ee0  bl       #0x3a1a0                                     ; write
0x042ee4  mov      w0, w22                                     
0x042ee8  bl       #0x3a460                                     ; close
0x042eec  adrp     x0, #0x740000                               
0x042ef0  add      x0, x0, #0xbda                               ; 'chmod 777 /data/data/com.tencent.igce/configurations.h'
0x042ef4  bl       #0x3b6f0                                     ; system
0x042ef8  fmov     s1, #-1.00000000                            
0x042efc  fmov     s0, wzr                                     
0x042f00  bl       #0x612dc                                    
0x042f04  adrp     x0, #0x740000                               
0x042f08  add      x0, x0, #0xdb8                               ; '加载配置'
0x042f0c  add      x1, sp, #8                                  
0x042f10  str      xzr, [sp, #8]                               
0x042f14  bl       #0x8dd20                                    
0x042f18  tbz      w0, #0, #0x42f54                            
0x042f1c  adrp     x0, #0x740000                               
0x042f20  add      x0, x0, #0xbe4                               ; '/data/data/com.tencent.igce/configurations.h'
0x042f24  mov      w1, #2                                      
0x042f28  mov      w2, #0x3f                                   
0x042f2c  bl       #0x3a230                                     ; open
0x042f30  mov      w22, w0                                     
0x042f34  cbz      w0, #0x42f54                                
0x042f38  adrp     x1, #0xcb8000                               
0x042f3c  add      x1, x1, #0x148                               ; G_0xcb8148
0x042f40  mov      w2, #0x30                                   
0x042f44  mov      w0, w22                                     
0x042f48  bl       #0x3ba40                                     ; read
0x042f4c  mov      w0, w22                                     
0x042f50  bl       #0x3a460                                     ; close
0x042f54  bl       #0x5d380                                    
0x042f58  adrp     x8, #0xcb8000                               
0x042f5c  ldrb     w8, [x8, #0x3d9]                            
0x042f60  cmp      w8, #1                                      
0x042f64  b.ne     #0x43590                                    
0x042f68  adrp     x0, #0x740000                               
0x042f6c  add      x0, x0, #0xdc5                               ; '##追踪'
0x042f70  add      x1, sp, #8                                  
0x042f74  mov      w2, #1                                      
0x042f78  mov      w3, #0x800000                               
0x042f7c  str      xzr, [sp, #8]                               
0x042f80  bl       #0x5d29c                                    
0x042f84  adrp     x8, #0xcb8000                               
0x042f88  add      x8, x8, #0x458                               ; G_0xcb8458
0x042f8c  ldarb    w8, [x8]                                    
0x042f90  tbz      w8, #0, #0x43cf4                            
0x042f94  adrp     x8, #0xcb8000                               
0x042f98  add      x8, x8, #0x448                               ; G_0xcb8448
0x042f9c  ldrb     w9, [x8, #0xd]                              
0x042fa0  cbz      w9, #0x43008                                
0x042fa4  ldrb     w10, [x8, #8]                               
0x042fa8  adrp     x9, #0x740000                               
0x042fac  ldrb     w13, [x8, #0xa]                             
0x042fb0  mov      w11, #0x7b                                  
0x042fb4  ldr      d0, [x9, #0x9e0]                            
0x042fb8  ldrb     w9, [x8, #0xb]                              
0x042fbc  ldrb     w12, [x8, #9]                               
0x042fc0  eor      w10, w10, w11                               
0x042fc4  ldrb     w11, [x8, #0xc]                             
0x042fc8  ldr      d1, [x8]                                    
0x042fcc  mov      w14, #0x39                                  
0x042fd0  eor      w13, w13, w14                               
0x042fd4  mov      w14, #0x73                                  
0x042fd8  eor      w9, w9, w14                                 
0x042fdc  mov      w14, #0xb5                                  
0x042fe0  eor      w11, w11, w14                               
0x042fe4  strb     w10, [x8, #8]                               
0x042fe8  eor      w10, w12, #0x1f                             
0x042fec  eor      v0.8b, v1.8b, v0.8b                         
0x042ff0  strb     w10, [x8, #9]                               
0x042ff4  strb     w13, [x8, #0xa]                             
0x042ff8  strb     w9, [x8, #0xb]                              
0x042ffc  strb     w11, [x8, #0xc]                             
0x043000  str      d0, [x8]                                    
0x043004  strb     wzr, [x8, #0xd]                             
0x043008  adrp     x0, #0xcb8000                               
0x04300c  add      x1, x21, #9                                  ; G_0xcb8151
0x043010  add      x0, x0, #0x448                               ; G_0xcb8448
0x043014  bl       #0x8f4f8                                    
0x043018  fmov     s1, #-1.00000000                            
0x04301c  fmov     s0, wzr                                     
0x043020  bl       #0x612dc                                    
0x043024  adrp     x8, #0xcb8000                               
0x043028  add      x8, x8, #0x470                               ; G_0xcb8470
0x04302c  ldarb    w8, [x8]                                    
0x043030  tbz      w8, #0, #0x43d50                            
0x043034  adrp     x8, #0xcb8000                               
0x043038  add      x8, x8, #0x460                               ; G_0xcb8460
0x04303c  ldrb     w9, [x8, #0xd]                              
0x043040  cbz      w9, #0x430a4                                
0x043044  ldrb     w11, [x8, #9]                               
0x043048  mov      w12, #0xc5                                  
0x04304c  ldrb     w13, [x8, #0xb]                             
0x043050  ldrb     w10, [x8, #8]                               
0x043054  eor      w11, w11, w12                               
0x043058  ldrb     w12, [x8, #0xc]                             
0x04305c  adrp     x9, #0x740000                               
0x043060  ldr      d0, [x9, #0x9f0]                            
0x043064  mov      w9, #0x29                                   
0x043068  eor      w9, w13, w9                                 
0x04306c  mov      w13, #0xe5                                  
0x043070  eor      w10, w10, w13                               
0x043074  eor      w12, w12, w13                               
0x043078  ldrb     w13, [x8, #0xa]                             
0x04307c  ldr      d1, [x8]                                    
0x043080  strb     w10, [x8, #8]                               
0x043084  strb     w11, [x8, #9]                               
0x043088  eor      w10, w13, #0xffffffe7                       
0x04308c  eor      v0.8b, v1.8b, v0.8b                         
0x043090  strb     w10, [x8, #0xa]                             
0x043094  strb     w9, [x8, #0xb]                              
0x043098  strb     w12, [x8, #0xc]                             
0x04309c  str      d0, [x8]                                    
0x0430a0  strb     wzr, [x8, #0xd]                             
0x0430a4  adrp     x0, #0xcb8000                               
0x0430a8  add      x1, x21, #0xa                                ; G_0xcb8152
0x0430ac  add      x0, x0, #0x460                               ; G_0xcb8460
0x0430b0  bl       #0x8f4f8                                    
0x0430b4  fmov     s1, #-1.00000000                            
0x0430b8  fmov     s0, wzr                                     
0x0430bc  bl       #0x612dc                                    
0x0430c0  adrp     x8, #0xcb8000                               
0x0430c4  add      x8, x8, #0x488                               ; G_0xcb8488
0x0430c8  ldarb    w8, [x8]                                    
0x0430cc  tbz      w8, #0, #0x43dac                            
0x0430d0  adrp     x8, #0xcb8000                               
0x0430d4  add      x8, x8, #0x478                               ; G_0xcb8478
0x0430d8  ldrb     w9, [x8, #0xd]                              
0x0430dc  cbz      w9, #0x43140                                
0x0430e0  ldrb     w10, [x8, #8]                               
0x0430e4  adrp     x9, #0x740000                               
0x0430e8  ldrb     w12, [x8, #0xa]                             
0x0430ec  ldr      d0, [x9, #0xa00]                            
0x0430f0  ldrb     w9, [x8, #0xc]                              
0x0430f4  mov      w11, #0xc9                                  
0x0430f8  eor      w10, w10, w11                               
0x0430fc  mov      w11, #0x89                                  
0x043100  eor      w11, w12, w11                               
0x043104  mov      w12, #0x8b                                  
0x043108  eor      w9, w9, w12                                 
0x04310c  ldrb     w12, [x8, #9]                               
0x043110  ldr      d1, [x8]                                    
0x043114  strb     w10, [x8, #8]                               
0x043118  ldrb     w10, [x8, #0xb]                             
0x04311c  eor      w12, w12, #0xffffffe3                       
0x043120  eor      v0.8b, v1.8b, v0.8b                         
0x043124  strb     w12, [x8, #9]                               
0x043128  eor      w10, w10, #0xffffff83                       
0x04312c  strb     w11, [x8, #0xa]                             
0x043130  strb     w10, [x8, #0xb]                             
0x043134  strb     w9, [x8, #0xc]                              
0x043138  str      d0, [x8]                                    
0x04313c  strb     wzr, [x8, #0xd]                             
0x043140  adrp     x0, #0xcb8000                               
0x043144  add      x1, x21, #0xb                                ; G_0xcb8153
0x043148  add      x0, x0, #0x478                               ; G_0xcb8478
0x04314c  bl       #0x8f4f8                                    
0x043150  adrp     x0, #0x740000                               
0x043154  add      x0, x0, #0xdce                               ; '函数设置'
0x043158  mov      w1, wzr                                     
0x04315c  bl       #0xa3938                                    
0x043160  tbz      w0, #0, #0x431c0                            
0x043164  add      x22, x21, #0xc                               ; G_0xcb8154
0x043168  adrp     x0, #0xa60000                               
0x04316c  add      x0, x0, #0x7a9                               ; 'Shoot'
0x043170  mov      w2, #1                                      
0x043174  mov      x1, x22                                     
0x043178  bl       #0x8fe7c                                    
0x04317c  fmov     s8, #-1.00000000                            
0x043180  fmov     s0, wzr                                     
0x043184  mov      v1.16b, v8.16b                              
0x043188  bl       #0x612dc                                    
0x04318c  adrp     x0, #0x740000                               
0x043190  add      x0, x0, #0xddb                               ; 'Updata'
0x043194  mov      w2, #2                                      
0x043198  mov      x1, x22                                     
0x04319c  bl       #0x8fe7c                                    
0x0431a0  fmov     s0, wzr                                     
0x0431a4  mov      v1.16b, v8.16b                              
0x0431a8  bl       #0x612dc                                    
0x0431ac  adrp     x0, #0x9bd000                               
0x0431b0  add      x0, x0, #0xd15                               ; 'LaunchBP'
0x0431b4  mov      w2, #3                                      
0x0431b8  mov      x1, x22                                     
0x0431bc  bl       #0x8fe7c                                    
0x0431c0  adrp     x0, #0x740000                               
0x0431c4  add      x0, x0, #0xde2                               ; '目标设置'
0x0431c8  mov      w1, wzr                                     
0x0431cc  bl       #0xa3938                                    
0x0431d0  tbz      w0, #0, #0x433ac                            
0x0431d4  adrp     x8, #0xcb8000                               
0x0431d8  add      x8, x8, #0x4a0                               ; G_0xcb84a0
0x0431dc  ldarb    w8, [x8]                                    
0x0431e0  tbz      w8, #0, #0x44030                            
0x0431e4  adrp     x8, #0xcb8000                               
0x0431e8  add      x8, x8, #0x490                               ; G_0xcb8490
0x0431ec  ldrb     w9, [x8, #0xd]                              
0x0431f0  cbz      w9, #0x43258                                
0x0431f4  ldrb     w11, [x8, #9]                               
0x0431f8  adrp     x9, #0x740000                               
0x0431fc  ldrb     w13, [x8, #0xa]                             
0x043200  mov      w12, #0xa9                                  
0x043204  ldr      d0, [x9, #0xa10]                            
0x043208  ldrb     w9, [x8, #0xb]                              
0x04320c  ldrb     w10, [x8, #8]                               
0x043210  eor      w11, w11, w12                               
0x043214  ldrb     w12, [x8, #0xc]                             
0x043218  ldr      d1, [x8]                                    
0x04321c  mov      w14, #0x45                                  
0x043220  eor      w13, w13, w14                               
0x043224  mov      w14, #0x3d                                  
0x043228  eor      w9, w9, w14                                 
0x04322c  mov      w14, #0x8d                                  
0x043230  eor      w12, w12, w14                               
0x043234  eor      w10, w10, #0x99999999                       
0x043238  eor      v0.8b, v1.8b, v0.8b                         
0x04323c  strb     w10, [x8, #8]                               
0x043240  strb     w11, [x8, #9]                               
0x043244  strb     w13, [x8, #0xa]                             
0x043248  strb     w9, [x8, #0xb]                              
0x04324c  strb     w12, [x8, #0xc]                             
0x043250  str      d0, [x8]                                    
0x043254  strb     wzr, [x8, #0xd]                             
0x043258  adrp     x0, #0xcb8000                               
0x04325c  add      x1, x21, #0x10                               ; G_0xcb8158
0x043260  add      x0, x0, #0x490                               ; G_0xcb8490
0x043264  bl       #0x8f4f8                                    
0x043268  fmov     s1, #-1.00000000                            
0x04326c  fmov     s0, wzr                                     
0x043270  bl       #0x612dc                                    
0x043274  adrp     x8, #0xcb8000                               
0x043278  add      x8, x8, #0x4b8                               ; G_0xcb84b8
0x04327c  ldarb    w8, [x8]                                    
0x043280  tbz      w8, #0, #0x4408c                            
0x043284  adrp     x8, #0xcb8000                               
0x043288  add      x8, x8, #0x4a8                               ; G_0xcb84a8
0x04328c  ldrb     w9, [x8, #0xd]                              
0x043290  cbz      w9, #0x432f8                                
0x043294  ldrb     w10, [x8, #8]                               
0x043298  adrp     x9, #0x740000                               
0x04329c  mov      w11, #0x37                                  
0x0432a0  ldrb     w12, [x8, #9]                               
0x0432a4  ldr      d0, [x9, #0xa20]                            
0x0432a8  ldrb     w9, [x8, #0xa]                              
0x0432ac  eor      w10, w10, w11                               
0x0432b0  ldrb     w11, [x8, #0xc]                             
0x0432b4  strb     w10, [x8, #8]                               
0x0432b8  ldrb     w10, [x8, #0xb]                             
0x0432bc  ldr      d1, [x8]                                    
0x0432c0  mov      w13, #0x5b                                  
0x0432c4  eor      w12, w12, w13                               
0x0432c8  mov      w13, #0xa7                                  
0x0432cc  eor      w9, w9, w13                                 
0x0432d0  mov      w13, #0xb7                                  
0x0432d4  eor      w11, w11, w13                               
0x0432d8  strb     w9, [x8, #0xa]                              
0x0432dc  eor      w9, w10, #0x55555555                        
0x0432e0  eor      v0.8b, v1.8b, v0.8b                         
0x0432e4  strb     w12, [x8, #9]                               
0x0432e8  strb     w9, [x8, #0xb]                              
0x0432ec  strb     w11, [x8, #0xc]                             
0x0432f0  str      d0, [x8]                                    
0x0432f4  strb     wzr, [x8, #0xd]                             
0x0432f8  adrp     x0, #0xcb8000                               
0x0432fc  add      x1, x21, #0x11                               ; G_0xcb8159
0x043300  add      x0, x0, #0x4a8                               ; G_0xcb84a8
0x043304  bl       #0x8f4f8                                    
0x043308  fmov     s1, #-1.00000000                            
0x04330c  fmov     s0, wzr                                     
0x043310  bl       #0x612dc                                    
0x043314  adrp     x8, #0xcb8000                               
0x043318  add      x8, x8, #0x4d0                               ; G_0xcb84d0
0x04331c  ldarb    w8, [x8]                                    
0x043320  tbz      w8, #0, #0x440e8                            
0x043324  adrp     x8, #0xcb8000                               
0x043328  add      x8, x8, #0x4c0                               ; G_0xcb84c0
0x04332c  ldrb     w9, [x8, #0xd]                              
0x043330  cbz      w9, #0x4339c                                
0x043334  ldrb     w10, [x8, #8]                               
0x043338  ldrb     w12, [x8, #9]                               
0x04333c  mov      w11, #0x1b                                  
0x043340  ldrb     w14, [x8, #0xa]                             
0x043344  adrp     x9, #0x740000                               
0x043348  mov      w13, #0xa5                                  
0x04334c  eor      w10, w10, w11                               
0x043350  ldrb     w11, [x8, #0xb]                             
0x043354  ldr      d0, [x9, #0xa30]                            
0x043358  eor      w12, w12, w13                               
0x04335c  ldrb     w13, [x8, #0xc]                             
0x043360  ldr      d1, [x8]                                    
0x043364  mov      w9, #0xe9                                   
0x043368  eor      w9, w14, w9                                 
0x04336c  mov      w14, #0x4f                                  
0x043370  eor      w11, w11, w14                               
0x043374  mov      w14, #0x13                                  
0x043378  eor      w13, w13, w14                               
0x04337c  eor      v0.8b, v1.8b, v0.8b                         
0x043380  strb     w10, [x8, #8]                               
0x043384  strb     w12, [x8, #9]                               
0x043388  strb     w9, [x8, #0xa]                              
0x04338c  strb     w11, [x8, #0xb]                             
0x043390  strb     w13, [x8, #0xc]                             
0x043394  str      d0, [x8]                                    
0x043398  strb     wzr, [x8, #0xd]                             
0x04339c  adrp     x0, #0xcb8000                               
0x0433a0  add      x1, x21, #0x12                               ; G_0xcb815a
0x0433a4  add      x0, x0, #0x4c0                               ; G_0xcb84c0
0x0433a8  bl       #0x8f4f8                                    
0x0433ac  adrp     x0, #0x740000                               
0x0433b0  add      x0, x0, #0xdef                               ; '功能设置'
0x0433b4  mov      w1, wzr                                     
0x0433b8  bl       #0xa3938                                    
0x0433bc  tbz      w0, #0, #0x4358c                            
0x0433c0  adrp     x8, #0xcb8000                               
0x0433c4  add      x8, x8, #0x4e8                               ; G_0xcb84e8
0x0433c8  ldarb    w8, [x8]                                    
0x0433cc  tbz      w8, #0, #0x44144                            
0x0433d0  adrp     x8, #0xcb8000                               
0x0433d4  add      x8, x8, #0x4d8                               ; G_0xcb84d8
0x0433d8  ldrb     w9, [x8, #0xd]                              
0x0433dc  cbz      w9, #0x43440                                
0x0433e0  ldrb     w10, [x8, #8]                               
0x0433e4  ldrb     w12, [x8, #9]                               
0x0433e8  mov      w11, #0xad                                  
0x0433ec  adrp     x9, #0x740000                               
0x0433f0  eor      w10, w10, w11                               
0x0433f4  mov      w11, #0x2f                                  
0x0433f8  eor      w11, w12, w11                               
0x0433fc  strb     w10, [x8, #8]                               
0x043400  ldrb     w10, [x8, #0xa]                             
0x043404  ldr      d0, [x9, #0xa40]                            
0x043408  ldrb     w9, [x8, #0xb]                              
0x04340c  strb     w11, [x8, #9]                               
0x043410  ldrb     w11, [x8, #0xc]                             
0x043414  ldr      d1, [x8]                                    
0x043418  mov      w12, #0xdb                                  
0x04341c  eor      w10, w10, #1                                
0x043420  eor      w9, w9, w12                                 
0x043424  strb     w10, [x8, #0xa]                             
0x043428  eor      w10, w11, #0x55555555                       
0x04342c  eor      v0.8b, v1.8b, v0.8b                         
0x043430  strb     w9, [x8, #0xb]                              
0x043434  strb     w10, [x8, #0xc]                             
0x043438  str      d0, [x8]                                    
0x04343c  strb     wzr, [x8, #0xd]                             
0x043440  adrp     x0, #0xcb8000                               
0x043444  add      x1, x21, #0x13                               ; G_0xcb815b
0x043448  add      x0, x0, #0x4d8                               ; G_0xcb84d8
0x04344c  bl       #0x8f4f8                                    
0x043450  fmov     s1, #-1.00000000                            
0x043454  fmov     s0, wzr                                     
0x043458  bl       #0x612dc                                    
0x04345c  adrp     x8, #0xcb8000                               
0x043460  add      x8, x8, #0x500                               ; G_0xcb8500
0x043464  ldarb    w8, [x8]                                    
0x043468  tbz      w8, #0, #0x441a0                            
0x04346c  adrp     x8, #0xcb8000                               
0x043470  add      x8, x8, #0x4f0                               ; G_0xcb84f0
0x043474  ldrb     w9, [x8, #0xd]                              
0x043478  cbz      w9, #0x434e0                                
0x04347c  ldrb     w12, [x8, #9]                               
0x043480  adrp     x9, #0x740000                               
0x043484  ldrb     w10, [x8, #8]                               
0x043488  ldrb     w14, [x8, #0xa]                             
0x04348c  mov      w13, #0x3d                                  
0x043490  ldr      d1, [x9, #0xa50]                            
0x043494  ldrb     w9, [x8, #0xb]                              
0x043498  ldr      d0, [x8]                                    
0x04349c  eor      w12, w12, w13                               
0x0434a0  ldrb     w13, [x8, #0xc]                             
0x0434a4  mov      w11, #0xa9                                  
0x0434a8  eor      w10, w10, w11                               
0x0434ac  eor      w11, w14, w11                               
0x0434b0  mov      w14, #0x2f                                  
0x0434b4  eor      w9, w9, w14                                 
0x0434b8  mov      w14, #0xb3                                  
0x0434bc  eor      w13, w13, w14                               
0x0434c0  eor      v0.8b, v0.8b, v1.8b                         
0x0434c4  strb     w10, [x8, #8]                               
0x0434c8  strb     w12, [x8, #9]                               
0x0434cc  strb     w11, [x8, #0xa]                             
0x0434d0  strb     w9, [x8, #0xb]                              
0x0434d4  strb     w13, [x8, #0xc]                             
0x0434d8  str      d0, [x8]                                    
0x0434dc  strb     wzr, [x8, #0xd]                             
0x0434e0  adrp     x0, #0xcb8000                               
0x0434e4  add      x1, x21, #0x14                               ; G_0xcb815c
0x0434e8  add      x0, x0, #0x4f0                               ; G_0xcb84f0
0x0434ec  bl       #0x8f4f8                                    
0x0434f0  fmov     s1, #-1.00000000                            
0x0434f4  fmov     s0, wzr                                     
0x0434f8  bl       #0x612dc                                    
0x0434fc  adrp     x8, #0xcb8000                               
0x043500  add      x8, x8, #0x518                               ; G_0xcb8518
0x043504  ldarb    w8, [x8]                                    
0x043508  tbz      w8, #0, #0x441fc                            
0x04350c  adrp     x8, #0xcb8000                               
0x043510  add      x8, x8, #0x508                               ; G_0xcb8508
0x043514  ldrb     w9, [x8, #0xd]                              
0x043518  cbz      w9, #0x4357c                                
0x04351c  ldrb     w11, [x8, #9]                               
0x043520  adrp     x9, #0x740000                               
0x043524  ldrb     w13, [x8, #0xb]                             
0x043528  ldr      d0, [x9, #0xa60]                            
0x04352c  ldrb     w9, [x8, #0xc]                              
0x043530  mov      w12, #0x71                                  
0x043534  eor      w11, w11, w12                               
0x043538  mov      w12, #0xcd                                  
0x04353c  ldrb     w10, [x8, #8]                               
0x043540  eor      w12, w13, w12                               
0x043544  mov      w13, #0x69                                  
0x043548  eor      w9, w9, w13                                 
0x04354c  ldrb     w13, [x8, #0xa]                             
0x043550  ldr      d1, [x8]                                    
0x043554  eor      w10, w10, #0xffffffcf                       
0x043558  strb     w10, [x8, #8]                               
0x04355c  eor      w10, w13, #0xffffff81                       
0x043560  eor      v0.8b, v1.8b, v0.8b                         
0x043564  strb     w11, [x8, #9]                               
0x043568  strb     w10, [x8, #0xa]                             
0x04356c  strb     w12, [x8, #0xb]                             
0x043570  strb     w9, [x8, #0xc]                              
0x043574  str      d0, [x8]                                    
0x043578  strb     wzr, [x8, #0xd]                             
0x04357c  adrp     x0, #0xcb8000                               
0x043580  add      x1, x21, #0x15                               ; G_0xcb815d
0x043584  add      x0, x0, #0x508                               ; G_0xcb8508
0x043588  bl       #0x8f4f8                                    
0x04358c  bl       #0xa7e20                                    
0x043590  adrp     x8, #0xcb8000                               
0x043594  ldrb     w8, [x8, #0x3da]                            
0x043598  cmp      w8, #1                                      
0x04359c  b.ne     #0x43924                                    
0x0435a0  adrp     x0, #0x740000                               
0x0435a4  add      x0, x0, #0xdfc                               ; '##内存'
0x0435a8  add      x1, sp, #8                                  
0x0435ac  mov      w2, #1                                      
0x0435b0  mov      w3, #0x800000                               
0x0435b4  str      xzr, [sp, #8]                               
0x0435b8  bl       #0x5d29c                                    
0x0435bc  adrp     x8, #0xcb8000                               
0x0435c0  add      x8, x8, #0x530                               ; G_0xcb8530
0x0435c4  ldarb    w8, [x8]                                    
0x0435c8  tbz      w8, #0, #0x43e08                            
0x0435cc  adrp     x8, #0xcb8000                               
0x0435d0  add      x8, x8, #0x520                               ; G_0xcb8520
0x0435d4  ldrb     w9, [x8, #0xd]                              
0x0435d8  cbz      w9, #0x43644                                
0x0435dc  ldrb     w10, [x8, #8]                               
0x0435e0  ldrb     w12, [x8, #9]                               
0x0435e4  mov      w11, #0x35                                  
0x0435e8  ldrb     w14, [x8, #0xa]                             
0x0435ec  adrp     x9, #0x740000                               
0x0435f0  mov      w13, #0x29                                  
0x0435f4  eor      w10, w10, w11                               
0x0435f8  ldrb     w11, [x8, #0xb]                             
0x0435fc  ldr      d0, [x9, #0xa70]                            
0x043600  eor      w12, w12, w13                               
0x043604  ldrb     w13, [x8, #0xc]                             
0x043608  ldr      d1, [x8]                                    
0x04360c  mov      w9, #0x27                                   
0x043610  eor      w9, w14, w9                                 
0x043614  mov      w14, #0x41                                  
0x043618  eor      w11, w11, w14                               
0x04361c  mov      w14, #0x2d                                  
0x043620  eor      w13, w13, w14                               
0x043624  eor      v0.8b, v1.8b, v0.8b                         
0x043628  strb     w10, [x8, #8]                               
0x04362c  strb     w12, [x8, #9]                               
0x043630  strb     w9, [x8, #0xa]                              
0x043634  strb     w11, [x8, #0xb]                             
0x043638  strb     w13, [x8, #0xc]                             
0x04363c  str      d0, [x8]                                    
0x043640  strb     wzr, [x8, #0xd]                             
0x043644  adrp     x0, #0xcb8000                               
0x043648  add      x1, x21, #0x16                               ; G_0xcb815e
0x04364c  add      x0, x0, #0x520                               ; G_0xcb8520
0x043650  bl       #0x8f4f8                                    
0x043654  fmov     s1, #-1.00000000                            
0x043658  fmov     s0, wzr                                     
0x04365c  bl       #0x612dc                                    
0x043660  adrp     x8, #0xcb8000                               
0x043664  add      x8, x8, #0x548                               ; G_0xcb8548
0x043668  ldarb    w8, [x8]                                    
0x04366c  tbz      w8, #0, #0x43e64                            
0x043670  adrp     x8, #0xcb8000                               
0x043674  add      x8, x8, #0x538                               ; G_0xcb8538
0x043678  ldrb     w9, [x8, #0xd]                              
0x04367c  cbz      w9, #0x436e4                                
0x043680  ldrb     w10, [x8, #8]                               
0x043684  adrp     x9, #0x740000                               
0x043688  mov      w11, #0x43                                  
0x04368c  ldrb     w12, [x8, #9]                               
0x043690  ldr      d0, [x9, #0xa80]                            
0x043694  ldrb     w9, [x8, #0xa]                              
0x043698  eor      w10, w10, w11                               
0x04369c  ldrb     w11, [x8, #0xc]                             
0x0436a0  strb     w10, [x8, #8]                               
0x0436a4  ldrb     w10, [x8, #0xb]                             
0x0436a8  ldr      d1, [x8]                                    
0x0436ac  mov      w13, #0xe5                                  
0x0436b0  eor      w12, w12, w13                               
0x0436b4  mov      w13, #0xaf                                  
0x0436b8  eor      w9, w9, w13                                 
0x0436bc  mov      w13, #0xad                                  
0x0436c0  eor      w11, w11, w13                               
0x0436c4  strb     w9, [x8, #0xa]                              
0x0436c8  eor      w9, w10, #0x33333333                        
0x0436cc  eor      v0.8b, v1.8b, v0.8b                         
0x0436d0  strb     w12, [x8, #9]                               
0x0436d4  strb     w9, [x8, #0xb]                              
0x0436d8  strb     w11, [x8, #0xc]                             
0x0436dc  str      d0, [x8]                                    
0x0436e0  strb     wzr, [x8, #0xd]                             
0x0436e4  adrp     x0, #0xcb8000                               
0x0436e8  add      x1, x21, #0x2c                               ; G_0xcb8174
0x0436ec  add      x0, x0, #0x538                               ; G_0xcb8538
0x0436f0  bl       #0x8f4f8                                    
0x0436f4  fmov     s1, #-1.00000000                            
0x0436f8  fmov     s0, wzr                                     
0x0436fc  bl       #0x612dc                                    
0x043700  adrp     x0, #0x740000                               
0x043704  add      x1, x21, #0x24                               ; G_0xcb816c
0x043708  add      x0, x0, #0xe05                               ; '枪械射速'
0x04370c  bl       #0x8f4f8                                    
0x043710  adrp     x8, #0xcb8000                               
0x043714  add      x8, x8, #0x560                               ; G_0xcb8560
0x043718  ldarb    w8, [x8]                                    
0x04371c  tbz      w8, #0, #0x43ec0                            
0x043720  adrp     x8, #0xcb8000                               
0x043724  add      x8, x8, #0x550                               ; G_0xcb8550
0x043728  ldrb     w9, [x8, #0xd]                              
0x04372c  cbz      w9, #0x4378c                                
0x043730  ldrb     w10, [x8, #8]                               
0x043734  ldrb     w11, [x8, #9]                               
0x043738  adrp     x9, #0x740000                               
0x04373c  ldr      d0, [x9, #0xa90]                            
0x043740  mov      w9, #0x4d                                   
0x043744  eor      w9, w11, w9                                 
0x043748  eor      w10, w10, #0x77777777                       
0x04374c  ldrb     w12, [x8, #0xc]                             
0x043750  strb     w10, [x8, #8]                               
0x043754  ldrb     w10, [x8, #0xa]                             
0x043758  strb     w9, [x8, #9]                                
0x04375c  ldrb     w9, [x8, #0xb]                              
0x043760  ldr      d1, [x8]                                    
0x043764  mov      w11, #0x6f                                  
0x043768  eor      w11, w12, w11                               
0x04376c  eor      w10, w10, #0xffffffbf                       
0x043770  eor      w9, w9, #0xffffffe1                         
0x043774  eor      v0.8b, v1.8b, v0.8b                         
0x043778  strb     w10, [x8, #0xa]                             
0x04377c  strb     w9, [x8, #0xb]                              
0x043780  strb     w11, [x8, #0xc]                             
0x043784  str      d0, [x8]                                    
0x043788  strb     wzr, [x8, #0xd]                             
0x04378c  adrp     x0, #0xcb8000                               
0x043790  add      x0, x0, #0x550                               ; G_0xcb8550
0x043794  mov      w1, wzr                                     
0x043798  bl       #0xa3938                                    
0x04379c  tbz      w0, #0, #0x43920                            
0x0437a0  adrp     x8, #0xcb8000                               
0x0437a4  add      x8, x8, #0x578                               ; G_0xcb8578
0x0437a8  ldarb    w8, [x8]                                    
0x0437ac  tbz      w8, #0, #0x44258                            
0x0437b0  adrp     x8, #0xcb8000                               
0x0437b4  add      x8, x8, #0x568                               ; G_0xcb8568
0x0437b8  ldrb     w9, [x8, #0xd]                              
0x0437bc  cbz      w9, #0x43828                                
0x0437c0  ldrb     w10, [x8, #8]                               
0x0437c4  ldrb     w12, [x8, #9]                               
0x0437c8  mov      w11, #0x4b                                  
0x0437cc  ldrb     w14, [x8, #0xa]                             
0x0437d0  adrp     x9, #0x740000                               
0x0437d4  mov      w13, #0xd9                                  
0x0437d8  eor      w10, w10, w11                               
0x0437dc  ldrb     w11, [x8, #0xb]                             
0x0437e0  ldr      d0, [x9, #0xaa0]                            
0x0437e4  eor      w12, w12, w13                               
0x0437e8  ldrb     w13, [x8, #0xc]                             
0x0437ec  ldr      d1, [x8]                                    
0x0437f0  mov      w9, #0x71                                   
0x0437f4  eor      w9, w14, w9                                 
0x0437f8  mov      w14, #0x61                                  
0x0437fc  eor      w11, w11, w14                               
0x043800  mov      w14, #0x2b                                  
0x043804  eor      w13, w13, w14                               
0x043808  eor      v0.8b, v1.8b, v0.8b                         
0x04380c  strb     w10, [x8, #8]                               
0x043810  strb     w12, [x8, #9]                               
0x043814  strb     w9, [x8, #0xa]                              
0x043818  strb     w11, [x8, #0xb]                             
0x04381c  strb     w13, [x8, #0xc]                             
0x043820  str      d0, [x8]                                    
0x043824  strb     wzr, [x8, #0xd]                             
0x043828  adrp     x8, #0x740000                               
0x04382c  adrp     x9, #0x740000                               
0x043830  ldr      s0, [x8, #0xbbc]                            
0x043834  ldr      s1, [x9, #0xbc0]                            
0x043838  adrp     x0, #0xcb8000                               
0x04383c  adrp     x2, #0x933000                               
0x043840  add      x1, x21, #0x18                               ; G_0xcb8160
0x043844  add      x0, x0, #0x568                               ; G_0xcb8568
0x043848  add      x2, x2, #0xcca                               ; '%.0f'
0x04384c  mov      w3, wzr                                     
0x043850  bl       #0x98a7c                                    
0x043854  adrp     x8, #0xcb8000                               
0x043858  add      x8, x8, #0x590                               ; G_0xcb8590
0x04385c  ldarb    w8, [x8]                                    
0x043860  tbz      w8, #0, #0x442b4                            
0x043864  adrp     x8, #0xcb8000                               
0x043868  add      x8, x8, #0x580                               ; G_0xcb8580
0x04386c  ldrb     w9, [x8, #0xd]                              
0x043870  cbz      w9, #0x438cc                                
0x043874  ldrb     w10, [x8, #9]                               
0x043878  ldrb     w11, [x8, #8]                               
0x04387c  adrp     x9, #0x740000                               
0x043880  ldr      d1, [x9, #0xab0]                            
0x043884  mov      w9, #0x59                                   
0x043888  eor      w9, w10, w9                                 
0x04388c  ldrb     w10, [x8, #0xa]                             
0x043890  eor      w11, w11, #0x33333333                       
0x043894  ldr      d0, [x8]                                    
0x043898  strb     w11, [x8, #8]                               
0x04389c  ldrb     w11, [x8, #0xb]                             
0x0438a0  strb     w9, [x8, #9]                                
0x0438a4  ldrb     w9, [x8, #0xc]                              
0x0438a8  eor      w10, w10, #0xffffff87                       
0x0438ac  strb     w10, [x8, #0xa]                             
0x0438b0  eor      w10, w11, #0xffffffbf                       
0x0438b4  eor      w9, w9, #0x33333333                         
0x0438b8  eor      v0.8b, v0.8b, v1.8b                         
0x0438bc  strb     w10, [x8, #0xb]                             
0x0438c0  strb     w9, [x8, #0xc]                              
0x0438c4  str      d0, [x8]                                    
0x0438c8  strb     wzr, [x8, #0xd]                             
0x0438cc  adrp     x8, #0x740000                               
0x0438d0  ldr      s1, [x8, #0xb8c]                            
0x0438d4  adrp     x0, #0xcb8000                               
0x0438d8  adrp     x2, #0x740000                               
0x0438dc  add      x1, x21, #0x20                               ; G_0xcb8168
0x0438e0  add      x0, x0, #0x580                               ; G_0xcb8580
0x0438e4  add      x2, x2, #0xe12                               ; '%.f'
0x0438e8  fmov     s0, #1.00000000                             
0x0438ec  mov      w3, wzr                                     
0x0438f0  bl       #0x98a7c                                    
0x0438f4  adrp     x8, #0x740000                               
0x0438f8  adrp     x9, #0x740000                               
0x0438fc  ldr      s0, [x8, #0xbc4]                            
0x043900  ldr      s1, [x9, #0xbc8]                            
0x043904  adrp     x0, #0x740000                               
0x043908  adrp     x2, #0x963000                               
0x04390c  add      x1, x21, #0x28                               ; G_0xcb8170
0x043910  add      x0, x0, #0xe16                               ; '射速调节'
0x043914  add      x2, x2, #0x373                               ; '%.3f'
0x043918  mov      w3, #1                                      
0x04391c  bl       #0x98a7c                                    
0x043920  bl       #0xa7e20                                    
0x043924  adrp     x8, #0xcb8000                               
0x043928  ldrb     w8, [x8, #0x3db]                            
0x04392c  cmp      w8, #1                                      
0x043930  b.ne     #0x43bac                                    
0x043934  adrp     x0, #0x740000                               
0x043938  add      x0, x0, #0xe23                               ; '##设置'
0x04393c  add      x1, sp, #8                                  
0x043940  mov      w2, #1                                      
0x043944  mov      w3, #0x800000                               
0x043948  str      xzr, [sp, #8]                               
0x04394c  bl       #0x5d29c                                    
0x043950  adrp     x8, #0xcb8000                               
0x043954  add      x8, x8, #0x5a8                               ; G_0xcb85a8
0x043958  ldarb    w8, [x8]                                    
0x04395c  tbz      w8, #0, #0x43f1c                            
0x043960  adrp     x8, #0xcb8000                               
0x043964  add      x8, x8, #0x598                               ; G_0xcb8598
0x043968  ldrb     w9, [x8, #0xd]                              
0x04396c  cbz      w9, #0x439cc                                
0x043970  ldrb     w10, [x8, #8]                               