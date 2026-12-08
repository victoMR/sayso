-- SaySo, fase 2: el estado de los almacenes del negocio (catálogo, pedidos, cuentas por cobrar, cooperachas,
-- cuentas divididas, vendedores, tarjeta de sellos, efectivo y cobros recurrentes).
--
-- Cada almacén es un registro: su estado completo en JSON. Cada guardado es una transacción (queda completo o no
-- queda), con un número de revisión que sube y una suma SHA-256 para detectar cualquier alteración fuera de la app.
-- Las reglas de negocio de cada almacén siguen en el código que ya las probaba; aquí se gana atomicidad,
-- durabilidad, respaldo con el resto de la base y permisos (la app no puede borrar un registro).

CREATE TABLE store_documents (
    name        VARCHAR(40) NOT NULL,
    revision    BIGINT      NOT NULL,
    body        LONGTEXT    NOT NULL,
    checksum    CHAR(64)    NOT NULL,
    updated_at  TIMESTAMP   NOT NULL,
    CONSTRAINT pk_store_documents PRIMARY KEY (name),
    CONSTRAINT ck_store_documents_revision CHECK (revision >= 1)
) ENGINE = InnoDB;
