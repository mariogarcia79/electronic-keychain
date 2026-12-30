import sys, numpy as np, subprocess
from PIL import Image, ImageDraw
# sheet: rows = combinations, columns = instants
combos=[tuple(map(int,c.split(','))) for c in sys.argv[2].split(';')]
times=[float(x) for x in sys.argv[3].split(',')]
s=2; W=128*s; H=64*s
sheet=Image.new('RGB',(len(times)*(W+6)+6+90,len(combos)*(H+6)+26),(30,30,32)); d=ImageDraw.Draw(sheet)
for j,t in enumerate(times): d.text((96+j*(W+6),6),f"{t}s",fill=(200,200,200))
for i,(st,ha,sa) in enumerate(combos):
    subprocess.run(['./eyes_preview','/tmp/ep.bin',str(st),str(ha),str(sa),'24'],check=True)
    raw=np.fromfile('/tmp/ep.bin',dtype=np.uint8).reshape(-1,64,128)
    d.text((6,26+i*(H+6)+H//2),f"e{st} f{ha} t{sa}",fill=(220,220,220))
    for j,t in enumerate(times):
        f=raw[min(int(t*30),len(raw)-1)]
        img=np.zeros((64*s,128*s,3),np.uint8); on=np.repeat(np.repeat(f,s,0),s,1).astype(bool); img[on]=(235,245,255)
        sheet.paste(Image.fromarray(img),(96+j*(W+6),20+i*(H+6)))
sheet.save(sys.argv[1])
