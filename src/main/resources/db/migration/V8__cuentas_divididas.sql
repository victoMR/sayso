-- SaySo, normalización 5: cuentas divididas, sus partes y los cobros de cada parte.
-- Si una parte está pagada lo dice la pasarela, no esta tabla: nadie puede marcarse como «ya pagué».

CREATE TABLE bills (
    token            VARCHAR(40)  NOT NULL,
    ordinal          INT          NOT NULL,
    account_id       VARCHAR(80)  NOT NULL,
    concept          VARCHAR(200) NOT NULL,
    total_centavos   BIGINT       NOT NULL,
    tip_centavos     BIGINT       NOT NULL,
    mine_centavos    BIGINT       NOT NULL,
    created_ms       BIGINT       NOT NULL,
    CONSTRAINT pk_bills PRIMARY KEY (token),
    CONSTRAINT ck_bills_total CHECK (total_centavos > 0),
    CONSTRAINT ck_bills_tip CHECK (tip_centavos >= 0),
    CONSTRAINT ck_bills_mine CHECK (mine_centavos >= 0)
) ENGINE = InnoDB;
CREATE INDEX ix_bills_account ON bills (account_id);

CREATE TABLE bill_parts (
    token            VARCHAR(40)  NOT NULL,
    idx              INT          NOT NULL,
    name             VARCHAR(80)  NOT NULL,
    amount_centavos  BIGINT       NOT NULL,
    CONSTRAINT pk_bill_parts PRIMARY KEY (token, idx),
    CONSTRAINT fk_bill_parts_bill FOREIGN KEY (token) REFERENCES bills (token) ON DELETE CASCADE,
    CONSTRAINT ck_bill_parts_amount CHECK (amount_centavos >= 0)
) ENGINE = InnoDB;

CREATE TABLE bill_part_charges (
    token      VARCHAR(40)  NOT NULL,
    part_idx   INT          NOT NULL,
    seq        INT          NOT NULL,
    charge_id  VARCHAR(160) NOT NULL,
    CONSTRAINT pk_bill_part_charges PRIMARY KEY (token, part_idx, seq),
    CONSTRAINT fk_bill_part_charges_part FOREIGN KEY (token, part_idx) REFERENCES bill_parts (token, idx) ON DELETE CASCADE
) ENGINE = InnoDB;
