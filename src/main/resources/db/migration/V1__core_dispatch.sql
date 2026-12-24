CREATE TABLE riders (
  id        UUID PRIMARY KEY,
  capacity  INT NOT NULL CHECK (capacity > 0),
  -- pending offers + accepted, undelivered orders
  reserved  INT NOT NULL DEFAULT 0,
  CHECK (reserved >= 0 AND reserved <= capacity)
);
CREATE TABLE orders (
  id               UUID PRIMARY KEY,
  status           TEXT NOT NULL CHECK (status IN ('PLACED','ACCEPTED','READY','PICKED_UP','DELIVERED','CANCELLED')),
  rider_id         UUID REFERENCES riders(id),   -- one column, so at most one rider
  pickup_lat       DOUBLE PRECISION NOT NULL,
  pickup_lng       DOUBLE PRECISION NOT NULL,
  last_dispatch_at TIMESTAMPTZ
);
CREATE INDEX orders_waiting ON orders(last_dispatch_at) WHERE status = 'READY' AND rider_id IS NULL;
CREATE TABLE rider_offers (
  id         UUID PRIMARY KEY,
  order_id   UUID NOT NULL REFERENCES orders(id),
  rider_id   UUID NOT NULL REFERENCES riders(id),
  status     TEXT NOT NULL CHECK (status IN ('PENDING','ACCEPTED','EXPIRED','REJECTED','CANCELLED')),
  created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
  expires_at TIMESTAMPTZ NOT NULL,
  UNIQUE (order_id, rider_id)
);
CREATE UNIQUE INDEX one_live_offer_per_order ON rider_offers(order_id) WHERE status IN ('PENDING','ACCEPTED');
CREATE INDEX offers_expiry ON rider_offers(expires_at) WHERE status = 'PENDING';
CREATE INDEX offers_rider ON rider_offers(rider_id, status);
CREATE TABLE outbox_events (
  id           BIGSERIAL PRIMARY KEY,
  order_id     UUID NOT NULL REFERENCES orders(id),
  published_at TIMESTAMPTZ
);
CREATE INDEX outbox_unpublished ON outbox_events(id) WHERE published_at IS NULL;
