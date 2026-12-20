# Speech and Maps
Requested behavior keeps concise speech with rounded metres only for reliable ranges. Urgency comes first. Example “Stop. Obstacle ahead.” For reliable, nonurgent depth use “Obstacle on your left, 1.2 metres.” Never infer a label from direction alone.

Track new, persisting, escalating, clearing and invalidated hazards. Deduplicate stable hazards across small box or track-ID changes. Discard expired queued utterances. Allow urgent escalation and independent threats through. Measure false speech per quiet minute and missed escalation events. Baseline cooldowns 1200/2500 ms require evidence before tuning.

Reported tap commands cover start/stop assistance, navigate to destination, connect/disconnect glasses or earbuds, volume up/down, repeat, status and cancel. Prefer on-device speech and communicate unavailability. Review online fallback against privacy requirements. Avoid always-on wake models.

Start the user-requested session while visible. Verify service permissions and notification Stop. Encode destination for google.navigation:q=<destination>&mode=w. Test fallback and route cancellation. Maps owns its own audio. The internal P0–P4 queue cannot directly control external Maps prompts. Check ducking, overlap and recovery with actual earbuds. Exiting Maps does not prove assistance stopped.
