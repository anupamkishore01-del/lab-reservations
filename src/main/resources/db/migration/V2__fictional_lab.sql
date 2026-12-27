INSERT INTO borrower (id, display_name) VALUES
  (1, 'Mira Rao'), (2, 'Dev Shah'), (3, 'Anika Sen');

INSERT INTO equipment (id, asset_tag, name, category, bench) VALUES
  (1, 'SOL-01', 'Soldering station 01', 'SOLDERING', 'Bench A1'),
  (2, 'SOL-02', 'Soldering station 02', 'SOLDERING', 'Bench A2'),
  (3, 'OSC-01', 'Oscilloscope 01', 'OSCILLOSCOPE', 'Bench B1'),
  (4, 'OSC-02', 'Oscilloscope 02', 'OSCILLOSCOPE', 'Bench B2');

INSERT INTO opening_hours (weekday, opens, closes)
SELECT day, time '09:00', time '17:00' FROM generate_series(1, 5) AS day;

INSERT INTO lab_slot (id, equipment_id, kind, starts_at, ends_at, created_at, reason)
VALUES
  ('00000000-0000-4000-8000-000000000001', 2, 'MAINTENANCE',
   '2030-04-08 11:00+05:30', '2030-04-08 13:00+05:30', '2030-04-01 00:00Z', 'Tip replacement'),
  ('00000000-0000-4000-8000-000000000002', 4, 'MAINTENANCE',
   '2030-04-08 14:00+05:30', '2030-04-08 15:30+05:30', '2030-04-01 00:00Z', 'Probe calibration');
