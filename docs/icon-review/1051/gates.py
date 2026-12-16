"""Apply after replacing the baseline observations with verified candidate data."""
from score import score
from statistics import mean

def ready(rows, expected_ids, *, evidence):
    required = {'render_matrix','selected_and_stack','neutrality',
                'critical_features','attribution','before_after_sheet'}
    if len(rows)!=173 or set(rows)!=set(expected_ids):
        return False
    if any(evidence.get(key) is not True for key in required):
        return False
    totals=[]
    for v in rows.values():
        total,_,ratings,flags=score(v)
        if flags or total<90 or any(type(n)!=int or not 0<=n<=5 for n in ratings):
            return False
        totals.append(total)
    return mean(totals)>=93
