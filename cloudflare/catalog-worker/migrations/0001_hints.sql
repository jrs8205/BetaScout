-- Store only the UTC day and counters per package. Omit insertion order.
CREATE TABLE hints (
  packageName TEXT PRIMARY KEY NOT NULL,
  firstSeen INTEGER NOT NULL,
  count INTEGER NOT NULL CHECK (count > 0),
  listed INTEGER NOT NULL DEFAULT 0 CHECK (listed BETWEEN 0 AND count),
  nextSeen INTEGER
) WITHOUT ROWID;
