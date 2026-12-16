from pathlib import Path
import html
white='#ffffff'
def shape(d,c=white,w=0):
 return f'<path d="{d}" fill="none" stroke="{c}" stroke-width="{w}" stroke-linecap="round" stroke-linejoin="round"/>' if w else f'<path d="{d}" fill="{c}"/>'
def rect(w,h,r,c,x=0,y=0):
 return f'<rect x="{x-w/2}" y="{y-h/2}" width="{w}" height="{h}" rx="{r}" fill="{c}"/>'
def dot(x,y,r,c=white):return f'<circle cx="{x}" cy="{y}" r="{r}" fill="{c}"/>'
def mark(s=1,x=0,y=0,c=white):
 return f'<g transform="translate({x} {y}) scale({s})">'+shape('M-30 -28H30V-15H17V28H3V-15H-9V15H-23V-15H-30Z',c)+'</g>'
def tile(m=None,b='#6741cd',w=100,h=100,r=27):
 return rect(w,h,r,b)+(mark() if m is None else m)
def line(w,c=white):return shape('M-26 -18L-6 0L-26 18M6 18H28',c,w)
def bars(g=11,c=white):return ''.join(rect(49,11,3,c,0,i*(g+11)) for i in [-1,0,1])
def ring(w,c=white):return f'<circle r="25" fill="none" stroke="{c}" stroke-width="{w}"/>'
def point(r,c=white):return shape('M-24 23L0 -22L24 23Z',c)+dot(22,-20,r,c)
def field(b,c=white):return tile(mark(c=c),b)
gray='#333333'
dark='#19243b'
a=tile()
groups=[]
def group(name,*rows):
 assert len(rows)==4
 groups.append((name,rows))
