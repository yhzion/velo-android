import csv, json, statistics
from pathlib import Path

root = Path(__file__).resolve().parent
data = json.loads((root / 'input.json').read_text())
weights = [10,12,10,5,12,10,10,12,8,8,3]
bands = dict(regular=(58,68), round=(62,72), wide=(68,78),
             tall=(65,74), solid=(54,62))
reference = dict(regular=11.6, round=15.34, wide=9.255, tall=9.005, solid=14.49)

def down(error, limits):
    return 5 - sum(error > n for n in limits)

def score(v):
    a,b = v['30'],v['18']
    lo,hi = bands[v['group']]
    size = down(max(lo-a['size'], a['size']-hi, 0), [0,5,10,15])
    if min(a['gap'], b['gap']) < 10:
        size = min(size,2)
    mass = down(abs(a['weight']/reference[v['group']]-1)*100, [15,30,45,60])
    center = down(max(a['center'],b['center']), [3,4,5,7])
    contrast = 1 + sum(min(a['contrast'],b['contrast']) >= t
                       for t in [2,3,3.75,4.5])
    if 'contrast' in v['flags']:
        contrast = 1
    palette,structure,reading,identity,style = v['review']
    ratings = [v['form'], size, mass, center, palette,
               contrast, structure, reading, identity, style, v['mono']]
    total = sum(w*r for w,r in zip(weights,ratings,strict=True))/5
    grade = next(g for g,t in zip('SABCDF',[95,90,85,75,60,0]) if total>=t)
    flags = ([] if v['form']==5 else ['shape']) + v['flags']
    return total, grade, ratings, flags

if __name__ == '__main__':
    assert len(data)==173 and sum(weights)==100
    with (root/'scores.csv').open('w',newline='') as f:
        out=csv.writer(f,lineterminator='\n')
        out.writerow('id group score grade form size mass center color contrast structure reading identity style mono flags note'.split())
        for k,v in data.items():
            t,g,r,h = score(v)
            out.writerow([k,v['group'],t,g,*r,' '.join(h),v['note']])
