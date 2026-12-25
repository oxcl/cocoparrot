"""Takes out of Vosk's small models what recognising a fixed list of phrases doesn't need: Gr.fst, all but its list of words.

Needs `pip install pynini` and the unpacked models in dl/. Writes slim/en.zip and slim/fa.zip. Put them into the R2 bucket
coco-assistant-speech under a new name (en-2.zip), and that name with its size and SHA-256 into Commands.kt.
"""
import struct,shutil,os,pywrapfst as f
def words(p):
    b=open(p,'rb').read(); o=0
    def i32():
        nonlocal o; v,=struct.unpack_from('<i',b,o); o+=4; return v
    def i64():
        nonlocal o; v,=struct.unpack_from('<q',b,o); o+=8; return v
    def s():
        nonlocal o; n=i32(); v=b[o:o+n]; o+=n; return v.decode()
    assert i32()==2125659606; t=s(); a=s(); i32(); fl=i32(); i64();i64();i64();i64(); print(t,a,'flags',fl)
    out=None
    for bit in(1,2):
        if fl&bit:
            assert i32()==2125658996; s(); i64(); n=i64(); out=[(s(),i64()) for _ in range(n)]
    return out
for n in('en-us-0.15','fa-0.42'):
    s='dl/vosk-model-small-'+n; d='slim/'+n[:2]; shutil.rmtree(d,ignore_errors=True); shutil.copytree(s,d,ignore=shutil.ignore_patterns('test','README','Gr.fst'))
    w=words(s+'/graph/Gr.fst'); print(len(w),w[:3],w[1000])
    open(d+'/graph/words.txt','w').write(''.join(f'{a} {i}\n' for a,i in w))
    e=f.VectorFst(); st=e.add_state(); e.set_start(st); e.set_final(st); e.write(d+'/graph/Gr.fst')
    os.system(f'cd {d} && rm -f ../{n[:2]}.zip && zip -9qr ../{n[:2]}.zip . && ls -la ../{n[:2]}.zip')
