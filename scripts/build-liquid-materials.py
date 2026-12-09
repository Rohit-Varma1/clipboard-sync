from pathlib import Path
from PIL import Image, ImageFilter
import numpy as np, math, struct, json, hashlib, shutil

import sys
r=Path(__file__).resolve().parents[1];assets=r/'app/src/main/assets'
source=Path(sys.argv[1]) if len(sys.argv)>1 else r/'review/optical-liquid-glass-draft.png'
im=Image.open(source).convert('RGB');pix=im.load()
# Reference geometry: shell, three cards, search, close, filter, selected filter, action.
rects=[(180,188,614,1531,70),(214,660,553,337,46),(214,1018,553,297,46),(214,1338,553,337,46),(215,431,548,95,47),(688,231,75,75,37),(320,553,146,73,36),(214,553,94,73,36),(250,902,75,70,34),(653,902,75,70,34)]
# Only lighting survives extraction. All title, count, body, metadata, pin and action glyphs
# are masked before harmonic interpolation of the smooth material field.
masks=[[(224,292,286,108),(215,431,548,95),(681,224,90,90),(214,553,553,73),(214,660,553,337),(214,1018,553,297),(214,1338,553,337)],
 [(238,680,80,54),(247,742,480,88),(250,849,330,36),(244,897,495,81),(700,702,35,45)],
 [(247,1058,480,90),(247,1165,330,37),(244,1219,495,80),(700,1060,35,45)],
 [(238,1355,80,54),(247,1417,480,89),(247,1520,330,40),(244,1576,495,80),(700,1380,35,45)],
 [(244,459,37,38),(305,462,365,35)],[(704,246,43,43)],[(339,569,112,39)],[(239,569,45,38)],[(264,914,48,46)],[(667,914,48,46)]]

def rgb(x,y):
 x=max(0,min(im.width-2,x));y=max(0,min(im.height-2,y));a,b=int(x),int(y);fx,fy=x-a,y-b
 return [round(pix[a,b][k]*(1-fx)*(1-fy)+pix[a+1,b][k]*fx*(1-fy)+pix[a,b+1][k]*(1-fx)*fy+pix[a+1,b+1][k]*fx*fy) for k in range(3)]
def point(rect,s,t,d):
 L,T,W,H,R=rect
 if s==0:return L+d,T+R+t*(H-2*R)
 if s==1:return L+W-d,T+R+t*(H-2*R)
 if s==2:return L+R+t*(W-2*R),T+d
 if s==3:return L+R+t*(W-2*R),T+H-d
 cx,cy,a=[(L+R,T+R,math.pi),(L+W-R,T+R,-math.pi/2),(L+W-R,T+H-R,0),(L+R,T+H-R,math.pi/2)][s-4]
 a+=t*math.pi/2
 return cx+math.cos(a)*(R-d),cy+math.sin(a)*(R-d)
def packed(c):return 0xff000000|(int(c[0])<<16)|(int(c[1])<<8)|int(c[2])
edge=[];faces=[]
for n,rect in enumerate(rects):
 L,T,W,H,R=rect;maxdepth=32 if n<4 else 8
 crop=im.crop((L,T,L+W,T+H)).filter(ImageFilter.MedianFilter(5)).resize((96,96),Image.Resampling.BILINEAR)
 field=np.asarray(crop,dtype=float).copy();unknown=np.zeros((96,96),dtype=bool)
 for x,y,w,h in masks[n]:
  x0=max(0,int((x-L)/W*96));x1=min(96,math.ceil((x+w-L)/W*96))
  y0=max(0,int((y-T)/H*96));y1=min(96,math.ceil((y+h-T)/H*96))
  unknown[y0:y1,x0:x1]=True
 # Initialize covered areas from the unobscured material, then solve Laplace's equation.
 field[unknown]=np.median(field[~unknown],axis=0)
 for _ in range(4500):
  ext=np.pad(field,((1,1),(1,1),(0,0)),mode='edge')
  avg=(ext[:-2,1:-1]+ext[2:,1:-1]+ext[1:-1,:-2]+ext[1:-1,2:])*.25
  field[unknown]=avg[unknown]
 for s in range(8):
  for row in range(96):
   for col in range(33):
    d=col*maxdepth/32;x,y=point(rect,s,row/95,d)
    covered=any(mx<=x<mx+mw and my<=y<my+mh for mx,my,mw,mh in masks[n])
    if covered:
     c=np.uint8(np.clip(field[min(95,max(0,int((y-T)/H*96))),min(95,max(0,int((x-L)/W*96)))],0,255))
    elif n==0 and s==1 and 685<y<800:
     f=(y-685)/115;a,b=rgb(x,685),rgb(x,800);c=[round(u*(1-f)+v*f) for u,v in zip(a,b)]
    else:c=rgb(x,y)
    edge.append(packed(c))
 face=Image.fromarray(np.uint8(np.clip(field,0,255))).resize((64,64),Image.Resampling.BILINEAR)
 faces.extend(packed(c) for c in face.getdata())

def write(name,w,h,values):
 raw=struct.pack('>II',w,h)+struct.pack('>'+str(len(values))+'I',*values);(assets/name).write_bytes(raw)
 return len(raw)
sizes=[write('liquid-edge.bin',33,7680,edge),write('liquid-face.bin',64,640,faces)]
if source.resolve()!=(r/'review/optical-liquid-glass-draft.png').resolve():
 (r/'review').mkdir(exist_ok=True);shutil.copyfile(source,r/'review/optical-liquid-glass-draft.png')
(assets/'liquid-materials.json').write_text(json.dumps({'referenceSha256':hashlib.sha256(source.read_bytes()).hexdigest(),'surfaces':rects,'foregroundMasks':masks,'method':'Measured perimeter radiance; foreground-masked harmonic face reconstruction; separate native Android text and actions','edgeRowsPerSegment':96,'edgeDepthSamples':33,'faceGrid':[64,64],'totalPixelBytes':sum(sizes)-16},indent=2))
print(json.dumps({'materialBytes':sum(sizes),'surfaces':len(rects)}))