group('Silhouette',
('Aspect ratio','100 × 100','100 × 78',a,tile(h=78)),
('Corner radius','27 units','6 units',a,tile(r=6)),
('Outer contour','Rounded square','Circle',a,tile(r=50)),
('Visible bounds','Full field','Inset plate',a,tile(w=82,h=82,r=18)))
group('Scale and clearance',
('Standard mark','62% span','39% span',tile(mark(1.03)),tile(mark(.65))),
('Solid triangle','58% span','82% span',tile(shape('M-29 23L0 -27L29 23Z')),tile(shape('M-41 32L0 -39L41 32Z'))),
('Wide prompt','72% span','46% span',tile(rect(72,19,5,white)),tile(rect(46,19,5,white))),
('Round mark','66% span','48% span',tile(dot(0,0,33)),tile(dot(0,0,24))))
group('Ink weight',
('Outlined ring','Balanced stroke','Hairline',tile(ring(9)),tile(ring(2))),
('Terminal chevron','Open joint','Heavy joint',tile(line(9)),tile(line(22))),
('Parallel strokes','Even rhythm','Clotted gaps',tile(bars()),tile(bars(1))),
('Stem balance','Equal stems','Right stem fades',a,tile(mark()+rect(12,43,0,'#6741cd',11,6.5))))
group('Optical alignment',*[(name,'Centred',n,a,tile(mark(1,x,y))) for name,n,x,y in [('Horizontal','9% right',9,0),('Vertical','8% high',0,-8),('Diagonal','6% each axis',-6,6),('Safe edge','4% left gap',-16,0)]])
group('Palette',
('Brand field','Light on purple','Black on purple',a,field('#6741cd','#10101b')),
('Neutral artwork','Ink on ivory','Pale on ivory',field('#f6f6f4',dark),field('#f6f6f4','#dadada')),
('Light illustration','Dark field','Ice field',field(dark),field('#d7f5ff')),
('Accent hierarchy','One accent','Competing hues',tile(point(7,'#fff')),tile(point(7,'#ff6644')+dot(22,-20,7,'#1aff87'))))
group('Contrast',
('White mark','7.00 : 1','2.32 : 1',field('#595959'),field('#aaa')),
('Dark mark','Clear separation','Low separation',field('#fff','#333'),field('#fff','#bbb')),
('Critical satellite','Dot visible','Dot lost',tile(point(7),dark),tile(point(7)+dot(22,-20,7,'#293447'),dark)),
('Gradient endpoint','Both ends dark','Right stem fades',field('url(#safe)'),field('url(#fade)')))
group('Structure',
('App plate','Single field','Inner square',a,tile(rect(73,73,13,dark)+mark())),
('Circular sticker','Direct artwork','Extra disc',a,tile(dot(0,0,41,dark)+mark())),
('Duplicate shadow','Flat mark','Offset copy',a,tile(mark(1,6,7,dark)+mark())),
('Meaningful frame','Frame is the logo','Redundant backing',tile(ring(9)),tile(rect(76,76,12,dark)+ring(9))))
group('Small-size reading',
('Stroke at 18 dp','1.44 dp','0.36 dp',tile(line(8)),tile(line(2))),
('Negative space','1.44 dp gap','0.18 dp gap',tile(bars(8)),tile(bars(1))),
('Defining dot','2.52 dp diameter','0.36 dp diameter',tile(point(7)),tile(point(1))),
('Fine detail','Three bands','Thirteen bands',tile(bars()),tile(''.join(rect(49,2,0,white,0,i*4) for i in range(-6,7)))))
group('Identity',
('Signature cue','Keep both stems','Generic T',a,tile(mark()+rect(16,32,0,'#6741cd',-16,1))),
('Orientation','Keep handedness','Mirrored',a,tile('<g transform="scale(-1 1)">'+mark()+'</g>')),
('Proportions','Native silhouette','Stretched',a,tile('<g transform="scale(1.3 .7)">'+mark()+'</g>')),
('Unique detail','Keep satellite','No satellite',tile(point(7)),tile(point(0))))
group('Family resemblance',
('Surface','Quiet field','Gloss stripe',a,tile(rect(78,16,7,'#975eff',0,-31)+mark())),
('Outline','No extra rim','Double rim',a,tile(rect(94,94,22,white)+rect(87,87,19,'#6741cd')+mark())),
('Depth','Single plane','Stacked bevel',a,tile(rect(91,91,20,'#261d59',1,3)+rect(86,86,18,'#825df2',0,-2)+mark())),
('Stroke terminals','Consistent caps','Mixed terminals',tile(line(9)),tile(line(9)+rect(10,10,0,white,28,18))))
group('Monochrome',
('Field neutrality','RGB 51 / 51 / 51','Blue tint',field(gray),field('#33334e')),
('Mark neutrality','White ink','Mint ink',field(gray),field(gray,'#a2ffcb')),
('Accent neutrality','Neutral dot','Colour residue',tile(point(7),gray),tile(point(7)+dot(22,-20,7,'#ff8033'),gray)),
('Shape survival','Visible cutout','Filled counter',tile(ring(9),gray),tile(dot(0,0,29.5),gray)))
out=[]
for i,(name,rows) in enumerate(groups,1):
 svg='<svg xmlns="http://www.w3.org/2000/svg" width="800" height="520" viewBox="0 0 800 520" font-family="DejaVu Sans, sans-serif" fill="#ebedf4"><title>'+name+'</title><defs>'+''.join(f'<linearGradient id="{k}"><stop stop-color="#26294c"/><stop offset="1" stop-color="{v}"/></linearGradient>' for k,v in [('safe','#6146b4'),('fade','#ffffff')])+'</defs><rect width="800" height="520" fill="#0B0C11"/>'
 def label(x,y,t,c='#ebedf4',s=16):return f'<text x="{x}" y="{y}" fill="{c}" font-size="{s}">{html.escape(t)}</text>'
 svg+=label(18,33,f'{i:02}   {name}',s=18)+label(278,33,'GOOD','#72ebbc')+label(554,33,'BAD','#ff9696')
 for j,(title,g,b,u,v) in enumerate(rows):
  y=104+j*116
  svg+=rect(764,1,0,'#32343c',400,y-57)+label(18,y+6,f'{i:02}.{j+1}   {title}')
  for x,t,z in [(285,g,u),(556,b,v)]:
   for dx,dy,scale in [(0,0,.86),(75,-18,.30),(113,-18,.18)]:
    svg+=f'<g transform="translate({x+dx} {y+dy}) scale({scale})">{z}</g>'
   svg+=label(x+53,y+24,t,s=14)
 Path(__file__).with_name(f'{i:02}.svg').write_text(svg+'</svg>')
 out.append(name)
