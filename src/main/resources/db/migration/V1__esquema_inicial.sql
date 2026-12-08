-- SaySo, fase 1: lo que no puede perderse ni quedar a medias.
-- InnoDB (transacciones ACID), utf8mb4, restricciones que hacen cumplir las reglas aunque falle el código.
-- Escrito para que corra igual en MariaDB y en H2 (modo MariaDB), que es lo que usan las pruebas.

-- Cuentas para entrar a la app. De la contraseña solo vive su derivado PBKDF2 con sal.
CREATE TABLE accounts (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    email       VARCHAR(120) NOT NULL,
    name        VARCHAR(60)  NOT NULL,
    salt        VARCHAR(64)  NOT NULL,
    hash        VARCHAR(64)  NOT NULL,
    iterations  INT          NOT NULL,
    created_at  BIGINT       NOT NULL,
    CONSTRAINT pk_accounts PRIMARY KEY (id),
    CONSTRAINT uq_accounts_email UNIQUE (email),
    CONSTRAINT ck_accounts_iterations CHECK (iterations >= 1)
) ENGINE = InnoDB;

-- Sesiones abiertas. Solo se guarda el SHA-256 de la ficha, no la ficha: quien lea la tabla no puede entrar.
CREATE TABLE sessions (
    id          CHAR(44)     NOT NULL,
    account_id  BIGINT       NOT NULL,
    expires     BIGINT       NOT NULL,
    CONSTRAINT pk_sessions PRIMARY KEY (id),
    CONSTRAINT fk_sessions_account FOREIGN KEY (account_id) REFERENCES accounts (id) ON DELETE CASCADE
) ENGINE = InnoDB;
CREATE INDEX ix_sessions_expires ON sessions (expires);

-- Cuentas bancarias donde el negocio recibe. De la CLABE solo se guardan el banco y los últimos 4 dígitos.
CREATE TABLE receiving_accounts (
    id            VARCHAR(80)  NOT NULL,
    ordinal       INT          NOT NULL,
    holder        VARCHAR(120) NOT NULL,
    entity        VARCHAR(10)  NOT NULL,
    bank          VARCHAR(60)  NOT NULL,
    ending        VARCHAR(4)   NOT NULL,
    status        VARCHAR(12)  NOT NULL,
    error         VARCHAR(200) NOT NULL,
    registered_ms BIGINT       NOT NULL,
    checked_ms    BIGINT       NOT NULL,
    activated_ms  BIGINT       NULL,
    CONSTRAINT pk_receiving_accounts PRIMARY KEY (id),
    CONSTRAINT ck_receiving_entity CHECK (entity IN ('PERSON', 'BUSINESS')),
    CONSTRAINT ck_receiving_status CHECK (status IN ('PENDING', 'PROCESSING', 'ACTIVE', 'ERROR'))
) ENGINE = InnoDB;

-- La cuenta que el negocio eligió para recibir: una sola fila (id = 1).
CREATE TABLE receiving_choice (
    id          INT          NOT NULL,
    chosen_id   VARCHAR(80)  NOT NULL,
    chosen_ms   BIGINT       NOT NULL,
    CONSTRAINT pk_receiving_choice PRIMARY KEY (id),
    CONSTRAINT ck_receiving_choice_one CHECK (id = 1)
) ENGINE = InnoDB;

-- Bitácora de auditoría: solo se anexa. El usuario de la app no tiene permiso de UPDATE ni DELETE aquí
-- (ver ops/mariadb-permisos.sql): ni un error del código ni quien robe la contraseña de la app puede reescribirla.
CREATE TABLE audit_events (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    at_ms         BIGINT        NOT NULL,
    user_id       VARCHAR(80)   NULL,
    type          VARCHAR(60)   NOT NULL,
    operation_id  VARCHAR(80)   NULL,
    outcome       VARCHAR(40)   NULL,
    detail        VARCHAR(1000) NULL,
    CONSTRAINT pk_audit_events PRIMARY KEY (id)
) ENGINE = InnoDB;
CREATE INDEX ix_audit_events_at ON audit_events (at_ms);

-- Intentos fallidos de voz y bloqueos: un reinicio no regala intentos nuevos.
CREATE TABLE lockouts (
    user_id              VARCHAR(80) NOT NULL,
    consecutive_failures INT         NOT NULL,
    locked_until_ms      BIGINT      NULL,
    CONSTRAINT pk_lockouts PRIMARY KEY (user_id),
    CONSTRAINT ck_lockouts_failures CHECK (consecutive_failures >= 0)
) ENGINE = InnoDB;

-- Libro: los cobros (con su estado, vencimiento y, si es cuenta dividida, entre cuántas personas) y los pagos
-- externos ya anotados, para que un aviso repetido de Pey no se anote dos veces.
CREATE TABLE ledger_charges (
    id               VARCHAR(160) NOT NULL,
    account_id       VARCHAR(80)  NOT NULL,
    amount_centavos  BIGINT       NOT NULL,
    concept          VARCHAR(200) NOT NULL,
    status           VARCHAR(20)  NOT NULL,
    payload          TEXT         NOT NULL,
    created_ms       BIGINT       NOT NULL,
    expires_ms       BIGINT       NOT NULL,
    split_parts      INT          NULL,
    CONSTRAINT pk_ledger_charges PRIMARY KEY (id),
    CONSTRAINT ck_ledger_charges_amount CHECK (amount_centavos >= 0),
    CONSTRAINT ck_ledger_charges_status CHECK (status IN ('PENDING', 'PAID', 'EXPIRED', 'CANCELLED'))
) ENGINE = InnoDB;
CREATE INDEX ix_ledger_charges_created ON ledger_charges (created_ms);

CREATE TABLE ledger_external_payments (
    transaction_id  VARCHAR(160) NOT NULL,
    charge_id       VARCHAR(160) NOT NULL,
    CONSTRAINT pk_ledger_external_payments PRIMARY KEY (transaction_id)
) ENGINE = InnoDB;
CREATE INDEX ix_ledger_external_charge ON ledger_external_payments (charge_id);

-- Los datos de práctica del libro (saldos, contactos, historial y envíos de práctica): son de demostración
-- porque la API de Pey solo cobra. Van en un solo documento que se reemplaza dentro de la misma transacción
-- que los cobros.
CREATE TABLE ledger_practice (
    id          INT          NOT NULL,
    doc         LONGTEXT     NOT NULL,
    updated_ms  BIGINT       NOT NULL,
    CONSTRAINT pk_ledger_practice PRIMARY KEY (id),
    CONSTRAINT ck_ledger_practice_one CHECK (id = 1)
) ENGINE = InnoDB;
