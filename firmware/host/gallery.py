# Gallery of styles and animations (for the README; labels are Spanish). Usage: python3 gallery.py output.png
import sys, subprocess, numpy as np
from PIL import Image, ImageDraw, ImageFont
ACC=(255,92,138); BG=(14,14,17); CARD=(24,24,28); TXT=(243,241,245); MUT=(156,153,163)
def frame(style,happy,sad,t):
    subprocess.run(['./eyes_preview','/tmp/g.bin',str(style),str(happy),str(sad),'24'],check=True)
    raw=np.fromfile('/tmp/g.bin',dtype=np.uint8).reshape(-1,64,128)
    return raw[int(t*30)]
rows=[("Estilo de ojos",[("Clásicos",(0,0,0,4.2)),("Redondos",(1,0,0,4.2)),("Alargados",(2,0,0,4.2)),("Con pupila",(3,0,0,4.2))]),
      ("Cuando están juntos",[("Sonrisa",(0,0,0,12.3)),("Corazones",(0,1,0,12.3)),("Estrellas",(0,2,0,12.3)),("Brillos",(0,3,0,12.3))]),
      ("Cuando están lejos",[("Lágrimas",(0,0,0,22.6)),("Lluvia",(0,0,1,22.6)),("Suspiros",(0,0,2,20.2)),("Nube",(0,0,3,22.6))])]
S=3; TW=128*S; TH=64*S; PAD=24
W=PAD+4*(TW+PAD); H=PAD+len(rows)*(TH+90)+PAD
img=Image.new('RGB',(W,H),BG); d=ImageDraw.Draw(img)
try: f1=ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf',22); f2=ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf',18)
except: f1=f2=ImageFont.load_default()
y=PAD
for title,items in rows:
    d.text((PAD,y),title.upper(),font=f1,fill=MUT); y+=36
    for i,(name,(st,ha,sa,t)) in enumerate(items):
        x=PAD+i*(TW+PAD)
        d.rounded_rectangle((x,y,x+TW,y+TH),radius=18,fill=CARD)
        fr=frame(st,ha,sa,t)
        a=np.zeros((64*S,128*S,3),np.uint8); a[:]=CARD
        on=np.repeat(np.repeat(fr,S,0),S,1).astype(bool); a[on]=ACC
        im=Image.fromarray(a); m=Image.new('L',(TW,TH),0); ImageDraw.Draw(m).rounded_rectangle((0,0,TW,TH),radius=18,fill=255)
        img.paste(im,(x,y),m)
        d.text((x+6,y+TH+8),name,font=f2,fill=TXT)
    y+=TH+54
img.save(sys.argv[1])
