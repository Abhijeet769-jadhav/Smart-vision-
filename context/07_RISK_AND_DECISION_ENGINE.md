# Decision rules under audit
Baseline prioritizes regions by distance in mm minus 350 × positive closing speed in m/s. This represents a 0.35 s look-ahead for ranking. Inspect actual grading separately. TTC in seconds equals metres divided by positive closing speed when speed ≥0.25 m/s. Reset speed history on invalidation, source change or discontinuity.

| Grade | Reported entry conditions |
|---|---|
| Critical | <500 mm, or TTC ≤1.2 s within 1300 mm, or speed ≥1.6 m/s within 1000 mm |
| Warning | <1000 mm, or TTC ≤2.2 s within 2000 mm |
| Awareness | <2000 mm |

Audit hysteresis of 150 mm on exit. Test below, exactly at and above each boundary with both approach and retreat histories. These settings do not establish safe stopping distances.

Proposed regression case: a static 450 mm obstacle competes with a 1400 mm obstacle approaching at 3 m/s. Effective distances are 450 and 350 mm. Verify that ranking cannot hide the critical static hazard. Log each regional grade before choosing speech. Test transitions between different nearest objects to detect spurious speed spikes.
