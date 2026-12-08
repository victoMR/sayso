-- Permisos de la base «sayso» (MariaDB), parte 1. Se corre como root del servidor: mariadb < mariadb-permisos.sql
--
-- Dos usuarios, los dos solo desde la propia máquina (la base escucha únicamente en 127.0.0.1):
--
--   sayso_migrate  crea y cambia las tablas (Flyway, al arrancar la app). Solo se usa en el arranque.
--   sayso_app      el que usa la app todo el día (ver mariadb-permisos-tablas.sql).
--
-- MariaDB no deja dar permisos sobre tablas que todavía no existen, así que los de sayso_app van aparte y se
-- aplican cuando Flyway ya creó las tablas (el instalador lo hace solo si ya existen; si no, se vuelve a correr).

CREATE DATABASE IF NOT EXISTS sayso CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;

GRANT ALL PRIVILEGES ON sayso.* TO 'sayso_migrate'@'127.0.0.1';

FLUSH PRIVILEGES;
