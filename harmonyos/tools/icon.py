"""Render Qingying's original layered aperture mark (build-time only; no photo inputs)."""
from pathlib import Path
from math import pi,cos,sin
from PIL import Image, ImageDraw
root=Path(__file__).resolve().parents[1]
out=root/'AppScope/resources/base/media'
s=3072
base=Image.new('RGB',(1024,1024))
for y in range(1024):
    t=y/1023
    ImageDraw.Draw(base).line([(0,y),(1023,y)],(int(28-19*t),int(40-24*t),int(63-38*t)))
logo=Image.new('RGBA',(s,s))
draw=ImageDraw.Draw(logo)
def point(r,angle):
    a=angle*pi/180
    return (1536+3*r*cos(a),1536+3*r*sin(a))
for i,c in enumerate(['#A8EEFF','#72D8FC','#48A1F4','#7274E5','#A694FF','#EDF6FF']):
    a=i*60-96
    p=[point(289,a+j) for j in range(57)]+[point(129,a+1),point(129,a-54)]
    draw.polygon(p,fill=c)
logo=logo.resize(base.size,Image.Resampling.LANCZOS)
base.save(out/'night.png')
logo.save(out/'aperture.png')
logo.resize((432,432),Image.Resampling.LANCZOS).save(root/'entry/src/main/resources/base/media/launch.png')
cover=base.copy()
cover.paste(logo,mask=logo)
cover.resize((216,216),Image.Resampling.LANCZOS).save(root/'docs/display-icon-216.png')
