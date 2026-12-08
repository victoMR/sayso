-- SaySo, normalización 1: catálogo de productos y tienda pública.
-- Antes vivía como documento en store_documents; ahora cada producto es una fila con sus reglas en la base.

CREATE TABLE shops (
    account_id  VARCHAR(80) NOT NULL,
    token       VARCHAR(40) NULL,
    closed      BOOLEAN     NOT NULL DEFAULT FALSE,
    CONSTRAINT pk_shops PRIMARY KEY (account_id),
    CONSTRAINT uq_shops_token UNIQUE (token)
) ENGINE = InnoDB;

CREATE TABLE products (
    account_id       VARCHAR(80) NOT NULL,
    id               VARCHAR(16) NOT NULL,
    ordinal          INT         NOT NULL,
    name             VARCHAR(60) NOT NULL,
    name_key         VARCHAR(60) NOT NULL,
    price_centavos   BIGINT      NOT NULL,
    stock            INT         NULL,
    CONSTRAINT pk_products PRIMARY KEY (account_id, id),
    CONSTRAINT fk_products_shop FOREIGN KEY (account_id) REFERENCES shops (account_id) ON DELETE CASCADE,
    CONSTRAINT uq_products_name UNIQUE (account_id, name_key),
    CONSTRAINT ck_products_price CHECK (price_centavos > 0),
    CONSTRAINT ck_products_stock CHECK (stock IS NULL OR stock >= 0)
) ENGINE = InnoDB;
