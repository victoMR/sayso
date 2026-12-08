-- Permisos de la base «sayso», parte 2: lo que puede hacer sayso_app. Se corre cuando las tablas ya existen.
--
-- sayso_app lee y escribe filas, nada más: no puede crear ni borrar tablas. En audit_events solo puede
-- INSERT y SELECT: la bitácora no se puede editar ni borrar con él. Los permisos son por tabla a propósito.
-- Una tabla nueva (una migración nueva) necesita su línea aquí; sin ella la app no podría leerla, y se nota al arrancar.

GRANT SELECT, INSERT, UPDATE, DELETE ON sayso.accounts                 TO 'sayso_app'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, DELETE ON sayso.sessions                 TO 'sayso_app'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, DELETE ON sayso.receiving_accounts       TO 'sayso_app'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, DELETE ON sayso.receiving_choice         TO 'sayso_app'@'127.0.0.1';
GRANT SELECT, INSERT                 ON sayso.audit_events             TO 'sayso_app'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, DELETE ON sayso.lockouts                 TO 'sayso_app'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, DELETE ON sayso.ledger_charges           TO 'sayso_app'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, DELETE ON sayso.ledger_external_payments TO 'sayso_app'@'127.0.0.1';
GRANT SELECT, INSERT, UPDATE, DELETE ON sayso.ledger_practice          TO 'sayso_app'@'127.0.0.1';

-- Fase 2: el estado de los almacenes. La app guarda y actualiza registros, pero no puede borrarlos.
GRANT SELECT, INSERT, UPDATE                 ON sayso.store_documents          TO 'sayso_app'@'127.0.0.1';

-- Fase 3: huellas de voz (solo texto cifrado). Borrar una huella debe poder hacerse de verdad.
GRANT SELECT, INSERT, UPDATE, DELETE ON sayso.voiceprints              TO 'sayso_app'@'127.0.0.1';

FLUSH PRIVILEGES;
