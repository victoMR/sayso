-- SaySo, normalización 2: pedidos y sus líneas.
-- El cobro mismo vive en la pasarela (puede ser un cobro real de Pey), así que charge_id no es llave foránea
-- de nada local. Lo que sí hace cumplir la base: montos positivos, cantidades positivas y un número de pedido
-- único por negocio y día.

CREATE TABLE orders (
    charge_id        VARCHAR(160) NOT NULL,
    account_id       VARCHAR(80)  NOT NULL,
    queue_number     INT          NOT NULL,
    queue_day        DATE         NULL,
    store            BOOLEAN      NOT NULL,
    name             VARCHAR(80)  NULL,
    seller_id        VARCHAR(40)  NULL,
    card             VARCHAR(80)  NULL,
    amount_centavos  BIGINT       NOT NULL,
    concept          VARCHAR(200) NOT NULL,
    created_ms       BIGINT       NOT NULL,
    paid             BOOLEAN      NULL,
    delivered_ms     BIGINT       NULL,
    ready_ms         BIGINT       NULL,
    place            VARCHAR(60)  NULL,
    note             VARCHAR(160) NULL,
    CONSTRAINT pk_orders PRIMARY KEY (charge_id),
    CONSTRAINT uq_orders_queue UNIQUE (account_id, queue_day, queue_number),
    CONSTRAINT ck_orders_amount CHECK (amount_centavos > 0),
    CONSTRAINT ck_orders_number CHECK (queue_number >= 0)
) ENGINE = InnoDB;
CREATE INDEX ix_orders_account_created ON orders (account_id, created_ms);

CREATE TABLE order_lines (
    charge_id   VARCHAR(160) NOT NULL,
    product_id  VARCHAR(16)  NOT NULL,
    quantity    INT          NOT NULL,
    CONSTRAINT pk_order_lines PRIMARY KEY (charge_id, product_id),
    CONSTRAINT fk_order_lines_order FOREIGN KEY (charge_id) REFERENCES orders (charge_id) ON DELETE CASCADE,
    CONSTRAINT ck_order_lines_quantity CHECK (quantity > 0)
) ENGINE = InnoDB;
