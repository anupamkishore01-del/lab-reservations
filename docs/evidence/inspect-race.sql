-- psql variable example: -v run_id=lab-example
SET TIME ZONE 'UTC';
SELECT br.request_key, s.equipment_id, s.borrower_id, s.id AS reference,
       s.starts_at, s.ends_at, s.cancelled_at,
       array_agg(be.event_type ORDER BY be.id) AS events
FROM booking_request br
JOIN lab_slot s ON s.id = br.booking_id
JOIN booking_event be ON be.booking_id = s.id
WHERE br.request_key IN (:'run_id' || '-a', :'run_id' || '-b', :'run_id' || '-same')
GROUP BY br.request_key, s.id
ORDER BY br.request_key;
SELECT conname, pg_get_constraintdef(oid)
FROM pg_constraint
WHERE conrelid = 'lab_slot'::regclass AND conname = 'no_active_equipment_overlap';
