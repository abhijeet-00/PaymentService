-- One row for every refund we ask for. Money in paise, as everywhere.
CREATE TABLE refund (
                        id                BINARY(16)   NOT NULL,
                        payment_id        BINARY(16)   NOT NULL,
                        idempotency_key   VARCHAR(100) NOT NULL,
                        amount            BIGINT       NOT NULL,
                        status            VARCHAR(20)  NOT NULL,
                        gateway_refund_id VARCHAR(100),
                        failure_reason    VARCHAR(500),
                        created_at        DATETIME(6)  NOT NULL,
                        updated_at        DATETIME(6)  NOT NULL,
                        PRIMARY KEY (id),
    -- the same payment cannot use the same key twice
                        UNIQUE KEY uk_refund_payment_key (payment_id, idempotency_key),
                        CONSTRAINT fk_refund_payment FOREIGN KEY (payment_id) REFERENCES payment (id)
);

-- How much of the payment is already given back, or on its way back.
ALTER TABLE payment ADD COLUMN refunded_amount BIGINT NOT NULL DEFAULT 0;