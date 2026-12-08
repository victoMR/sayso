-- SaySo, normalización 6: vendedores, tarjeta de sellos, ventas en efectivo y cobros recurrentes.

CREATE TABLE sellers (
    account_id   VARCHAR(80) NOT NULL,
    id           VARCHAR(16) NOT NULL,
    ordinal      INT         NOT NULL,
    name         VARCHAR(60) NOT NULL,
    name_key     VARCHAR(60) NOT NULL,
    screen_key   VARCHAR(40) NOT NULL,
    CONSTRAINT pk_sellers PRIMARY KEY (account_id, id),
    CONSTRAINT uq_sellers_name UNIQUE (account_id, name_key),
    CONSTRAINT uq_sellers_screen_key UNIQUE (screen_key)
) ENGINE = InnoDB;

-- Las tarjetas se conservan aunque el negocio apague su programa, por eso no cuelgan de loyalty_programs.
CREATE TABLE loyalty_programs (
    account_id  VARCHAR(80)  NOT NULL,
    goal        INT          NOT NULL,
    reward      VARCHAR(120) NOT NULL,
    CONSTRAINT pk_loyalty_programs PRIMARY KEY (account_id),
    CONSTRAINT ck_loyalty_programs_goal CHECK (goal BETWEEN 2 AND 20)
) ENGINE = InnoDB;

CREATE TABLE loyalty_cards (
    token             VARCHAR(40) NOT NULL,
    ordinal           INT         NOT NULL,
    account_id        VARCHAR(80) NOT NULL,
    stamps            INT         NOT NULL,
    redeemed          INT         NOT NULL,
    last_redeemed_ms  BIGINT      NULL,
    updated_ms        BIGINT      NOT NULL,
    CONSTRAINT pk_loyalty_cards PRIMARY KEY (token),
    CONSTRAINT ck_loyalty_cards_stamps CHECK (stamps >= 0),
    CONSTRAINT ck_loyalty_cards_redeemed CHECK (redeemed >= 0)
) ENGINE = InnoDB;
CREATE INDEX ix_loyalty_cards_account ON loyalty_cards (account_id);

-- Ventas en efectivo: viven aparte de los cobros y nunca se mezclan con lo que la pasarela dio por pagado.
CREATE TABLE cash_sales (
    id               VARCHAR(40)  NOT NULL,
    ordinal          INT          NOT NULL,
    account_id       VARCHAR(80)  NOT NULL,
    amount_centavos  BIGINT       NOT NULL,
    concept          VARCHAR(200) NOT NULL,
    at_ms            BIGINT       NOT NULL,
    CONSTRAINT pk_cash_sales PRIMARY KEY (id),
    CONSTRAINT ck_cash_sales_amount CHECK (amount_centavos > 0)
) ENGINE = InnoDB;
CREATE INDEX ix_cash_sales_account_at ON cash_sales (account_id, at_ms);

CREATE TABLE cash_sale_lines (
    sale_id     VARCHAR(40) NOT NULL,
    product_id  VARCHAR(16) NOT NULL,
    quantity    INT         NOT NULL,
    CONSTRAINT pk_cash_sale_lines PRIMARY KEY (sale_id, product_id),
    CONSTRAINT fk_cash_sale_lines_sale FOREIGN KEY (sale_id) REFERENCES cash_sales (id) ON DELETE CASCADE,
    CONSTRAINT ck_cash_sale_lines_quantity CHECK (quantity > 0)
) ENGINE = InnoDB;

-- Cobros que se repiten (cada día, semana, quincena o mes).
CREATE TABLE recurring_charges (
    id               VARCHAR(40)  NOT NULL,
    account_id       VARCHAR(80)  NOT NULL,
    ordinal          INT          NOT NULL,
    amount_centavos  BIGINT       NOT NULL,
    concept          VARCHAR(200) NULL,
    frequency        VARCHAR(10)  NOT NULL,
    next_due         DATE         NOT NULL,
    open_charge_id   VARCHAR(160) NULL,
    CONSTRAINT pk_recurring_charges PRIMARY KEY (id),
    CONSTRAINT ck_recurring_amount CHECK (amount_centavos > 0),
    CONSTRAINT ck_recurring_frequency CHECK (frequency IN ('DAILY', 'WEEKLY', 'BIWEEKLY', 'MONTHLY'))
) ENGINE = InnoDB;
CREATE INDEX ix_recurring_account ON recurring_charges (account_id);
