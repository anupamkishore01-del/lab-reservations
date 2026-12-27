CREATE EXTENSION IF NOT EXISTS btree_gist WITH SCHEMA public;

CREATE TABLE borrower (
    id bigint PRIMARY KEY,
    display_name text NOT NULL CHECK (length(trim(display_name)) > 0)
);

CREATE TABLE equipment (
    id bigint PRIMARY KEY,
    asset_tag text NOT NULL UNIQUE,
    name text NOT NULL,
    category text NOT NULL CHECK (category IN ('SOLDERING', 'OSCILLOSCOPE')),
    bench text NOT NULL
);

CREATE TABLE opening_hours (
    weekday smallint PRIMARY KEY CHECK (weekday BETWEEN 1 AND 7),
    opens time NOT NULL,
    closes time NOT NULL,
    CHECK (opens < closes),
    CHECK (extract(second FROM opens) = 0 AND extract(minute FROM opens)::integer % 15 = 0),
    CHECK (extract(second FROM closes) = 0 AND extract(minute FROM closes)::integer % 15 = 0),
    CHECK (closes < time '24:00')
);

CREATE TABLE lab_slot (
    id uuid PRIMARY KEY,
    equipment_id bigint NOT NULL REFERENCES equipment,
    borrower_id bigint REFERENCES borrower,
    kind text NOT NULL CHECK (kind IN ('BOOKING', 'MAINTENANCE')),
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL,
    cancelled_at timestamptz,
    reason text,
    CHECK (isfinite(starts_at) AND isfinite(ends_at) AND starts_at < ends_at),
    CHECK (mod(extract(epoch FROM starts_at), 900) = 0
       AND mod(extract(epoch FROM ends_at), 900) = 0),
    CHECK ((kind = 'BOOKING' AND borrower_id IS NOT NULL AND reason IS NULL
                AND ends_at - starts_at <= interval '2 hours')
        OR (kind = 'MAINTENANCE' AND borrower_id IS NULL AND length(trim(reason)) > 0
                AND reason IS NOT NULL)),
    CHECK (cancelled_at IS NULL OR cancelled_at >= created_at),
    CONSTRAINT no_active_equipment_overlap EXCLUDE USING gist (
        equipment_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&
    ) WHERE (cancelled_at IS NULL),
    UNIQUE (borrower_id, id)
);

CREATE TABLE booking_request (
    borrower_id bigint NOT NULL REFERENCES borrower,
    request_key varchar(100) NOT NULL CHECK (length(request_key) > 0),
    equipment_id bigint NOT NULL REFERENCES equipment,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    booking_id uuid NOT NULL UNIQUE,
    PRIMARY KEY (borrower_id, request_key),
    FOREIGN KEY (borrower_id, booking_id) REFERENCES lab_slot (borrower_id, id)
        DEFERRABLE INITIALLY DEFERRED
);

CREATE TABLE booking_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    booking_id uuid NOT NULL REFERENCES lab_slot,
    event_type text NOT NULL CHECK (event_type IN ('CREATED', 'CANCELLED')),
    occurred_at timestamptz NOT NULL,
    UNIQUE (booking_id, event_type)
);

CREATE INDEX lab_slot_borrower_start ON lab_slot (borrower_id, starts_at, id);
CREATE INDEX lab_slot_active_start ON lab_slot (starts_at) WHERE cancelled_at IS NULL;
