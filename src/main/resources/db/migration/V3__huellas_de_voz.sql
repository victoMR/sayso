-- SaySo, fase 3: huellas de voz.
--
-- Lo que se guarda es solo texto cifrado (AES-256-GCM: versión + IV + huella + etiqueta), atado al identificador de
-- la persona; nunca audio ni la huella en claro. La llave NO está en la base: un volcado o un respaldo de la base
-- sin la llave no sirve para recuperar ninguna voz. user_hash es el SHA-256 truncado del identificador, así la
-- tabla tampoco dice de quién es cada huella. scope separa los modos de verificación (fake / onnx).

CREATE TABLE voiceprints (
    scope       VARCHAR(20) NOT NULL,
    user_hash   CHAR(32)    NOT NULL,
    sealed      BLOB        NOT NULL,
    updated_at  TIMESTAMP   NOT NULL,
    CONSTRAINT pk_voiceprints PRIMARY KEY (scope, user_hash)
) ENGINE = InnoDB;
