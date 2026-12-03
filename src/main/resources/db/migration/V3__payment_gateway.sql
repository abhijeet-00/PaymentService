-- Which gateway has this payment: RAZORPAY or STRIPE. The job needs it, to know whom to ask.
-- Every payment that was made before this column existed went to Razorpay.
ALTER TABLE payment ADD COLUMN gateway VARCHAR(20) NOT NULL DEFAULT 'RAZORPAY';
CREATE INDEX idx_payment_gateway_reference ON payment (gateway, gateway_reference);
-- A real Stripe address is about 400 letters long (a Razorpay one is about 30). 500 is too near, so we give it room.
ALTER TABLE payment MODIFY payment_url VARCHAR(2000);