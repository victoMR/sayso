-- SaySo, normalización 4: cooperachas y anticipos, con sus aportaciones.
-- Lo juntado no se guarda: es la suma de las aportaciones que la pasarela dio por pagadas.

CREATE TABLE pools (
    token            VARCHAR(40)  NOT NULL,
    ordinal          INT          NOT NULL,
    account_id       VARCHAR(80)  NOT NULL,
    title            VARCHAR(120) NOT NULL,
    goal_centavos    BIGINT       NOT NULL,
    fixed_centavos   BIGINT       NOT NULL,
    created_ms       BIGINT       NOT NULL,
    CONSTRAINT pk_pools PRIMARY KEY (token),
    CONSTRAINT ck_pools_goal CHECK (goal_centavos >= 0),
    CONSTRAINT ck_pools_fixed CHECK (fixed_centavos >= 0)
) ENGINE = InnoDB;
CREATE INDEX ix_pools_account ON pools (account_id);

CREATE TABLE pool_gifts (
    pool_token       VARCHAR(40)  NOT NULL,
    charge_id        VARCHAR(160) NOT NULL,
    ordinal          INT          NOT NULL,
    name             VARCHAR(80)  NOT NULL,
    amount_centavos  BIGINT       NOT NULL,
    paid             BOOLEAN      NOT NULL,
    note             VARCHAR(160) NOT NULL,
    CONSTRAINT pk_pool_gifts PRIMARY KEY (pool_token, charge_id),
    CONSTRAINT fk_pool_gifts_pool FOREIGN KEY (pool_token) REFERENCES pools (token) ON DELETE CASCADE,
    CONSTRAINT ck_pool_gifts_amount CHECK (amount_centavos > 0)
) ENGINE = InnoDB;
