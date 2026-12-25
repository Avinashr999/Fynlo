"""Exercise the actual local expressions used in the budget and goal cards."""
from pathlib import Path
root=Path('app/src/main/java/app/fynlo/ui/screens')
test=Path('app/src/test/java/app/fynlo/data/SideBySideTest.kt')
s=test.read_text()
for src,start,end,marker in [('BudgetScreen.kt','(actualSpent / budget.limitAmount)','val projectedEnd','BUDGET_VALUES'),('GoalScreen.kt','if (goal.targetAmount > 0)','val isComplete','GOAL_VALUES')]:
    lines=(root/src).read_text().splitlines()
    first=next(i for i,v in enumerate(lines) if 'val progress' in v and start in v)
    last=next(i for i,v in enumerate(lines) if i>first and end in v)
    values='\n'.join('            '+v.strip() for v in lines[first:last+1] if v.strip().startswith('val '))
    s=s.replace('            // '+marker,values)
test.write_text(s)
