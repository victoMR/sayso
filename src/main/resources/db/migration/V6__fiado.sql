-- SaySo, normalización 3: libreta de fiado.
-- Una cuenta con saldo cero desaparece, así que todo saldo guardado es positivo y lo que se espera cobrar
-- nunca pasa de lo que se debe.

CREATE TABLE tabs (
    account_id         VARCHAR(80)  NOT NULL,
    id                 VARCHAR(16)  NOT NULL,
    ordinal            INT          NOT NULL,
    name               VARCHAR(80)  NOT NULL,
    balance_centavos   BIGINT       NOT NULL,
    pending_charge_id  VARCHAR(160) NULL,
    pending_centavos   BIGINT       NOT NULL,
    updated_ms         BIGINT       NOT NULL,
    share_token        VARCHAR(40)  NULL,
    CONSTRAINT pk_tabs PRIMARY KEY (account_id, id),
    CONSTRAINT uq_tabs_share_token UNIQUE (share_token),
    CONSTRAINT ck_tabs_balance CHECK (balance_centavos > 0),
    CONSTRAINT ck_tabs_pending CHECK (pending_centavos >= 0 AND pending_centavos <= balance_centavos)
) ENGINE = InnoDB;

-- Cobros que nacieron de una cuenta compartida: se guardan aparte porque la cuenta desaparece al saldarse y
-- quien pagó todavía necesita ver su pago.
CREATE TABLE tab_links (
    charge_id   VARCHAR(160) NOT NULL,
    ordinal     INT          NOT NULL,
    token       VARCHAR(40)  NOT NULL,
    account_id  VARCHAR(80)  NOT NULL,
    name        VARCHAR(80)  NOT NULL,
    CONSTRAINT pk_tab_links PRIMARY KEY (charge_id)
) ENGINE = InnoDB;
CREATE INDEX ix_tab_links_token ON tab_links (token);
