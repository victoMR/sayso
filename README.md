# SaySo

**Cobra con códigos QR de CoDi hablando.** Dices o tecleas cuánto, enseñas el código y tu cliente paga desde la
app de su banco. Alrededor de ese código, lo que un negocio usa todos los días: productos, pedidos, fiado,
cooperachas, vendedores y el corte. Y para enviar dinero, solo tu voz puede autorizar.

<p align="center">
  <img src="src/main/resources/static/img/guia/cobrar-monto.jpg" width="230" alt="Cobrar: $150.00 tecleados, concepto tacos">
  <img src="src/main/resources/static/img/guia/cobrar-codigo.jpg" width="230" alt="El ticket con el código QR del cobro, esperando pago">
  <img src="src/main/resources/static/img/guia/cobrar-pagado.jpg" width="230" alt="El ticket en verde: pagado">
</p>
<p align="center"><em>1. Di o teclea cuánto · 2. Enseña el código · 3. Se pone verde cuando pagan</em></p>

Prototipo para el Hackatón México 2026. Backend en Java + Spring Boot (Maven); la interfaz es una página web
sin paso de compilación, servida por el mismo backend.

> El nombre del producto es **SaySo** («on your say-so»: con tu autorización, que es lo que hace tu voz).
> Los identificadores técnicos conservan el nombre de trabajo anterior: paquete `mx.vozpagos`, propiedades
> `vozpagos.*` y variables `VOZPAGOS_*`.

