"""Measure a new 480 dpi render. Update human fields separately before scoring."""
import json, sys
from pathlib import Path
import numpy as np
from PIL import Image

g = Path(sys.argv[1])
res = json.loads(Path(__file__).with_name('input.json').read_text())
ids = list(res)
def lum(rgb):
 v=rgb.astype(float)/255
 return np.where(v<=.04045,v/12.92,((v+.055)/1.055)**2.4) @ np.array([.2126,.7152,.0722])
for width in [18,30]:
 for ink in ['colour','mono']:
  name=f'480-{width}-dark-{ink}'
  assert [r.split('\t')[0] for r in (g/(name+'.tsv')).read_text().splitlines()]==ids
  if ink=='mono':continue
  ims=[Image.open(f'{g}/{name}-{v}.png').convert('RGB') for v in ['Face','Plate','Mask','Stack']]
  for i,k in enumerate(ids):
   cx=i%13*144+72;cy=i//13*168+84;h=width*3//2
   box=(cx-h,cy-h,cx+h,cy+h)
   f,p,m,s=[np.array(im.crop(box)) for im in ims]
   a=m[:,:,0]/255
   y,x=np.where(a>=.5)
   fw=(x.max()-x.min()+1)/2/h;fh=(y.max()-y.min()+1)/2/h
   bx,by=[(v.min()+v.max()+1-2*h)/(4*h) for v in (x,y)]
   gap=min(x.min(),y.min(),2*h-1-x.max(),2*h-1-y.max())/(2*h)
   y,x=np.indices(a.shape)
   def off(x):return float(((a*x).sum()/a.sum()+.5-h)/(2*h))
   dx,dy=off(x),off(y)
   l,b=lum(f),lum(p)
   cr=(np.maximum(l,b)+.05)/(np.minimum(l,b)+.05)
   med=float(np.median(cr[a>=.85]))
   wt=float(np.mean(a*np.sqrt(1-1/cr)))
   r=dict(center=round(float(np.hypot(.7*bx+.3*dx,.7*by+.3*dy))*100,2),gap=round(float(gap)*100,2),size=round(max(fw,fh)*100,2),ratio=round(fw/fh,2),area=round(a.mean()*100,2),weight=round(wt*100,2),dx=round(dx*100,2),dy=round(dy*100,2),offset=round(np.hypot(dx,dy)*100,2),contrast=round(med,2),low=round(np.mean(cr[a>=.85]<3)*100,1))
   res[k][str(width)]=r
print(json.dumps(res,indent=2))
