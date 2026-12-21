-- One row for every webhook event we have handled. The gateway and the event id are the key, so one event is stored once.
-- We keep the raw body too: to look at it later, or to play it again after a bug fix.
CREATE TABLE webhook_event (
                               gateway     VARCHAR(20)  NOT NULL,
                               event_id    VARCHAR(100) NOT NULL,
                               event_name  VARCHAR(60)  NOT NULL,
                               payload     TEXT         NOT NULL,
                               received_at DATETIME(6)  NOT NULL,
                               PRIMARY KEY (gateway, event_id)
);