**En este documento:** [Qué es](#qué-es) · [Cómo correrlo](#cómo-correrlo) ·
[Cómo se usa, en fotos](#cómo-se-usa-en-fotos) · [Arquitectura](#arquitectura) ·
[Cuenta e inicio de sesión](#cuenta-e-inicio-de-sesión) · [CoDi con la API de Pey](#codi-con-la-api-de-pey) ·
[Demo pública](#demo-pública-despliegue) · [Pruebas](#pruebas)

---

## Qué es

- **Una terminal de cobro en el teléfono.** Genera el código QR de CoDi (con la API de Pey). Quien paga usa la
  app de su banco: no instala nada, y el negocio no necesita terminal.
- **Se maneja hablando.** «Cobra 150 pesos por tacos», «apúntale 80 a doña Mari», «¿cuánto vendí hoy?». Todo
  tiene también su botón y se puede escribir.
- **Lleva el negocio.** Catálogo con existencias, una tienda en un solo código, pedidos por mesa, fiado,
  cooperachas, anticipos, un código por vendedor, sellos de cliente frecuente y ventas a Excel.
- **Tu voz es la llave.** Un envío solo sale si quien lo confirma es el titular: la app verifica la voz y un
  código de un solo uso. La IA propone, las reglas deciden, tu voz autoriza.

**Qué es real y qué es de práctica.** Tal como se clona, todo corre en demostración: los códigos dicen «Código
de demostración» y el pago se simula con un botón, así que no se mueve dinero. Con las llaves de Pey, los
cobros son CoDi reales (ver [CoDi con la API de Pey](#codi-con-la-api-de-pey)). Los envíos salen siempre de
una cuenta de práctica: la API de Pey solo cobra.

---

## Cómo correrlo

### 1. Lo que necesitas

| Qué | Para qué | Cómo |
|---|---|---|
| JDK 17 o más nuevo (probado con el 21) | compilar y ejecutar | `winget install EclipseAdoptium.Temurin.21.JDK` |
| Maven 3.9+ | construir, correr y probar | zip de <https://maven.apache.org/download.cgi> con `bin` en el PATH (o `choco install maven` / `scoop install maven`) |
| Chrome o Edge | la interfaz usa el reconocimiento de voz del navegador (es-MX) | — |

Abre una terminal **nueva** después de instalar y comprueba con `java -version` y `mvn -v`.

No hacen falta para empezar: el modelo de voz, las llaves de IA ni la cuenta de Pey. Están en
[Para ir más lejos](#para-ir-más-lejos).

### 2. Bájalo

```powershell
git clone https://github.com/victoMR/sayso.git
cd sayso
```

(El repositorio es privado: necesitas que te den acceso.)

### 3. Arráncalo

El repositorio no trae el modelo de verificación de voz (pesa 26 MB y no se versiona), y sin él el servidor
no arranca en su modo normal. Para un clon recién bajado, arráncalo con la voz simulada:

```powershell
mvn spring-boot:run "-Dspring-boot.run.arguments=--vozpagos.voice.mode=fake"
```

La primera vez Maven descarga dependencias y tarda unos minutos. Cuando la terminal diga
`Started VozPagosApplication`, abre <http://localhost:8080> en Chrome o Edge y permite el micrófono.
Para detenerlo: `Ctrl` + `C` en la terminal.

En modo `fake` la verificación de voz **no es segura** (acepta casi cualquier voz) y la app lo avisa con
la etiqueta «Modo demo». Sirve para conocer la app, no para presentarla.

### 4. Primer recorrido (dos minutos)

1. La primera vez verás la presentación (`conoce.html`): toca **Crear cuenta** y pon tu nombre, tu correo
   y una contraseña de 8 caracteres o más, con una letra y un número. Ya dentro, toca **Empezar**: el
   asistente te saluda y te dice tu saldo de demostración.
2. Ve a **Cobrar**, teclea `150`, escribe «tacos» y toca **Generar cobro**. Sale el ticket con su código.
3. Toca **Simular pago del cliente**: el ticket se pone verde y sube tu saldo.
4. Ahora dilo (o escríbelo en la caja de abajo): «cobra dos cafés y un pan dulce», «apúntale 80 pesos a
   doña Mari», «¿cuánto vendí hoy?».
5. En **Enviar**: «transfiere 250 pesos a Juan Pérez». La app te pide registrar tu voz (tres frases) y
   luego confirmar con una frase y un código.

El botón **?** de arriba abre la guía con fotos en la sección que estés viendo. También está en
<http://localhost:8080/guia.html>. La presentación del producto, con una muestra para decir o escribir una
frase y ver el ticket que saldría, está en <http://localhost:8080/conoce.html>:

<p align="center">
  <img src="src/main/resources/static/img/guia/presentacion.jpg" width="720" alt="Presentación de SaySo: «Cobra hablando», con la consola para decir o escribir una frase y el ticket de muestra">
</p>

Contactos de demostración: Juan Pérez, Juan García, María Hernández (alias «mamá»), Luis Ramírez y Tienda
Don Pepe.

### Si algo falla

| Lo que pasa | Por qué | Qué hacer |
|---|---|---|
| No arranca y el error menciona `models/speaker.onnx` | falta el modelo de voz | usa el comando del paso 3 (`--vozpagos.voice.mode=fake`) o baja el modelo (abajo) |
| `Port 8080 was already in use` | otro programa usa el puerto | agrega otro puerto: `"-Dspring-boot.run.arguments=--vozpagos.voice.mode=fake --server.port=8081"` |
| `mvn` o `java` «no se reconoce» | no están en el PATH | abre una terminal nueva; revisa `java -version` y `mvn -v` |
| El micrófono no escucha | navegador sin reconocimiento de voz o permiso negado | usa Chrome o Edge y permite el micrófono; mientras, todo se puede escribir |
| Desde otro teléfono no abre | por seguridad solo escucha en esta computadora (`server.address=127.0.0.1`) | para abrirla a otros equipos hay que publicarla con código de acceso: [Demo pública](#demo-pública-despliegue) |
| Los links de tienda o de cuenta «solo abren en este equipo» | lo mismo: la dirección es `localhost` | igual: [Demo pública](#demo-pública-despliegue) |

### Para ir más lejos

Las llaves y ajustes propios van en `config/application.properties` (Spring lo lee solo y git lo ignora) o en
variables de entorno. **Nunca en el repositorio ni en el código de la página.**

| Quiero… | Qué hacer |
|---|---|
| Verificación de voz real | Baja `voxceleb_resnet34_LM.onnx` de <https://huggingface.co/Wespeaker/wespeaker-voxceleb-resnet34-LM>, guárdalo como `models/speaker.onnx` y arranca con `mvn spring-boot:run` a secas. Detalle en [Verificación de voz real (activa)](#verificación-de-voz-real-activa). |
| Que la IA entienda frases libres | Define `GROQ_API_KEY` y/o `ANTHROPIC_API_KEY`. Sin llaves, la app entiende con reglas fijas. Ver [IA que entiende](#ia-que-entiende-groq-y-claude). |
| Cobros CoDi reales | Define `PEY_API_KEY` y `PEY_WEBHOOK_SECRET` y usa `vozpagos.gateway=pey`. Ver [Ponerlo a andar](#ponerlo-a-andar). |
| Que la abran otros (jurado, clientes) | Código de acceso y HTTPS. Ver [Demo pública](#demo-pública-despliegue). |
| Correr las pruebas | `mvn test`. En un clon sin el modelo de voz, una se salta (la que compara voces con el modelo). |
| Saber si está sana | `GET /api/health`: 200 si todo va bien, 503 si algo no se está guardando. Ver [Operación](#operación-salud-apagado-reintentos-y-ci). |

Lo que la app guarda (ventas, fiado, pedidos, huella de voz cifrada) queda en `data/` y `config/`, fuera de
git. Para empezar de cero, detén el servidor y borra `data/agenda/`.

---

## Cómo se usa, en fotos

La guía completa, con pasos y frases de ejemplo, viene dentro de la app: <http://localhost:8080/guia.html>
(archivo [`guia.html`](src/main/resources/static/guia.html)). Aquí va el resumen. Las fotos son de la app
corriendo en demostración.

### Cobrar

Para quien tienes enfrente: un monto, varios productos o una cuenta entre varios.

<table>
  <tr>
    <td align="center"><img src="src/main/resources/static/img/guia/cobrar-productos.jpg" width="210" alt="Productos: dos cafés y un pan, $88.00"></td>
    <td align="center"><img src="src/main/resources/static/img/guia/cobrar-dividir.jpg" width="210" alt="Dividir: $440.00 entre cuatro"></td>
    <td align="center"><img src="src/main/resources/static/img/guia/cobrar-dividir-link.jpg" width="210" alt="Un link para todos y quién falta"></td>
  </tr>
  <tr>
    <td align="center"><b>Productos</b><br>se tocan y sale un solo código</td>
    <td align="center"><b>Dividir</b><br>total, personas y propina</td>
    <td align="center"><b>Un link para todos</b><br>cada quien paga su parte</td>
  </tr>
</table>

Dilo así: «cobra 150 pesos por tacos» · «cobra dos cafés y un pan dulce» · «mándale un link de 300 pesos por
clases» · «divide 400 pesos entre 4 con 10 por ciento de propina contándome» · «vendí 80 pesos en efectivo
por tacos».

### Tu tienda en un código

Un código impreso en el puesto (o uno por mesa). El cliente lo escanea, elige, paga y se queda con su número
de pedido; el negocio ve la fila y avisa cuando está listo.

<table>
  <tr>
    <td align="center"><img src="src/main/resources/static/img/guia/negocio-tienda.jpg" width="190" alt="El código de la tienda"></td>
    <td align="center"><img src="src/main/resources/static/img/guia/cliente-tienda.jpg" width="190" alt="La tienda en el teléfono del cliente, Mesa 4"></td>
    <td align="center"><img src="src/main/resources/static/img/guia/cobrar-pedidos.jpg" width="190" alt="Pedidos por entregar, con mesa y nota"></td>
    <td align="center"><img src="src/main/resources/static/img/guia/cliente-listo.jpg" width="190" alt="Tu pedido 6 está listo"></td>
  </tr>
  <tr>
    <td align="center"><b>Negocio</b><br>su código, que no vence</td>
    <td align="center"><b>Cliente</b><br>elige y paga desde su teléfono</td>
    <td align="center"><b>Negocio</b><br>pedidos pagados, con mesa y nota</td>
    <td align="center"><b>Cliente</b><br>«tu pedido está listo»</td>
  </tr>
</table>

Dilo así: «¿qué pedidos tengo?» · «el pedido 6 está listo» · «cierra la tienda».

### Cuentas: fiado, cooperacha y anticipo

<table>
  <tr>
    <td align="center"><img src="src/main/resources/static/img/guia/cuentas-fiado.jpg" width="190" alt="Fiado: te deben $125.00"></td>
    <td align="center"><img src="src/main/resources/static/img/guia/cliente-debe.jpg" width="190" alt="La cuenta de doña Mari: paga todo o abona"></td>
    <td align="center"><img src="src/main/resources/static/img/guia/cuentas-cooperacha.jpg" width="190" alt="Cooperacha: $750.00 de $1,500.00"></td>
    <td align="center"><img src="src/main/resources/static/img/guia/cliente-coopera.jpg" width="190" alt="Página de la cooperacha para aportar"></td>
  </tr>
  <tr>
    <td align="center"><b>Fiado</b><br>quién debe y cuánto</td>
    <td align="center"><b>Quien debe</b><br>ve su cuenta y paga o abona</td>
    <td align="center"><b>Cooperacha</b><br>cuánto va y quién aportó</td>
    <td align="center"><b>Quien coopera</b><br>elige con cuánto le entra</td>
  </tr>
</table>

Dilo así: «apúntale 80 pesos a doña Mari» · «doña Mari me abonó 10» · «mándale su cuenta a doña Mari» ·
«junta 1,500 pesos para el regalo de Ana» · «abre un anticipo de 100 pesos para corte de cabello».

### Negocio: vendedores, sellos y ventas

<table>
  <tr>
    <td align="center"><img src="src/main/resources/static/img/guia/negocio-vendedores.jpg" width="190" alt="Vendedores: Luis y su código"></td>
    <td align="center"><img src="src/main/resources/static/img/guia/vendedor.jpg" width="190" alt="La pantalla del vendedor: te pagaron $90.00"></td>
    <td align="center"><img src="src/main/resources/static/img/guia/negocio-sellos.jpg" width="190" alt="Sellos: tres sellos, un café gratis"></td>
    <td align="center"><img src="src/main/resources/static/img/guia/negocio-ventas.jpg" width="190" alt="Ventas de hoy por concepto"></td>
  </tr>
  <tr>
    <td align="center"><b>Un código por vendedor</b><br>y cuánto lleva cada quien</td>
    <td align="center"><b>Su pantalla</b><br>«te pagaron», al momento</td>
    <td align="center"><b>Sellos</b><br>cliente frecuente</td>
    <td align="center"><b>Ventas</b><br>corte del día y hoja para Excel</td>
  </tr>
</table>

Dilo así: «¿cuánto vendí hoy?» · «cierra el día» · «¿cuánto llevo en efectivo?» · «ventas por vendedor».

### Enviar con tu voz y Ajustes

<table>
  <tr>
    <td align="center"><img src="src/main/resources/static/img/guia/enviar.jpg" width="190" alt="Enviar: el asistente saluda con el saldo"></td>
    <td align="center"><img src="src/main/resources/static/img/guia/enviar-confirma.jpg" width="190" alt="Confirma con tu voz: confirmo, código 6 7 1 9"></td>
    <td align="center"><img src="src/main/resources/static/img/guia/ajustes.jpg" width="190" alt="Ajustes"></td>
  </tr>
  <tr>
    <td align="center"><b>Enviar</b><br>le hablas como a una persona</td>
    <td align="center"><b>Confirmar</b><br>tu voz y un código de un solo uso</td>
    <td align="center"><b>Ajustes</b><br>cuenta, voz, inicio, mostrador</td>
  </tr>
</table>

Dilo así: «¿cuál es mi saldo?» · «transfiere 250 pesos a Juan Pérez» · «mándale 100 pesos a mamá».

---

## Arquitectura

Cada pieza está detrás de una interfaz y se prueba por separado. Código en `src/main/java/mx/vozpagos/`.

| Paquete | Qué hace |
|---|---|
| `ai/` | **`ClaudeIntentInterpreter`**: entiende la frase con Claude y devuelve una intención estructurada. Solo propone (ver «IA que entiende»). |
| `dialog/` | **Motor de diálogo**: máquina de estados determinista sobre texto en español. Intenciones: saldo, transferir, cobrar, confirmar, cancelar, ayuda. Pide los datos que falten, valida el contacto (no encontrado / ambiguo), lee la operación y pasa a "esperando confirmación por voz". **Nunca mueve dinero.** |
| `text/` | Normalización de texto y montos: dígitos y palabras ("doscientos cincuenta pesos", "dos mil pesos con cincuenta centavos", "$1,250.50"). Todo en **centavos enteros**, sin punto flotante. |
| `voice/` | **`SpeakerVerifier`** (`enroll` / `verify`). `OnnxSpeakerVerifier`: WAV 16 kHz mono → fbank log-mel de 80 bandas estilo Kaldi (código propio) → normalización de media → modelo ONNX → embedding L2 → similitud coseno contra el centroide registrado → umbral configurable. `FakeSpeakerVerifier`: determinista, para pruebas y demo, **NO seguro**. |
| `payments/` | **`PaymentGateway`** (saldo, contactos, transferir, crear cobro, estado del cobro). `InMemoryPaymentGateway`: cuentas de demostración, llaves de idempotencia, saldo insuficiente, máximo por envío y límite diario. `PeyGateway` + `PeyClient`: cobros CoDi reales con la API de Pey (ver abajo). |
| `security/` | **`FraudShield`**: pausa los envíos inusuales antes de pedir la voz (ver «Escudo anti-fraude»). **`ConfirmationService`**: único lugar que ejecuta transferencias. Operación pendiente, código de reto, vencimiento, intentos, bloqueo, segundo factor (`SecondFactor`), bitácora (`AuditLog`). |
| `api/` | API HTTP. |
| `config/` | Armado de piezas según `application.properties`. |
| `resources/static/` | Interfaz web sin paso de compilación (módulos ES nativos), ver abajo. |

### Interfaz (`src/main/resources/static/`)

| Archivo | Responsabilidad |
|---|---|
| `index.html` | Estructura: saldo, las cuatro secciones (Enviar, Cobrar, Cuentas, Negocio), reto de voz, terminal, hojas de registro de voz y de ajustes. |
| `css/app.css` | Diseño «tinta y limón»: lienzo color hueso, tinta casi negra y un solo acento, el limón, que es de la voz. El ticket del cobro es la pieza más oscura para que el QR resalte. |
| `guia.html`, `css/guia.css`, `js/guia.js` | La guía de uso: página fija, sin llamadas al servidor, con una foto de cada pantalla (`img/guia/`), pasos y frases de ejemplo. La abre el botón «?» en el capítulo de la sección actual. |
| `conoce.html`, `css/conoce.css`, `js/conoce.js` | La presentación del producto: lo primero que ve quien todavía no entra. Portada con una consola para decir o escribir una frase y ver el ticket de muestra (se calcula en el navegador, no toca la API), y escenas que avanzan con el scroll: los tres tiempos del cobro, la tira del día a día y el principio «la IA propone, las reglas deciden, tu voz autoriza». Con «reducir movimiento» activado no hay animaciones y la tira se desliza a mano. |
| `entrar.html`, `css/entrar.css`, `js/entrar.js` | Entrar y crear cuenta, con validación junto a cada campo (el servidor las repite todas). |
| `js/account.js` | La cuenta en la app: a dónde mandar a quien no ha entrado (presentación la primera vez, «Entrar» después) y cerrar sesión. |
| `js/main.js` | Arranque y orquestación: sesión, conversación, micrófono, pestañas. |
| `js/api.js` | Único cliente HTTP del backend (errores como `ApiError` con mensaje en español). |
| `js/audio.js` | Micrófono → WAV PCM 16 kHz mono + nivel de audio en vivo. |
| `js/speech.js` | Reconocimiento y síntesis de voz es-MX (Web Speech API), silencio opcional. |
| `js/rosette.js` | Roseta guilloché en SVG (hipotrocoides) que late con la voz. |
| `js/format.js` | Dinero en centavos enteros, cuentas regresivas. |
| `js/views/challenge.js` | Tarjeta "confirma con tu voz": frase con código, tiempo restante, intentos. |
| `js/views/enroll.js` | Registro de voz con consentimiento explícito y 3 muestras. |
| `js/views/terminal.js` | Modo terminal punto de venta: teclado numérico, ticket del cobro, aviso de pago. |
| `js/views/settings.js` | Ajustes, una fila por cosa: la cuenta (y cerrar sesión), el registro de voz, dónde recibes (solo con cobros reales), en qué sección abre la app, el modo mostrador e instalarla, más una línea con qué es real y qué no. |
| `js/views/bank.js` | «Dónde recibes»: el formulario de la cuenta bancaria (titular y CLABE, con su dígito verificador) y en qué va su alta para CoDi. |

**Cómo está repartida la pantalla.** Cada sección tiene pocas pestañas, para que quepan sin deslizar:

| Sección | Para qué | Pestañas |
|---|---|---|
| **Enviar** | Mandar dinero hablando; solo la voz registrada lo autoriza. | — |
| **Cobrar** | Lo del momento, con el cliente enfrente. Arriba, los pedidos por entregar. | Monto · Productos · Dividir |
| **Cuentas** | Lo que queda abierto. | Fiado · Cooperacha · Anticipo |
| **Negocio** | La tienda y cómo va. | Tienda (código, abrir y cerrar, mesas) · Vendedores · Sellos · Ventas (reportes, preguntas de la caja, Excel) |
| **Ajustes** (engrane) | Lo que se configura una vez. | Cuenta y cerrar sesión, registro de voz, sección de inicio, modo mostrador, instalar la app (solo si se puede) y una línea de estado. Silenciar y la guía no se repiten ahí: ya tienen su botón arriba |
| **Ayuda** («?») | Cómo se usa lo que estás viendo. | Abre `guia.html` en el capítulo de la sección actual |

Un cobro siempre se enseña en Cobrar, se haya generado donde se haya generado (por ejemplo, desde Fiado), y
un reporte («¿cuánto vendí hoy?») siempre abre en Negocio → Ventas. Silenciar la voz y la sección de inicio
se recuerdan en el equipo (`localStorage`).

Si el servidor está corriendo y cambias archivos de `static/`, corre `mvn resources:resources` (o reinicia)
para que se sirva la versión nueva.

### API

| Método y ruta | Uso |
|---|---|
| `GET /api/status` | modo de voz, pasarela, si hay voz registrada, intérprete (`claude` / `reglas`) |
| `POST /api/sessions` | inicia sesión; devuelve el saludo con el saldo |
| `POST /api/sessions/{id}/utterances` `{ "text": "..." }` | una frase del usuario |
| `POST /api/sessions/{id}/confirmations` (multipart: `operationId`, `transcript`, `audio`) | audio de confirmación de la operación pendiente |
| `POST /api/enrollment` (multipart: `audio` ×3–5, `consent=true`) | registrar la voz |
| `DELETE /api/enrollment` | borrar la huella (solo si `vozpagos.enrollment.allow-overwrite=true`) |
| `POST /api/sessions/{id}/charges` `{ "amountCentavos": 15000, "concept": "tacos" }` | crear cobro |
| `GET /api/sessions/{id}/charges/{chargeId}` | estado del cobro |
| `POST /api/sessions/{id}/charges/{chargeId}/simulate-payment` | solo con la pasarela de demostración |

Configuración: `src/main/resources/application.properties` (límites, vigencia, intentos, umbral, modo).

---

## IA que entiende (Groq y Claude)

El motor ya no depende solo de expresiones regulares. Un modelo de lenguaje entiende la frase en contexto y la
convierte en una intención estructurada (JSON validado contra un esquema). Se prueba en orden: **Groq** primero
(`openai/gpt-oss-120b`, muy rápido), **Claude** después y las **reglas** al final. Abajo, «Claude» vale para ambos:
reciben lo mismo y tienen los mismos límites. Sigue la regla de la marca:
**la IA propone, las reglas deciden, tu voz autoriza.**

| Dices | Qué entiende | Quién pone el dato |
|---|---|---|
| «Pásale lo mismo que la otra vez a mi mamá» | enviar a María Hernández, repetir monto | el **historial** (el modelo no ve montos pasados) |
| «Repite el último envío» | mismo contacto y monto del último envío | el historial |
| «Mejor que sean 300» (con el sello en pantalla) | corrige el monto | cancela el reto y crea uno nuevo |
| «Al de la García» (cuando hay dos Juan) | elige a Juan García | la lista de candidatos |
| «Cóbrale 150 de los tacos» / «ándale» | cobro de $150.00 por tacos / sí | la persona |

**Lo que Claude recibe:** la frase, el paso de la conversación, los últimos 6 turnos y los nombres y alias
de los contactos. **No recibe:** saldo, números de cuenta, montos del historial, códigos de confirmación ni
audio. Las respuestas con el saldo no entran al historial y el código se reemplaza por «(código de confirmación)».

**Lo que Claude no puede hacer:** nada. Su respuesta pasa por las mismas reglas que una frase entendida por
regex (el contacto debe existir, máximo por envío, saldo, límite diario, bloqueo) y todo envío termina en la
confirmación por voz. Un contacto inventado se rechaza, igual que un monto fuera de límite.

**Respaldo:** si Claude falla, tarda más de `vozpagos.ai.timeout-seconds` o responde algo fuera del esquema,
contesta el parser de reglas. «Cancelar» nunca espera a la IA. Si la llave es inválida (HTTP 401/403), la IA
se apaga hasta reiniciar para no agregar espera en cada frase. En la conversación, las respuestas que entendió
Claude dicen «Entendido con IA».

**Configurarlo** (`application.properties`):

```
vozpagos.ai.mode=groq,claude   # orden de preferencia; «reglas» para no usar la red
vozpagos.ai.groq.model=openai/gpt-oss-120b
vozpagos.ai.model=claude-opus-5-5
vozpagos.ai.effort=low
vozpagos.ai.timeout-seconds=10
```

Las llaves van en variables de entorno antes de arrancar: `GROQ_API_KEY` y `ANTHROPIC_API_KEY`. Otra opción
es un archivo local `config/application.properties` (junto al `pom.xml`, ignorado por git) con la línea
`GROQ_API_KEY=...`; Spring lo carga solo. Nunca en el repositorio. Si falta la llave de un modelo, ese modelo
se omite.

Código: `dialog/IntentInterpreter.java` (contrato), `ai/GroqIntentInterpreter.java` (HTTP, API de chat de Groq),
`ai/ClaudeIntentInterpreter.java` (SDK oficial `com.anthropic:anthropic-java`), `DialogEngine.applyInterpretation` (cómo se aplica). Pruebas:
`AiInterpretationTest` (motor con un intérprete simulado) y `ClaudeIntentInterpreterTest` (mensaje y lectura
de la respuesta, sin red).

---

## Qué se guarda al reiniciar

El servidor guarda en disco, fuera del repositorio, lo que no debe perderse y lo recupera al arrancar:

| Archivo | Contenido | Propiedad |
|---|---|---|
| `data/agenda/libro-demo.json` | saldos, contactos, cobros, historial de envíos, lo enviado por día y las llaves de idempotencia (solo con la pasarela de demostración) | `vozpagos.gateway.file` |
| `data/agenda/cobros-recurrentes.json` | la agenda de cobros recurrentes | `vozpagos.recurring.file` |
| `data/agenda/bitacora.jsonl` | la bitácora de auditoría, un evento por línea | `vozpagos.audit.file` |
| `data/agenda/bloqueos.json` | intentos fallidos de voz y bloqueos temporales | `vozpagos.lockout.file` |
| `data/enrollments/<modo>/*.huella` | la huella de voz, cifrada | `vozpagos.voice.store.dir` |
| `data/agenda/catalogo.json` | productos y precios, y la clave de la tienda | `vozpagos.catalog.file` |
| `data/agenda/cuentas.json` | cuentas divididas por link (caducan a los 3 días) | `vozpagos.bills.file` |
| `data/agenda/fiado.json` | la libreta de fiado | `vozpagos.tabs.file` |
| `data/agenda/cooperachas.json` | cooperachas abiertas y sus aportaciones (caducan a los 14 días) y links de anticipo (60 días) | `vozpagos.pools.file` |
| `data/agenda/pedidos.json` | lo que llevaba cada venta: productos, a nombre de quién, vendedor, mesa, nota, número de pedido y si ya se avisó y se entregó (35 días) | `vozpagos.orders.file` |
| `data/agenda/vendedores.json` | los vendedores, la clave de su código y la clave de su pantalla | `vozpagos.sellers.file` |
| `data/agenda/efectivo.json` | las ventas anotadas en efectivo (35 días) | `vozpagos.cash.file` |
| `data/agenda/sellos.json` | la tarjeta de sellos del negocio y los sellos de cada tarjeta (sin datos personales) | `vozpagos.loyalty.file` |

Con cualquiera de esas propiedades vacía, esa parte queda solo en memoria.

**Libro.** Se guarda completo y junto a propósito: un historial sin su saldo, o un cobro pagado sin su
abono, dejaría cuentas que no cuadran. Tras reiniciar siguen valiendo el saldo, «¿cuánto vendí hoy?», «lo
mismo que la otra vez», el límite diario y los avisos; repetir una orden ya ejecutada no mueve dinero dos veces.

**Huella de voz.** Es un dato biométrico, así que va cifrada (AES-256-GCM):
- Se guarda solo la huella (el vector que da el modelo), nunca el audio.
- Un archivo por persona, con nombre derivado de un hash: la carpeta no dice de quién es cada huella. El
  identificador va atado al cifrado, así que una huella copiada al archivo de otra persona no abre.
- La llave vive aparte: en la variable de entorno `VOZPAGOS_VOICE_KEY` (32 bytes en base64) o, si no
  existe, en `config/voz.key`, que se crea sola la primera vez. `config/` no entra al repositorio.
- Si la llave se pierde o cambia, o el archivo se altera, la app lo trata como «sin voz registrada» y hay
  que registrarla otra vez. Cada modo (`onnx`, `fake`) tiene su carpeta: sus huellas no son intercambiables.
- Para revocar el consentimiento se borra el archivo `.huella` (o `DELETE /api/enrollment` si
  `vozpagos.enrollment.allow-overwrite=true`).
- Esto protege una copia suelta de la carpeta o un respaldo. **No** protege contra quien controla el
  servidor, que tiene huella y llave; en producción la llave va en un HSM o servicio de llaves.

**Bitácora.** Solo se anexa: nunca se reescribe ni se recorta. Al arrancar se cargan a memoria los últimos
1,000 eventos; el archivo conserva todos. No guarda audio, huellas ni transcripciones.

**Bloqueo por intentos fallidos.** Se guardan la cuenta de fallos seguidos y hasta cuándo dura el bloqueo,
en cada cambio. Así reiniciar el servidor no levanta un bloqueo ni le regala intentos nuevos a quien está
probando voces; el bloqueo termina a su hora aunque haya reinicios en medio. Si el archivo no se puede leer,
se empieza sin bloqueos y queda una advertencia en el log. Borrar el archivo con el servidor apagado levanta
el bloqueo: quien controla el servidor puede hacerlo.

**Escritura.** Todos los almacenes (libro, agenda, fiado, pedidos, bloqueos, huella…) escriben a un temporal y
lo mueven sobre el archivo bueno con `DurableFiles.replace`: el movimiento es **atómico** cuando el sistema de
archivos lo permite (y si no, se reemplaza igual), así que un apagón a media escritura deja el archivo
anterior completo o el nuevo completo, nunca uno a medias. Si el libro o la agenda no se pueden leer, se
apartan como `.ilegible` y se empieza de nuevo.

**Cuando un guardado falla.** El libro y los bloqueos no deshacen la operación (un pago ya confirmado no se
puede «des-confirmar» por un disco lleno); los demás almacenes devuelven el error a quien lo pidió, y la
huella de voz falla para que nadie crea que quedó registrada. En todos los casos lo que está en memoria deja
de coincidir con el disco, y eso ya no se queda solo en el log: la falla se anota, sale en el log como
`ERROR` una vez, y `GET /api/health` responde **503** con el nombre del archivo hasta que ese archivo se
vuelve a guardar bien (cada guardado escribe el estado completo, así que se repara solo cuando el disco
vuelve).

**Sigue sin guardarse:** las conversaciones abiertas y los envíos que esperaban confirmación. Un envío a
medio confirmar se pierde al reiniciar sin mover dinero; hay que pedirlo de nuevo.

**Límites:**
- Son archivos locales para un solo servidor: no sustituyen a la base de datos de un banco. Libro, agenda y
  bitácora van sin cifrar, y quien controla el servidor puede editar la bitácora.
- El historial de ejemplo se siembra solo la primera vez, con fechas relativas a ese día. Días después, el
  aviso «cada semana le envías 500 pesos a María…» ya no saldrá igual. Para volver a la demo original,
  apaga el servidor y borra `data/agenda/`.
- Nada se depura: el libro y la bitácora crecen con el uso.

Pruebas: `GatewayLedgerStoreTest`, `RecurringChargesStoreTest`, `EncryptedFileVoiceprintStoreTest`,
`FileAuditLogTest`, `LockoutStoreTest`, `DurableFilesTest`.

---

## Cobros recurrentes

Para lo que cobras cada cierto tiempo: clases, renta, una mensualidad.

| Dices | Qué pasa |
|---|---|
| «Cobra 300 pesos cada semana por clases de guitarra» | lo lee completo, y al decir «sí» lo programa y genera el primer cobro |
| «¿Qué cobros recurrentes tengo?» | los lista con monto, cada cuánto y cuándo toca; en Cobrar salen en una tarjeta |
| «Quita el cobro recurrente de clases» | lo quita de la agenda |
| «Genera el cobro recurrente de clases» | genera el cobro del periodo, si ya toca |

Frecuencias: cada día, cada semana, cada quincena (15 días) y cada mes. También se puede agregar a medio
cobro: «cobra 200 por clases» → «que sea cada quincena».

**Cómo avanza:** el día que toca sale el aviso «Hoy toca cobrar 300 pesos por clases de guitarra, como cada
semana. ¿Genero el cobro?»; con «sí» o el botón **Cobrar** queda el código listo. Cuando ese cobro se paga,
la agenda pasa al siguiente periodo. Si vence sin pagarse, vuelve a tocar. Los periodos atrasados no se acumulan.

**No es un cargo automático.** En CoDi cada cobro lo aprueba quien paga, desde su banco. Lo recurrente aquí
es la agenda y el aviso: la app nunca le cobra a nadie por su cuenta, y generar un cobro no mueve dinero.

**Quién entiende qué:** cada cuánto se repite lo leen reglas fijas (`RecurringCharges.Frequency`), no el
modelo; listar, quitar y generar los reconocen las reglas sin pasar por la IA.

**Límites de este corte:**
- La agenda se guarda en `data/agenda/cobros-recurrentes.json` (fuera del repositorio) en cada cambio y se
  recupera al arrancar; la ruta se cambia con `vozpagos.recurring.file` y, vacía, queda solo en memoria.
  Es un archivo local sin cifrar, para un solo servidor: en producción iría en la base de datos del banco.
- La demo siembra «clases de guitarra» solo la primera vez; si ya hay agenda guardada, la respeta. Para
  empezar de cero, borra el archivo.
- El cobro no guarda quién es el cliente: se distinguen por concepto y monto.
- Sin fecha de inicio ni de fin: el primero es hoy y sigue hasta que lo quites. Máximo 20 por cuenta.
- El aviso solo llega con la app abierta.

Pruebas: `RecurringChargesTest`.

---

## Avisos que se adelantan

La app dice primero lo que te conviene saber, sin que lo preguntes. Sale en una sola línea bajo el saldo
(con una chispa), uno a la vez, y también lo dice en voz alta cuando no hay nada en curso.

| Aviso | Cuándo sale |
|---|---|
| «Cada semana le envías 500 pesos a María Hernández y hoy toca. ¿Se los envío?» | tres envíos seguidos al mismo contacto, por el mismo monto y con el mismo intervalo (5 a 35 días); se avisa el día que toca y hasta dos días después |
| «…y hoy toca, pero te faltan 800 pesos.» | el mismo caso cuando el saldo no alcanza; no propone nada |
| «Te pagaron 150 pesos por tacos.» | un cobro se pagó durante la sesión |
| «Tu cobro de 90 pesos está por vencer y no lo han pagado.» | a un cobro le quedan 90 segundos o menos |
| «Hoy ya casi llegas a tu límite de envíos: te quedan 2,600 pesos.» | queda menos de la quinta parte del límite diario |

**Proponer no es enviar.** Si contestas «sí» (o tocas **Enviar** en la línea), la app solo dicta la orden
«Envía 500 pesos a María Hernández»: pasa por los límites, el escudo anti-fraude y la confirmación con tu
voz, igual que cualquier envío. «No» la descarta. La propuesta vale dos minutos; después, un «sí» suelto no
hace nada.

**De dónde salen los avisos:** de `dialog/Insights.java`, con reglas fijas sobre el historial, los cobros y
el saldo. El modelo de lenguaje no participa, no ve estas cifras y los avisos no entran a su contexto.
La interfaz consulta `GET /api/sessions/{id}/insight` cada 20 segundos; cada aviso se dice una sola vez por
sesión y nunca interrumpe un envío o un cobro a medias. Se apagan con `vozpagos.insights.enabled=false`.

**Límites de este corte:**
- No hay pagos programados ni recibos: «tu renta sale el 1» se deduce de envíos repetidos, no de un cargo real.
- No hay categorías de gasto, así que no existe «este mes gastaste más en comida».
- El aviso solo llega con la app abierta; no hay notificaciones.

Pruebas: `InsightsTest`.

---

## Caja que habla

El modo Cobrar también contesta preguntas del negocio, por voz, por texto o con los botones de la pestaña:

| Dices | Qué responde |
|---|---|
| «¿Cuánto vendí hoy?», «¿cómo va el changarro?» | ventas cobradas de hoy, lo que más se vendió y cuánto hay sin pagar |
| «¿Quién no me ha pagado?», «¿quién me falta por pagar?» | cobros de hoy sin pagar, con monto, concepto y hace cuánto se generaron |
| «Cierra el día», «hazme el corte» | total del día, desglose por concepto, cobros sin pagar y cobros vencidos |

La respuesta se dice en voz alta y aparece como tarjeta en la pestaña Cobrar con las mismas cifras.

**De dónde salen los números:** de `payments/DaySales.java`, que suma los cobros de la cuenta por día (hora de
México). El modelo de lenguaje solo reconoce la pregunta; nunca calcula ni ve las cifras. Solo cuentan como
venta los cobros pagados.

**Límites de este corte:**
- El cobro no guarda quién es el cliente, así que «quién» se contesta con concepto y hora, y la app lo dice.
- «Cierra el día» es un reporte: no cancela cobros ni bloquea la caja.
- Con la pasarela de demostración los cobros vencen a los 5 minutos; los cobros y el historial se guardan en disco (ver «Qué se guarda al reiniciar»).
- No hay reportes de otros días.

Pruebas: `SalesDeskTest`.

---

## Escudo anti-fraude

La huella de voz no frena la ingeniería social: quien envía sí es el titular, pero alguien lo convenció por
teléfono o mensaje. Por eso, cuando un envío se ve inusual, la app **hace una pausa antes de pedir la voz**,
explica por qué y pregunta si quiere continuar.

| Señal | Puntos | Cuándo aparece |
|---|---|---|
| Contacto nuevo con monto alto | 2 | nunca le has enviado y son $1,000.00 o más |
| Monto mucho mayor al habitual | 2 | $1,000.00 o más y al menos 3 veces tu mayor envío a ese contacto |
| Prisa | 2 | «rápido», «es urgente», «de inmediato» |
| Alguien más lo pide | 3 | «me hablaron del banco», «me lo están pidiendo», premio, amenaza, «cuenta segura» |
| Madrugada | 1 | entre las 0:00 y las 5:00, hora de México |

Con **3 puntos o más** y un monto de $500.00 o más, el envío queda en pausa. Una sola señal de 2 puntos no
interrumpe: un primer envío de $2,000.00 sin prisa pasa directo a la confirmación por voz.

**Durante la pausa:**
- «Sí, continuar» sigue hacia el reto de voz; el envío aún necesita tu voz y tu código.
- «Mejor no» cancela. No se mueve dinero.
- Si la respuesta dice que alguien más lo pide («sí, es que me hablaron del banco»), el envío se cancela
  aunque empiece con «sí», con el consejo de colgar y llamar al banco.
- Cambiar el monto o el contacto vuelve a evaluar el envío. El permiso no se hereda a otra operación.

**Reglas e IA:** el escudo es código determinista (`security/FraudShield.java`). El modelo de lenguaje puede
sumar sospecha con el campo `pressure` (entiende frases que las reglas no, como «mi hijo me escribió de un
número nuevo»), pero no puede quitar la que encontraron las reglas ni saltarse la pausa.

Cada pausa, continuación y cancelación queda en la bitácora como `FRAUD_SHIELD`, sin texto de la conversación.
Se apaga con `vozpagos.fraud.enabled=false`. Pruebas: `FraudShieldTest`.

**Límites de este corte:** los umbrales son fijos y no se calibraron con datos reales; no hay espera
obligatoria ni llamada de verificación para montos altos; y una persona decidida puede contestar «sí,
continuar». El escudo agrega fricción y un aviso, no una garantía.

---

## Seguridad: qué sí hace y qué no

**Lo que está implementado**

- Una transferencia solo se ejecuta tras una verificación de voz exitosa **ligada a esa operación**
  (id, monto y destinatario quedan fijos al crearla).
- **Reto por operación:** cada envío genera un código aleatorio de 4 dígitos que hay que decir
  ("confirmo, código 4 7 1 9"). El código de otra operación no sirve.
- La operación **vence** (90 s por defecto) y se **cancela** al tercer intento fallido.
  Tras 5 fallos de voz seguidos, las confirmaciones se bloquean 15 minutos.
- Montos por encima de `second-factor-threshold-centavos` ($3,000 por defecto) exigen un
  **segundo factor**. Solo existe el gancho (`SecondFactor`); la implementación por defecto
  **rechaza**, así que hoy esos montos no se pueden enviar.
- Idempotencia: el id de la operación es la llave en la pasarela; confirmar dos veces no paga dos veces.
- Validación de entradas: montos negativos, cero o absurdos se rechazan; máximo por envío y límite diario.
- **Bitácora de auditoría** de cada intento y su resultado. Nunca se registran audio, embeddings
  ni la transcripción.
- El servidor escucha solo en `127.0.0.1`.

**Limitaciones que hay que conocer (honestamente)**

1. **La voz sola se puede falsificar.** Una grabación o una voz clonada con IA puede engañar a un
   modelo de verificación de locutor. Este prototipo no tiene detección de ataques de presentación
   (anti-spoofing / "liveness"). No debe ser el único factor para montos relevantes.
2. **El reto anti-repetición hoy depende del navegador.** La transcripción la hace el navegador
   (Web Speech API) y el servidor la recibe como texto; el servidor **no comprueba** que el audio
   contenga realmente el código. Quien controle el cliente puede mandar una grabación vieja con el
   texto correcto. Para cerrarlo hay que transcribir en el servidor: está el gancho `SpeechTranscriber`.
3. **La cuenta es una puerta, no una identidad.** Hay inicio de sesión con correo y contraseña
   ([Cuenta e inicio de sesión](#cuenta-e-inicio-de-sesión)), pero todas las cuentas operan el mismo
   usuario de demostración y comparten una sola huella de voz. En un banco la identidad viene de la sesión
   autenticada de la app, y **registrar la voz exige autenticación fuerte previa** (si no, cualquiera con
   cuenta registra su propia voz). Aquí solo se impide sobrescribir una voz ya registrada
   (`vozpagos.enrollment.allow-overwrite=false`).
4. **El umbral (0.45) no está calibrado.** Hay que medirlo con audios reales (tasa de falsos
   aceptados vs. falsos rechazados) con el modelo y el micrófono que se usen.
5. Sesiones y operaciones pendientes viven **en memoria**: se pierden al reiniciar (la huella de voz y la bitácora sí se guardan; ver «Qué se guarda al reiniciar»).
6. El modo `fake` no verifica a nadie. Es solo para mostrar el flujo.
7. Para usarlo desde un celular se necesita HTTPS (el micrófono del navegador lo exige fuera de `localhost`).

**Datos biométricos.** La huella de voz es un dato personal sensible. Se pide consentimiento
expreso antes de registrarla y se debe poder borrar. En producción: guardar solo el embedding (no
el audio), cifrado en reposo, separado de los datos de identidad, con aviso de privacidad y
política de retención conforme a la ley mexicana de protección de datos personales. No subir
audios ni modelos al repositorio (`.gitignore` ya los excluye).

---

## Verificación de voz real (ONNX)

El modelo **no está en el repositorio** y hay que conseguirlo aparte:

1. Descarga un modelo de embeddings de locutor exportado a ONNX. El proyecto
   [WeSpeaker](https://github.com/wenet-e2e/wespeaker) publica modelos preentrenados (ResNet,
   ECAPA-TDNN, CAM++) con versión ONNX; revisa su página de modelos preentrenados y su licencia.
2. Guárdalo como `models/speaker.onnx`.
3. En `application.properties`:
   ```properties
   vozpagos.voice.mode=onnx
   vozpagos.voice.model-path=models/speaker.onnx
   vozpagos.voice.threshold=0.50
   ```

El código espera una entrada `[1, cuadros, 80]` (fbank con media normalizada) y una salida `[1, D]`,
que es el formato de exportación de WeSpeaker. Si usas otro modelo, confirma que fue entrenado con
la misma extracción (16 kHz, 80 bandas mel, ventana 25 ms / paso 10 ms, Hamming, sin dither); los
parámetros están en `voice/FbankExtractor.java`. Ya está probado con el ResNet34-LM de WeSpeaker: ver «Verificación de voz real (activa)», al final.

## CoDi con la API de Pey

Con `vozpagos.gateway=pey` la mitad «Cobrar» deja de ser demostración: cada cobro se genera en CoDi, en
producción, con la [API de Pey](https://docs.pey.mx), y la app reacciona cuando se paga.

| Qué | Cómo |
|---|---|
| Cobro con código | `POST /codi/qr`. La app muestra el **QR de CoDi** (la imagen que entrega Pey o, si ya no se tiene, dibujada de `qrString`). |
| Cobro al celular | «cóbrale 300 pesos al 55 1234 5678 por clases» → `POST /codi/pn`. Quien paga recibe la solicitud en la app de su banco. |
| Link de cobro | «mándale un link de 300 pesos por clases» → `POST /payment-link/create`. Sale una dirección para compartir por mensaje; se paga con el aviso `payment_link.status_updated`. Necesita `vozpagos.public-url`. |
| Cuenta dividida | «divide 600 pesos entre 3 por la cena» → **un solo QR** por la parte de cada quien. CoDi deja pagar el mismo código varias veces hasta que vence, y la app cuenta: «van 2 de 3». |
| Saber que pagaron | Webhook firmado en `POST /api/webhooks/pey` (`codi.qr.payment_received`, `codi.pn.payment_received`). |
| Respaldo sin URL pública | Mientras alguien mira un cobro pendiente, se consulta `GET /transaction/codi/qr/{id}` (o `/transaction/{id}`) cada `vozpagos.pey.poll-seconds`. |
| Reacción | El ticket pasa a «Pagado», el aviso «Te pagaron…» sale solo, y el pago entra a ventas del día, corte de caja y cobros recurrentes. |
| Productos y carrito | Pestaña «Productos» en «Cobrar»: se tocan los productos y sale **un solo código** por todo. Por voz: «agrega el producto café a 35 pesos», «cobra dos cafés y un pan». El total siempre se calcula con los precios guardados (`Catalog`). |
| Tienda en un código | Una página pública (`tienda.html?t=…`) a la que el cliente llega por link, QR impreso o etiqueta NFC. Elige productos o escribe un monto, agrega propina y ahí se genera su cobro de CoDi. El código de la tienda no es un cobro, así que no vence; hay uno por producto, que abre la tienda con ese producto ya elegido. |
| Cuenta por link | Pestaña «Dividir cuenta»: total, cuántos fueron, propina y «yo ya pagué». Cada persona tiene nombre y parte, y las partes se editan (si a alguien le toca menos, el resto se reparte). Sale **un link** (y su QR) para todos: `cuenta.html?c=…`. Cada quien toca su nombre, paga su parte con CoDi y todos ven quién falta. El cobro de cada parte se genera cuando esa persona va a pagar, y quien cobra oye «Te pagaron 50 pesos por cena · Ana». Por voz sigue el reparto rápido con un solo código: «divide 400 entre 4 con 10 por ciento de propina contándome». |
| Recordatorio a quien falta | En la cuenta por link, cada parte sin pagar tiene «Recordar»: arma el mensaje para esa persona («Luis, faltas tú: $130.00 de cena») con el link, y lo comparte o lo copia. Lo manda quien cobra, uno por uno y por donde quiera; la app no envía mensajes por su cuenta. |
| Pedido dictado | En la tienda pública, el cliente dice o escribe «dos cafés y una torta» y se suma a su pedido (`POST /api/store/{clave}/say`). Lo leen las mismas reglas del carrito dictado, sin modelo de lenguaje; dictar no genera ningún cobro. |
| Fiado por voz | Pestaña «Fiado»: la libreta de quién debe cuánto. «Apúntale 50 pesos a doña Mari», «¿quién me debe?», «cóbrale a doña Mari» (sale un código por todo lo que debe, con confirmación como cualquier cobro) y «doña Mari ya me pagó». Cuando el cobro se paga, la cuenta se cierra sola. |
| Cooperacha con meta | En Cuentas → Cooperacha, o «junta 1,500 pesos para el regalo de Ana». Sale un link (`coopera.html?k=…`) y su QR: cada quien pone lo que quiera con CoDi y todos ven cuánto se lleva juntado y quién aportó. |
| Pedidos por entregar | En la tienda pública, quien paga escribe a nombre de quién va el pedido. Al pagarse, recibe su **número de pedido** y al negocio le aparece la fila «Pedidos por entregar» arriba de «Cobrar» (`3 · Ana · 2 Torta · $130.00 pagado`), con el botón «Entregado». Por voz: «¿qué pedidos tengo?», «ya entregué el pedido de Ana», «pedido 2 entregado». Un pedido sin pagar nunca aparece en la fila. |
| Existencias | «Me quedan 12 tortas», «ya no hay tortas», «¿cuántas tortas me quedan?», «ya no cuentes las tortas», o el campo «Quedan» al editar el catálogo. Cada venta **pagada** descuenta (generar el cobro no). Al llegar a cero el producto sale «Agotado» y ni la tienda ni el carrito dejan pedir más de lo que hay. Sin número, no se lleva la cuenta. |
| Un código por vendedor | En Negocio → Vendedores (o «agrega al vendedor Luis»): cada quien tiene su propio QR de la tienda (`tienda.html?t=…&v=…`). El dinero llega a la misma cuenta del negocio y cada venta queda a su nombre: «¿cuánto vendió Luis hoy?», «ventas por vendedor». |
| Abonos al fiado | «Cóbrale 50 a doña Mari de su cuenta» saca un código solo por ese abono y el resto sigue apuntado; «doña Mari me abonó 10» lo anota en efectivo. En la pestaña «Fiado», cada renglón tiene «Abono» con las dos opciones. |
| Anticipo o apartado por link | En Cuentas → Anticipo, o «abre un anticipo de 100 pesos para corte de cabello». Sale un link (`aparta.html?k=…`) y su QR de **monto fijo**: quien aparta deja su nombre y una nota («sábado a las 5»), paga con CoDi y el negocio ve quién apartó. |
| Sellos de cliente frecuente | En Negocio → Sellos: cuántos sellos (2 a 20) y cuál es el premio. Cada compra pagada de un producto en la tienda suma un sello en el teléfono del cliente; al juntarlos, canjea su premio frente al negocio y la pantalla muestra la hora del canje. |
| Ventas a Excel | «Descargar hoy» y «Descargar el mes» en Negocio → Ventas (`GET /api/sessions/{id}/sales.csv?period=today|month`): una venta por renglón (las pagadas con CoDi y las anotadas en efectivo), con fecha, hora, monto, concepto, forma de cobro, vendedor, cliente, número de pedido, folio, lugar y nota. |
| Pantalla del vendedor | En Negocio → Vendedores, «Su pantalla» copia un link solo para esa persona (`vendedor.html?s=…`). Ahí ve al momento «Te pagaron $65.00 · Mesa 4 · Ana · pedido 4», su total del día y sus pedidos, y marca «Entregado» los suyos. Ya no depende de que el cliente le enseñe una captura: un pago aparece cuando la pasarela lo confirma. |
| Un código por mesa | En Negocio → Tienda, «Un código por mesa»: se escribe cuántas son (y cómo se llaman: mesa, puesto, cuarto) y sale la hoja para imprimir. Cada código es la misma tienda (`tienda.html?t=…&m=Mesa 4`) y el pedido llega marcado: «Mesa 4 · Ana · Torta». |
| «Tu pedido está listo» | En la fila de pedidos, «Listo» (o «el pedido 3 está listo») le avisa al cliente en su propia pantalla: «Pasa por tu pedido 3», con vibración. El pedido sigue en la fila hasta «Entregado». |
| Nota en el pedido | En la tienda, «¿Algo que debamos saber?» («sin cebolla», «para llevar»). Llega al negocio y al vendedor resaltada junto al pedido, y a la hoja de ventas. No viaja en el concepto del cobro. |
| Abrir y cerrar la tienda | «Cierra la tienda» / «abre la tienda», o el botón en «Tu tienda en un código». Cerrada, el código sigue abriendo y se ve el menú, pero la página dice «cerrada» y el servidor no genera cobros. No se abre sola. |
| Mandarle su cuenta a quien debe | En Cuentas → Fiado, «Mandar su cuenta» (o «mándale su cuenta a doña Mari») da un link (`debe.html?f=…`) con el mensaje listo para compartir. Quien debe ve cuánto debe y paga todo o abona con CoDi; su cuenta baja sola. La app no envía nada: lo manda el negocio, a quien quiera. |
| Ventas en efectivo | «Vendí 80 pesos en efectivo por tacos», «vendí dos tortas en efectivo», o el botón «Me pagó en efectivo: solo anótalo» en Monto y en Productos (con «Deshacer»). No genera ningún cobro; entra al corte («aparte anotaste…»), a «¿cuánto llevo en efectivo?» y a la hoja de ventas como «Efectivo». Con productos, bajan de existencias al momento. |
| Comprobante para quien paga | En la tienda, la cuenta por link y la cooperacha, quien pagó tiene «Guardar comprobante»: el mismo texto con folio y hora que recibe el negocio. Solo existe si la pasarela dice que el cobro está pagado. |
| Instalar como app | `manifest.json` e iconos: desde Chrome en Android (o «Agregar a inicio» en iPhone) SaySo queda como app en la pantalla de inicio y abre directo en «Cobrar» (`/?modo=cobrar`). No hay pase en Wallet: Apple y Google exigen cuentas de emisor que no caben en el plazo. |
| Modo mostrador | En Ajustes (el engrane), «Abrir modo mostrador»: pantalla completa que se queda a la vista del negocio. Cada pago suena, se dice en voz alta y se muestra en grande, con las ventas del día (`GET /api/sessions/{id}/counter`). Sin webhook, pregunta a Pey por los cobros pendientes más recientes. |
| Comprobante | En un cobro pagado, «Compartir comprobante» (`GET …/charges/{id}/receipt`): texto con monto, concepto, folio y hora, para mandar por mensaje. Dice que no es factura y, en demostración, que el pago fue simulado. |

Avisos en voz alta: solo se dice un pago recibido. Los demás avisos (costumbres, cobros por vencer, límite
diario) aparecen escritos bajo el saldo, sin voz.

**Lo que sigue siendo demostración.** La API de Pey solo cobra: no tiene saldo, contactos ni envíos. En modo
`pey`, «Enviar» y el saldo siguen saliendo del libro de demostración y la pantalla lo dice («Saldo de
demostración»). Un pago real no se suma a ese saldo: el dinero llega a la cuenta bancaria, que la app no ve.

### Ponerlo a andar

1. En [portal.pey.mx](https://portal.pey.mx) crea una API key. La cuenta bancaria donde recibes se puede
   registrar desde SaySo (ver [Dónde recibes](#dónde-recibes-la-cuenta-bancaria)) o en el portal.
2. Guarda las credenciales **fuera del repositorio**, en `config/application.properties` (git lo ignora) o
   como variables de entorno:

   ```properties
   vozpagos.gateway=pey
   PEY_API_KEY=...
   PEY_WEBHOOK_SECRET=whsec_...
   ```
3. En la API key configura el webhook hacia `https://<tu-dominio>/api/webhooks/pey` y copia su secreto al
   paso 2. El servidor escucha solo en `127.0.0.1`: para recibir avisos hace falta HTTPS público (un proxy
   inverso o un túnel). Sin eso la app funciona igual con la consulta de respaldo.
4. Prueba con un cobro de $0.01: «cobra un centavo por prueba», paga el QR desde la app de tu banco y el
   ticket debe pasar a «Pagado».

### Dónde recibes: la cuenta bancaria

Pey no deja cobrar hasta que haya una cuenta bancaria dada de alta para CoDi («API key does not have CoDi
enabled»). SaySo hace ese trámite: con cobros reales, al entrar pide la cuenta una vez (y queda en
**Ajustes → Dónde recibes**).

1. La persona escribe si la cuenta es de una persona o de un negocio, el nombre del titular y la CLABE. La
   página revisa el dígito verificador y dice de qué banco es antes de mandar nada.
2. El servidor la registra en Pey (`POST /bank-account`) y la deja **en trámite**: Pey la da de alta ante
   Banxico y eso tarda **hasta 5 días hábiles**.
3. Mientras está en trámite, SaySo le pregunta a Pey a lo más una vez por minuto cuando alguien tiene la app
   abierta (`GET /bank-account/{id}`) y atiende el aviso firmado `bank.account.updated`.
4. Ya **activa**, cada cobro nuevo lleva su `bankAccountId`. Si se registra otra cuenta, la anterior sigue
   recibiendo hasta que la nueva termine su alta.
5. Con más de una cuenta activa, el negocio **elige cuál recibe** («Recibir aquí»). Recibe la elegida
   mientras siga activa; si nadie ha elegido, la activa más nueva. Una cuenta que se activa después de esa
   decisión **no se queda con los cobros por su cuenta**: la app lo avisa en Cobrar y pregunta. Sirve para
   probar con otra cuenta mientras la propia termina su alta y volver a la propia con un toque.

| Qué | Cómo |
|---|---|
| Ver en qué va | `GET /api/receiving-account` → `{available, canEdit, passwordRequired, state, account}` |
| Registrar | `POST /api/receiving-account {holder, clabe, entity, password}` |
| Elegir cuál recibe | `POST /api/receiving-account/choice {id, password}` (solo una cuenta activa del negocio) |
| Estado en una palabra | `/api/status` → `receiving`: `none`, `pending`, `active` o `error` (`null` en demostración) |

- **La CLABE no se guarda.** Pasa por el servidor una vez, camino a Pey. En `data/agenda/cuenta-cobro.json`
  quedan el identificador que da Pey, el titular, el banco y los últimos cuatro dígitos. No se escribe en el
  log ni en la bitácora, no se devuelve en ninguna respuesta y el formulario se vacía al cerrar. Tampoco pasa
  por la conversación ni por la IA: es un formulario aparte.
- **Solo la cuenta que abrió el negocio** (la primera que se creó) puede registrar una cuenta o elegir cuál recibe, y
  tiene que volver a escribir su contraseña: una sesión abierta en un teléfono prestado no alcanza para
  cambiar a dónde llega el dinero. Cinco contraseñas equivocadas lo pausan cinco minutos; tres registros por
  hora como máximo.
- `vozpagos.pey.bank-account-id`, si se define, manda sobre la cuenta registrada desde la app.

Pruebas: `ReceivingAccountsTest`, `ReceivingAccountApiTest`. **Sin probar:** contra la API real de Pey (el
registro, el paso a activa y un cobro con esa cuenta); todo está probado contra `FakePey`. El titular debe
coincidir con el del banco y el banco debe recibir CoDi: eso lo decide Pey, no la app.

### Decisiones de seguridad

- **La llave nunca sale del servidor**: no va al navegador, al log ni a los mensajes de error.
- **El webhook no confía en nada**: verifica la firma Standard Webhooks (HMAC-SHA256 de
  `id.timestamp.cuerpo`, comparada en tiempo constante) sobre los bytes tal como llegaron, y rechaza avisos
  con más de 5 minutos de diferencia. Sin secreto configurado, rechaza todo.
- **Un pago cuenta una vez**: los avisos se deduplican por `transactionId`, también después de reiniciar.
  Un segundo pago del mismo QR (CoDi lo permite hasta que vence) se anota como otra venta. Por eso el código
  deja de mostrarse en cuanto el cobro se paga.
- **Un pago que llega tarde cuenta**: si el aviso llega cuando el cobro ya venció aquí, se marca pagado.
- **El celular no se guarda ni lo ve la IA**: lo leen las reglas, se retira de la frase antes de que llegue
  al intérprete o al historial, se lee en voz alta antes de cobrar y en el libro solo queda su terminación.
  Los cobros recurrentes salen siempre con código, para no guardar el celular de nadie.
- **El modelo sigue sin tocar dinero**: propone monto y concepto; las reglas validan y el cobro solo se
  genera después del «sí».

**Sin probar todavía:** todo lo anterior está probado contra un servidor local que imita la API
(`FakePey`) y la firma contra el vector de ejemplo de Standard Webhooks. Falta el cobro real de $0.01 con una
llave de producción.

### La tienda pública y sus límites

La tienda no pide el código de acceso (`/api/store/**`), así que solo puede hacer una cosa: generar un
cobro **a favor del negocio**.

- La página manda productos y cantidades, nunca precios. Montos, propina (0 a 30 %) y topes se validan en
  el servidor.
- Con la clave de la tienda solo se consultan los pedidos que nacieron en ella; no se ven ventas, saldo ni
  otros cobros.
- Hay freno de pedidos: 8 por dirección cada 5 minutos y 240 por hora en total (`vozpagos.public.per-address`,
  `vozpagos.public.per-hour`). Sacar una tarjeta de sellos cuenta para el mismo freno.
- En un teléfono, y si hay `vozpagos.public-url`, el pedido sale como link de pago de Pey (no se puede
  escanear la propia pantalla); en otro caso, como código QR.
- La etiqueta NFC se graba desde Chrome en Android (Web NFC) y guarda solo la dirección de la tienda.
- En demostración, la página deja «simular mi pago» para enseñar el recorrido completo sin dinero.

La cuenta por link (`/api/bill/**`) sigue las mismas reglas: con el link solo se ve esa cuenta y se genera
el cobro de una de sus partes, por el monto que fijó quien la armó. Nadie puede marcarse como «ya pagué»:
una parte está pagada cuando la pasarela lo dice. Las cuentas caducan a los tres días.

La cooperacha (`/api/pool/**`) también: con el link solo se ve esa cooperacha (meta, avance y los nombres
que cada quien quiso poner) y se genera una aportación a favor de quien la abrió, entre $0.01 y el tope por
cobro. Una aportación cuenta cuando la pasarela la da por pagada. Admite hasta 200 aportaciones y caduca a
los 14 días; quien la abrió puede cerrarla antes.

La pantalla del vendedor (`/api/seller/**`) y la cuenta de fiado por link (`/api/tab/**`) tampoco piden el
código de acceso, y siguen la misma idea: cada link enseña una sola cosa y nada se marca como pagado desde
la página.

- **Pantalla del vendedor.** Se entra con una clave de 24 caracteres, distinta de la que va en su código de
  la tienda (esa es pública: va impresa). Con ella se ven solo sus ventas de hoy y sus pedidos sin pagar de
  los últimos 20 minutos, y se marcan entregados sus propios pedidos. No se ve el saldo, ni las ventas de
  otros, ni se genera ningún cobro. Al dar de baja al vendedor, su pantalla deja de existir. Quien tenga el
  link ve esas ventas: es para mandárselo solo a esa persona.
- **Cuenta de fiado por link.** Con el link se ve el nombre que el negocio apuntó y lo que debe, nada más.
  El cobro es a favor del negocio, nunca por más de lo que debe, y solo hay uno esperando pago a la vez
  (para pagar otro monto hay que esperar a que venza). Una cuenta ya saldada dice «ya quedó saldada».
  Generar el cobro pasa por el mismo freno que la tienda.

### Fiado: lo que hace y lo que no

- La libreta completa solo la ve el negocio. Una cuenta tiene link solo si el negocio lo pidió con «Mandar
  su cuenta»; ese link enseña esa cuenta y ninguna otra.
- La app no envía mensajes ni recordatorios: el negocio comparte el link, uno por uno, por donde quiera.
- Apuntar una deuda no mueve dinero, así que no pide confirmación. Cobrarla sí: se lee completa y se
  confirma como cualquier cobro.
- «Apúntale dos refrescos a Luis» no se apunta como dos pesos: si la frase no es un monto, la app pregunta
  cuánto.
- La cuenta baja cuando el cobro se paga, por el monto de ese cobro. Lo que se apunte después queda debiendo.
- «Ya pagó» (en efectivo) cierra la cuenta a mano y pide un segundo toque.
- Las frases de fiado y de cooperacha las leen solo las reglas (`SideBooks`); el nombre de la persona no se
  manda a ningún modelo de lenguaje.

### Vender todos los días: lo que hace y lo que no

- **Liquidar al leer.** Nada pasa al generar un cobro. Cuando la app consulta, pregunta a la pasarela y lo
  pagado descuenta existencias, da su sello y entra a la fila de pedidos, una sola vez (`Orders.settle`).
- **Pedidos por entregar.** Solo entran los pedidos de la tienda pública; las ventas de mostrador se
  entregan en mano. La fila guarda 24 horas. El nombre que escribe el cliente es texto libre: no es una
  identidad verificada, y por eso se entrega con el número de pedido.
- **Existencias.** Se descuentan al pagarse, así que dos personas pueden alcanzar a pedir la última pieza
  a la vez: quien pague segundo deja la cuenta en cero, no en negativo, y toca resolverlo en el mostrador.
- **Vendedores.** El código por vendedor es la misma tienda con su marca. No hay inicio de sesión por
  vendedor ni comisiones: es para saber quién vendió qué. Las ventas hechas desde la pantalla del negocio
  no llevan vendedor. Máximo 20. Su pantalla es un link con clave, no una cuenta.
- **Mesas.** El nombre de la mesa viaja en el código (`m=`) y es texto libre de hasta 24 caracteres: sirve
  para saber a dónde va el pedido, no para cobrar distinto. Quien cambie el link a mano puede poner otra
  mesa; por eso el pedido se entrega con su número. Hasta 40 códigos por hoja.
- **«Listo».** Avisa solo a quien tiene abierta la página de su pedido; la app no manda mensajes ni
  notificaciones. Si el cliente cerró la página, no se entera: para eso está el número de pedido.
- **Nota.** Hasta 60 caracteres, texto libre. La ve el negocio; no se manda a ningún modelo de lenguaje.
- **Abrir y cerrar.** Es manual: no hay horario. Cerrar no cancela los cobros que ya estaban esperando
  pago ni afecta los cobros que el negocio genera desde su pantalla.
- **Efectivo.** Es una libreta aparte: no mueve saldo, no genera cobro y no hay forma de comprobarlo, así
  que el corte lo dice aparte de lo cobrado con CoDi. Tope de $100,000 por venta. «Deshacer» regresa las
  existencias.
- **Anticipos.** El monto lo fija el negocio y el servidor ignora cualquier otro. El link no es una agenda:
  no aparta un horario ni evita que dos personas paguen el mismo día. La página pública no enseña quién
  más apartó; el nombre y la nota solo los ve el negocio. Caduca a los 60 días o cuando se cierra.
- **Sellos.** La tarjeta es una clave guardada en el navegador del teléfono: no pide nombre ni número, y
  si el cliente borra sus datos o cambia de teléfono, la pierde. Solo dan sello las compras pagadas de la
  tienda que lleven al menos un producto del catálogo. El canje se hace en el teléfono del cliente, frente
  al negocio; la app no valida que el premio se haya entregado.
- **Ventas a Excel.** Es un archivo CSV (UTF-8 con BOM), que Excel y Hojas de Google abren directo; no es
  un `.xlsx`. Lo que escribió un cliente nunca se interpreta como fórmula (`DeskController.cell`).
- Las frases de existencias, pedidos, vendedores, abonos, anticipos, efectivo y de abrir o cerrar la tienda
  las leen solo las reglas (`ShopVoice`, `SideBooks`); los nombres no se mandan a ningún modelo de lenguaje.

Pruebas: `ShopApiTest`, `CatalogAndTipTest`, `SideBooksTest`, `BooksApiTest`, `ShopVoiceTest`, `DeskApiTest`,
`StreetApiTest`.
**Sin probar:** grabar una etiqueta NFC real, las hojas impresas (códigos y mesas), el pedido con link de
Pey, el dictado con micrófono en la tienda, la vibración del aviso de «listo», la instalación como app, abrir
el CSV en Excel y los códigos de vendedor, de mesa, de anticipo, la pantalla del vendedor y la cuenta de
fiado desde otro teléfono (necesitan teléfono, impresora, la app publicada y la llave de producción).

## Cuenta e inicio de sesión

Para usar la app hay que entrar con una cuenta. Sin sesión, `/` manda a la presentación (`conoce.html`) la
primera vez y a `entrar.html` después, y `/api/**` responde `401 {"error":…, "login":true}`.

| Qué | Cómo |
|---|---|
| Crear cuenta | `POST /api/auth/register {name, email, password[, invite]}` |
| Entrar | `POST /api/auth/login {email, password}` |
| Salir | `POST /api/auth/logout` (también en Ajustes → «Cerrar sesión») |
| Quién está dentro | `GET /api/auth/me` → `{required, inviteRequired, signedIn[, name, email]}` |

- **Validaciones** (en el servidor; la página las repite para ahorrar el viaje): nombre de 2 a 60
  caracteres; correo con forma de correo, hasta 120 caracteres, guardado en minúsculas; contraseña de 8 a 72
  caracteres, con al menos una letra y un número, distinta del correo; un correo, una sola cuenta (`409`).
  Cada error dice a qué campo corresponde (`"field":"email"`) y la página lo pinta junto a ese campo.
- **Contraseñas.** No se guardan: se guarda su derivado PBKDF2-HMAC-SHA256 (600,000 vueltas, sal propia por
  cuenta), en `data/agenda/usuarios.json` (`vozpagos.accounts.file`).
- **Sesión.** Una ficha aleatoria de 256 bits en la cookie `sayso_sesion` (`HttpOnly`, `SameSite=Lax`,
  `Secure` bajo HTTPS), válida 7 días. En el archivo se guarda su SHA-256, no la ficha, así que sobrevive a
  un reinicio sin que el archivo sirva para entrar. Salir la invalida en el servidor.
- **Intentos.** Entrar con datos equivocados responde siempre lo mismo, exista o no la cuenta, y hace el
  mismo cálculo, para que el tiempo de respuesta no delate qué correos tienen cuenta. Cinco fallos seguidos con un correo desde una dirección lo pausan cinco minutos (`429`).
- **Qué queda abierto.** La interfaz, `/api/status`, `/api/health`, `/api/auth/**`, el webhook de Pey y las
  páginas que abre quien paga o un vendedor (`/api/store|bill|pool|tab|seller/**`): el cliente nunca
  necesita cuenta.

**Lo que no hace.** Es la puerta de la app, no una separación de datos: todas las cuentas ven el mismo
negocio (un solo libro, una sola tienda, una sola huella de voz). No hay recuperación de contraseña ni
verificación del correo (la app no manda mensajes), ni cambio de contraseña desde la interfaz. Si olvidas la
tuya en tu computadora, crea otra cuenta o, con el servidor apagado, borra `data/agenda/usuarios.json`.
`vozpagos.login.required=false` apaga el inicio de sesión (así corren las demás pruebas de la API).

Pruebas: `AccountsTest`, `AuthApiTest`, `AuthInviteApiTest`. **Sin probar:** con usuarios reales, detrás de
un proxy HTTPS (la cookie `Secure`) y con varias personas entrando a la vez.

## Demo pública (despliegue)

Publicada tal cual, cualquiera podría crearse una cuenta y generar cobros reales o mandar solicitudes de
cobro a celulares ajenos. Por eso el despliegue público lleva además un **código de acceso**, que funciona
como código de invitación:

- Con `VOZPAGOS_ACCESS_CODE` definido, crear una cuenta pide ese código (la pantalla lo llama «código de
  invitación»). Quien ya entró con su cuenta no lo vuelve a escribir; el código solo, sin cuenta, no abre la
  app. Quedan abiertos la interfaz, `/api/status`, `/api/auth/**`, el webhook de Pey (que se protege con su
  firma) y las páginas que abre quien paga o un vendedor, cada una con su propia clave en el link:
  `/api/store/**`, `/api/bill/**`, `/api/pool/**`, `/api/tab/**` y `/api/seller/**`. Cinco códigos
  equivocados desde una dirección la pausan cinco minutos.
- Con `vozpagos.login.required=false` vuelve el comportamiento anterior: `/api/**` responde 401 hasta que el
  navegador entrega el código (`POST /api/access`).
- El código se entrega al jurado como «credenciales de prueba» (las reglas lo permiten para la Demo Pública):
  con él cada quien crea su cuenta.
- El perfil `public` (`application-public.properties`) escucha en `0.0.0.0:$PORT`, confía en los encabezados
  del proxy HTTPS y **no arranca** sin código de acceso.

Imagen Docker (el `Dockerfile` compila el proyecto y mete el modelo de voz; las credenciales nunca entran):

```
docker build -t voz-pagos .
docker run -p 8080:8080 -v voz-datos:/app/data \
  -e VOZPAGOS_ACCESS_CODE=... -e PEY_API_KEY=... -e PEY_WEBHOOK_SECRET=... \
  -e VOZPAGOS_VOICE_KEY=... -e GROQ_API_KEY=... \
  -e vozpagos.gateway=pey -e vozpagos.public-url=https://tu-dominio voz-pagos
```

`/app/data` guarda libro, bitácora, bloqueos y huellas cifradas: sin un disco montado ahí se pierden al
reiniciar. El micrófono del navegador exige HTTPS, así que la app debe quedar detrás de un proxy o túnel
HTTPS. Probado: el jar con el perfil `public` (no arranca sin código; con código responde y exige la
cookie). **Sin probar:** la construcción de la imagen (Docker no estaba encendido en esta máquina).

Pruebas: `AccessGateTest`, `AuthInviteApiTest`.

### Operación: salud, apagado, reintentos y CI

- **Revisión de salud.** `GET /api/health` no pide el código de acceso y no revela configuración. Responde
  `200 {"status":"UP",…}` mientras el servidor atiende y todo se está guardando, y `503 {"status":"DEGRADED",…}`
  si algún archivo no se puede escribir (con su nombre, desde cuándo y la clase del error). Es la dirección
  que hay que darle al «health check» de la plataforma donde se hospede.
- **Apagado ordenado.** `server.shutdown=graceful`: al detener el servidor deja de aceptar solicitudes nuevas
  y espera hasta 20 segundos a que terminen las que iban a medias (por ejemplo, un cobro que se está
  generando), en vez de cortarlas.
- **Reintentos con Pey.** Las consultas (`GET` de los pagos de un código y de una transacción) se reintentan
  hasta 3 veces, con esperas de 0.3 y 0.9 segundos, ante `429`, `5xx` o una conexión que se cae sin
  respuesta. Los `POST` que crean un cobro, una notificación o un link se intentan **una sola vez**: si la
  respuesta se pierde, repetirlo a ciegas podría crear dos cobros. Tampoco se reintenta después de agotar el
  tiempo de espera (`vozpagos.pey.timeout-seconds`), para que una consulta no tarde mucho más que antes.
- **CI.** `.github/workflows/ci.yml` corre `mvn test` en cada `push` y cada pull request (Java 21, sin llaves
  ni modelo de voz). El `Dockerfile` ya no salta las pruebas: la imagen no se construye si una falla
  (`--build-arg SKIP_TESTS=true` para saltarlas en una urgencia).

Pruebas: `PeyClientRetryTest`, `DurableFilesTest`, `HealthApiTest`. **Sin probar:** el flujo de CI en GitHub
(las pruebas solo se han corrido en Windows; el flujo corre en Linux), la construcción de la imagen con
pruebas, el apagado ordenado con solicitudes reales a medias y los reintentos contra la API real de Pey.

## Pruebas

```powershell
mvn test
```

- `dialog/DialogEngineTest`: saldo, transferir, cobrar, datos faltantes, contacto desconocido y
  ambiguo, cancelar, vencimiento, montos inválidos.
- `text/AmountParserTest`: números con palabras y dígitos.
- `payments/InMemoryPaymentGatewayTest`: saldo insuficiente, idempotencia, límites, cobros.
- `security/ConfirmationServiceTest`: voz incorrecta, código incorrecto, vencimiento, límite de
  intentos, bloqueo, segundo factor, doble confirmación, auditoría.
- `voice/AudioPipelineTest`: WAV, FFT, fbank y verificador falso.
- `api/ApiSmokeTest`: arranca la aplicación y recorre lo básico de la API.
- `accounts/AccountsTest`, `api/AuthApiTest`, `api/AuthInviteApiTest`: cuentas, validaciones, sesión que
  caduca y se cierra, pausa por intentos fallidos y código de invitación.
- `payments/ReceivingAccountsTest`, `api/ReceivingAccountApiTest`: la cuenta donde se recibe: dígito
  verificador, registro, alta en trámite, a qué cuenta va cada cobro y quién puede cambiarla.

Las pruebas no leen tu `config/application.properties` (el `pom.xml` les fija de dónde sale la
configuración): aunque ahí tengas `vozpagos.gateway=pey` y tus llaves, `mvn test` nunca le habla a Pey.

## Fuera de alcance en este corte

Envíos reales (la API de Pey solo cobra), segundo factor real, transcripción en servidor, anti-spoofing,
datos separados por cuenta, recuperación de contraseña y despliegue público con HTTPS. Pruebas de la conexión con Pey: `PeyGatewayTest`,
`PeyApiTest`, `WebhookSignatureTest`, `PushChargeTest`, `LinkAndSplitTest`, `ReceiptAndCounterApiTest`.

## Carpetas

| Carpeta | Qué hay | ¿Va a git? |
|---|---|---|
| `src/main/java/mx/vozpagos/` | el backend | sí |
| `src/main/resources/static/` | la interfaz, la guía y sus fotos | sí |
| `src/test/` | las pruebas | sí |
| `scripts/` | `make-test-voices.ps1`, que genera voces sintéticas para probar el modelo | sí |
| `models/` | el modelo ONNX de voz | no (solo `.gitkeep`) |
| `config/` | llaves y ajustes locales (`application.properties`, `voz.key`) | no |
| `data/` | lo que la app guarda: ventas, fiado, pedidos, huellas de voz cifradas | no |

Ojo con el `.gitignore`: `config/`, `data/` y `models/` se ignoran **solo en la raíz** (`/config/`). Sin la
barra inicial también se ignoraría el paquete de código `src/main/java/mx/vozpagos/config/` y el proyecto no
compilaría en un clon.

## Verificación de voz real (activa)

`application.properties` ya trae `vozpagos.voice.mode=onnx`. El modelo es el ResNet34-LM de
WeSpeaker entrenado con VoxCeleb (`models/speaker.onnx`, 26 MB, no se versiona). Se descarga de
https://huggingface.co/Wespeaker/wespeaker-voxceleb-resnet34-LM (archivo `voxceleb_resnet34_LM.onnx`);
revisa su licencia antes de un uso comercial. Sin ese archivo el servidor no arranca; para la demo
sin modelo usa `vozpagos.voice.mode=fake`.

Comprobación incluida: `scripts/make-test-voices.ps1` genera audios con las voces sintéticas de
Windows en `data/tts` y la prueba `OnnxSpeakerVerifierModelTest` verifica que la misma voz puntúe más alto
que una distinta. El script también genera la voz "Raúl" (es-MX, hombre) del motor OneCore de Windows,
así que se comparan tres voces:

| Registrada \ Prueba | Raúl | Sabina | Zira |
|---|---|---|---|
| Raúl | **0.920** | 0.289 | 0.214 |
| Sabina | 0.300 | **0.896** | 0.367 |
| Zira | 0.218 | 0.388 | **0.940** |

Prueba de punta a punta desde la interfaz (micrófono simulado con esos audios, pasando por la grabación
del navegador y su remuestreo a 16 kHz): Sabina registra su voz; Raúl intenta confirmar un envío y
queda rechazado (0.260); Sabina confirma y se aprueba (0.895).

Son voces sintéticas, que puntúan más limpio que personas reales: el umbral de 0.50 todavía hay que
calibrarlo con personas y micrófonos reales (que cada integrante del equipo registre su voz y pruebe
con la de los demás).
