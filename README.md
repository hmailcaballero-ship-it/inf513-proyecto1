# HelpDesk DEDTE vía correo electrónico

**INF513 Tecnología Web — Proyecto No. 1: Sistemas vía Mail — Grupo 10SC (UAGRM, 2026-2)**
Docente: Ing. Evans Balcázar · Buzón del sistema: `grupo10sc@tecnoweb.org.bo`

Integrantes:
- Simón Pérez Mamani (219214131)
- Hamilton Lizarazu Caballero (218152027)
- Yoan Marc Rocha Ferrufino (222068604)

Mesa de ayuda del **Departamento de Educación a Distancia y Tecnologías Educativas (DEDTE)** que funciona solo con correo electrónico:

1. Cualquier persona envía, desde cualquier correo, un mensaje a `grupo10sc@tecnoweb.org.bo` con un **comando en el ASUNTO**.
2. El sistema lee el buzón cada pocos segundos por **POP3** y valida el comando.
3. Lo ejecuta contra **PostgreSQL** dentro de una transacción.
4. Responde al remitente por **SMTP** con **"Éxito"** y los datos, o con **"Error: detalle"**.

Ejemplo: `estudiante@gmail.com` envía un correo con el asunto `HELP` y recibe la lista de comandos que su rol puede usar.

Es un sistema distinto del Proyecto 2 (sistema web Laravel + React): no usa framework, ni interfaz web, ni contraseñas. La persona se identifica por su dirección de correo y la verifica con un código de 6 dígitos.

---

## 1. Formato de los comandos

```
COMANDO["parámetro1","parámetro2",...]
```

| Regla | Ejemplo |
|---|---|
| El comando va en el **asunto**; mayúsculas o minúsculas da igual | `help`, `HELP` |
| Sin parámetros, sin corchetes | `PANEL` |
| Cada parámetro entre comillas dobles, separados por comas | `VERTIC["DEDTE-000001"]` |
| Se toleran espacios en cualquier posición | `INSTIC [ "Asunto" , "Descripción" ]` |
| Comillas dentro de un valor: `\"` (y `\\` para la barra) | `RESPONDER["1","dice \"usuario no matriculado\""]` |
| Parámetro vacío `""` para omitirlo o no cambiarlo | `CLASIFICAR["DEDTE-000001","","alta"]` |
| Textos largos en el **cuerpo** del correo, dejando el parámetro en `""` | asunto `INSTIC["No puedo entrar al aula",""]` y la descripción en el cuerpo |
| Hasta 5 comandos por correo, separados por `;` | `PANEL; NOTIF` |
| UTF-8, comillas tipográficas “ ” del celular y prefijos `Re:` / `RV:` / `Fwd:` | `Re: VERTIC[“DEDTE-000001”]` |
| Si el asunto está vacío, se lee la primera línea del cuerpo | — |
| Archivos adjuntos (INSTIC y RESPONDER): hasta 5, de 5 MB cada uno | imágenes, PDF, Office, TXT, CSV, ZIP |
| El código del ticket se puede abreviar | `DEDTE-000001`, `dedte-1` o `1` |

### Validación (analizador léxico y semántico)

1. **Léxico y sintaxis** (`ParserComandos`): analizador escrito a mano, carácter por carácter. Si falla, explica el problema y la posición (comillas sin cerrar, falta `]`, paréntesis en vez de corchetes, texto sobrante, etc.).
2. **El comando existe**: se busca en la tabla `comandos`. Si no existe, sugiere el más parecido (distancia de Levenshtein): `HELPP` → «¿Quiso decir HELP?».
3. **Permiso por rol** (tabla `rol_comando`): si el rol no lo permite, responde «Acceso denegado» y lo registra como `denegado` en la bitácora.
4. **Cantidad de parámetros**: mínimo y máximo de cada comando, guardados en la tabla `comandos`.
5. **Tipos de dato** en el servidor (`Params`):
   - enteros
   - fechas `AAAA-MM-DD` estrictas (2026-13-45 se rechaza)
   - correos
   - listas de valores permitidos (`alta|media|baja`)
   - longitudes mínimas y máximas
   - código de ticket
6. **Reglas de negocio**: estado del ticket, responsable, nivel, plazos, etc.

### Respuesta

Cada correo recibe **una** respuesta HTML (más una versión de texto plano). Contiene un bloque por comando:
- **Éxito: COMANDO — título**, con los datos.
- **Error: COMANDO — detalle**.

El asunto de la respuesta es `HelpDesk DEDTE - Éxito: INSTIC` (o `Error: ...`).

---

## 2. Actores y casos de uso

| Rol | Quién es |
|---|---|
| **Público** | Cualquier remitente sin cuenta verificada: consulta la ayuda, se registra y usa la base de conocimiento |
| **Usuario** | Universitario, docente, administrativo o visitante que solicita soporte |
| **Soporte Nivel 1** | Recibe los tickets nuevos (asignación automática por menor carga). Plazo: 24 h |
| **Soporte Nivel 2** | Encargado de plataformas: recibe escalamientos y pide derivaciones externas. Plazo: 48 h |
| **Director** | Administra cuentas y catálogos, reasigna, aprueba derivaciones y obtiene reportes |

Estados del ticket:
- **Abierto**
- **En atención**
- **Pendiente de aprobación** (el plazo se pausa)
- **En espera de respuesta externa** (el plazo se pausa)
- **Resuelto** (final)
- **Cancelado** (final)

### Comandos (47)

#### General
| Sintaxis | Descripción | Roles |
|---|---|---|
| HELP  o  HELP["COMANDO"] | Muestra los comandos que usted puede usar, o el detalle de uno. | Público, Usuario, N1, N2, Director |

#### CU1 — Gestión de Usuarios
| Sintaxis | Descripción | Roles |
|---|---|---|
| REGISTRAR["nombre","perfil","identificador"] | Crea su cuenta de Usuario. Perfil: universitario, docente, administrativo o visitante. El identificador (registro universitario, código docente o de funcionario) no se pide al visitante. Recibirá un código de 6 dígitos. | Público |
| VERIFICAR["codigo"] | Activa su cuenta con el código de 6 dígitos (vence en 10 minutos, 5 intentos). | Público |
| REENVIAR | Envía un código de verificación nuevo (uno cada 60 segundos). | Público |
| MIPERFIL | Muestra los datos de su cuenta. | Usuario, N1, N2, Director |
| MODPERFIL["nombre","perfil","identificador"] | Modifica sus datos. Deje "" para no cambiar un dato. El personal del DEDTE solo cambia su nombre. | Usuario, N1, N2, Director |
| LISUSU["filtro"] | Lista usuarios. Filtro: * (todos), un rol, activos, inactivos, pendientes o un texto del nombre o correo. | Director |
| VERUSU["correo"] | Muestra la ficha de un usuario. | Director |
| INSUSU["nombre","correo","rol","perfil","identificador"] | Registra una cuenta de cualquier rol, ya verificada. Perfil e identificador solo para el rol usuario. | Director |
| MODUSU["correo","nombre","rol","perfil","identificador"] | Modifica los datos y el rol de una cuenta. Deje "" para no cambiar un dato. | Director |
| ESTUSU["correo","activo\|inactivo"] | Activa o desactiva una cuenta. Las cuentas no se eliminan. | Director |

#### CU2 — Gestión de Dashboards por Perfil
| Sintaxis | Descripción | Roles |
|---|---|---|
| PANEL | Muestra el panel (dashboard) de su rol con datos reales. | Usuario, N1, N2, Director |
| BUSCAR["texto"] | Búsqueda global: tickets que puede ver, preguntas frecuentes, comandos y usuarios (solo el Director). | Usuario, N1, N2, Director |

#### CU3 — Ticket de Soporte, Categorizar con Adjuntos y Generar Código Único
| Sintaxis | Descripción | Roles |
|---|---|---|
| INSTIC["asunto","descripcion","categoria"] | Registra un ticket y recibe su código único (DEDTE-000001). Si deja la descripción en "", se toma el texto del correo. Hasta 5 adjuntos de 5 MB. | Usuario |
| LISCAT | Lista las categorías de tickets. | Usuario, N1, N2, Director |

#### CU4 — Clasificar, Enrutar, Asignar y Establecer Prioridad
| Sintaxis | Descripción | Roles |
|---|---|---|
| CLASIFICAR["codigo","categoria","prioridad"] | Reclasifica un ticket: categoría y prioridad (alta, media o baja). | N1, N2, Director |
| ASIGNAR["codigo","correo_tecnico"] | Reasigna el ticket a otro técnico activo del mismo nivel. | Director |
| LISTEC["nivel"] | Lista los técnicos activos con su carga de tickets en curso. | Director |
| ESCALAR["codigo","diagnostico","acciones_realizadas","justificacion"] | Escala el ticket al Soporte Nivel 2 con menos carga. | N1 |
| DEVOLVER["codigo","justificacion"] | Devuelve el ticket al Soporte Nivel 1 que lo escaló. | N2 |
| INSCAT["nombre","descripcion","palabras_clave"] | Agrega una categoría (las palabras clave se usan para clasificar). | Director |
| MODCAT["id","nombre","descripcion","palabras_clave","activa(si\|no)"] | Modifica o desactiva una categoría. | Director |
| LISUNI | Lista las unidades externas. | N2, Director |
| INSUNI["nombre","descripcion","contacto","ubicacion"] | Agrega una unidad externa. | Director |
| MODUNI["id","nombre","descripcion","contacto","ubicacion","activa(si\|no)"] | Modifica o desactiva una unidad externa. | Director |

#### CU5 — Intercambiar Mensajes, Administrar Estados y Notificar Cambios
| Sintaxis | Descripción | Roles |
|---|---|---|
| RESPONDER["codigo","mensaje"] | Mensaje público en el ticket. Admite adjuntos. | Usuario, N1, N2, Director |
| NOTA["codigo","nota"] | Nota interna, visible solo para el personal. | N1, N2, Director |
| RESOLVER["codigo","solucion"] | Registra la solución y resuelve el ticket (técnico responsable). | N1, N2 |
| CANCELAR["codigo","motivo"] | Cancela un ticket Abierto o En atención. | Usuario, Director |
| DERIVDOC["codigo","correo_docente","materia","detalle"] | Envía la consulta al docente de la materia por correo; el docente responde a ese correo y su respuesta se registra sola. | N1, N2 |
| RESPDOC["codigo","respuesta"] | Registra a mano la respuesta del docente. | N1, N2 |
| DERIVAR["codigo","unidad","tipo(A\|B)","informe","justificacion"] | Solicita derivar a una unidad externa (A: técnica, B: administrativa). Requiere la aprobación del Director. | N2 |
| LISDERIV | Derivaciones pendientes de aprobación. | Director |
| REVDERIV["codigo","aprobada\|observada\|rechazada","observacion"] | Aprueba, observa o rechaza la derivación. | Director |
| RESPEXT["codigo","respuesta"] | Registra la respuesta de la unidad externa y reanuda la atención. | N2 |
| NOTIF | Últimas notificaciones (las marca como leídas). | Usuario, N1, N2, Director |

#### CU6 — Consultar, Filtrar y Explorar Histórico de Tickets
| Sintaxis | Descripción | Roles |
|---|---|---|
| LISTIC["filtro","desde","hasta","pagina"] | Lista los tickets visibles, de 15 en 15. Filtro: `*`, un estado, `en_curso`, una prioridad, `vencidos`, `sin_asignar`, `asignados`, `n1`, `n2`, una categoría o un texto. | Usuario, N1, N2, Director |
| VERTIC["codigo"] | Detalle: datos, plazo, mensajes, adjuntos y **acciones disponibles** para quien consulta. | Usuario, N1, N2, Director |
| HISTIC["codigo"] | Historial cronológico de solo inserción. | Usuario, N1, N2, Director |
| VERADJ["id"] | Envía por correo un archivo adjunto del ticket. | Usuario, N1, N2, Director |

#### CU7 — Base de Conocimiento (FAQ) para Auto-resolución
| Sintaxis | Descripción | Roles |
|---|---|---|
| FAQ["consulta"] | Asistente: responde solo con la base de conocimiento; si no encuentra respuesta, recomienda registrar un ticket. | Público, Usuario, N1, N2, Director |
| VERFAQ["id"] | Pregunta frecuente completa. | Público, Usuario, N1, N2, Director |
| LISFAQ["filtro"] | Lista las preguntas frecuentes (el personal también ve borradores). | Público, Usuario, N1, N2, Director |
| INSFAQ["pregunta","respuesta","categoria","perfil","publicar(si\|no)"] | Agrega una pregunta frecuente. | N1, N2, Director |
| MODFAQ["id","pregunta","respuesta","categoria","perfil","publicar(si\|no)"] | Modifica una pregunta frecuente. | N1, N2, Director |

#### CU8 — Reportes y Estadísticas
| Sintaxis | Descripción | Roles |
|---|---|---|
| REPORTE["desde","hasta"] | Reporte del periodo (por defecto, 30 días; máximo un año). Incluye: creados, resueltos y cancelados; tiempo promedio; cumplimiento del plazo; distribución por estado, prioridad y categoría; escalamientos y derivaciones; desempeño de cada técnico; asistente FAQ; uso por comando. | Director |
| BITACORA["filtro","desde","hasta"] | Bitácora de auditoría (éxito, fallo, denegado, por comando o por correo). | Director |

### Flujo típico (ejemplo real de prueba)

| # | Quién | Asunto del correo | Resultado |
|---|---|---|---|
| 1 | estudiante | `REGISTRAR["Juan Pérez","universitario","219012345"]` | Recibe un código de 6 dígitos |
| 2 | estudiante | `VERIFICAR["426874"]` | Cuenta activa con el rol Usuario |
| 3 | estudiante | `INSTIC["No puedo ingresar al aula virtual","El aula de Cálculo I me dice usuario no matriculado","Aulas virtuales"]` + captura adjunta | Ticket **DEDTE-000001**, asignado al N1 con menos carga; el técnico recibe un correo |
| 4 | Soporte N1 | `ESCALAR["1","No figura en la matrícula","Revisé la cuenta","Requiere permisos de Moodle"]` | Pasa al N2 con menos carga (plazo 48 h) |
| 5 | Soporte N2 | `DERIVDOC["1","docente@uagrm.edu.bo","Cálculo I","¿Puede matricularlo?"]` | El docente recibe un correo; el ticket pasa a *En espera* (plazo en pausa) |
| 6 | docente | *responde el correo* | Su respuesta se registra sola y el ticket vuelve a *En atención* |
| 7 | Soporte N2 | `RESOLVER["1","Se matriculó al estudiante"]` | Ticket resuelto; el estudiante recibe la solución por correo |
| 8 | estudiante | `HISTIC["DEDTE-000001"]` | Historial completo, de solo inserción |

---

## 3. Arquitectura

```
                 POP3 :110                                      SMTP :25
 Remitente ──► buzón grupo10sc ──► Pop3Client ──► MimeParser ──► Procesador ──► SmtpClient ──► Remitente
                                                                  │   ▲
                                              ParserComandos ◄────┘   │
                                     (léxico + sintaxis)              │
                                                                      │
              comandos / rol_comando (existe, permiso, nº de parámetros)
              Params (tipos)  ──►  Cmd* (casos de uso) ──► PostgreSQL helpdesk_mail
                                    1 transacción por comando        (Sql: solo sentencias preparadas)
```

| Paquete / clase | Responsabilidad |
|---|---|
| `Main` | Modos `escuchar` (demonio), `una-vez` (cron), `simular`, `probar`, `plazos` |
| `mail.Pop3Client` | POP3 por socket (USER, PASS, LIST, RETR, DELE, QUIT). Quita el relleno de puntos |
| `mail.MimeParser` | Cabeceras plegadas, RFC 2047 (asuntos con tildes), multipart anidado, base64, quoted-printable, charsets, adjuntos (RFC 2231), detección de respuestas automáticas |
| `mail.SmtpClient` | SMTP por socket (EHLO, AUTH LOGIN opcional, MAIL, RCPT, DATA). Mensaje MIME con texto + HTML UTF-8 y adjuntos |
| `mail.EnviadorSimulado` | Para el simulador: guarda cada correo en `salida/` (HTML y .eml) |
| `comando.ParserComandos` | Analizador léxico y sintáctico del asunto |
| `comando.Params` | Validación estricta de tipos |
| `comando.Contexto` | Conexión, remitente, rol y correos que se envían solo tras el COMMIT |
| `Procesador` | Identidad, deduplicación, límite por minuto, existencia, permiso, parámetros, transacción, bitácora, `access.log` y respuesta |
| `servicio.Flujo` | Reglas del ciclo de vida del ticket (iguales al sistema web): visibilidad, acciones por estado y rol, historial, asignación por menor carga, adjuntos, plazo |
| `servicio.Cmd*` | Un archivo por caso de uso (`CmdUsuarios` = CU1 … `CmdReportes` = CU8, más `CmdAyuda` = HELP) |
| `Vigilante` | Cada 15 min avisa por correo al técnico y al Director de los tickets que superan el plazo |
| `util.Log` | `logs/access.log` y `logs/error.log` |

Única dependencia: el driver JDBC de PostgreSQL. POP3, SMTP, MIME, `.env` y los logs están programados a mano.

### Seguridad y robustez

- **Sentencias preparadas obligatorias**: todo el SQL pasa por `db.Sql` con `PreparedStatement`. Ningún dato del correo se concatena. Se probó `LISUSU["' OR 1=1; DROP TABLE usuarios; --"]` y devuelve 0 resultados sin efecto.
- **Transacciones**:
  - Cada comando corre en su propia transacción y hace `ROLLBACK` ante cualquier error.
  - Los adjuntos ya escritos en disco se borran.
  - Las notificaciones por correo se envían solo después del `COMMIT`.
  - Las filas que se modifican se bloquean con `SELECT ... FOR UPDATE`.
- **Identidad por correo**:
  - Remitente sin cuenta, sin verificar o inactivo → rol Público.
  - Si el servidor marca el correo con `spf=fail` o `dmarc=fail` (cabecera `Authentication-Results`), también se trata como Público: así se evita la suplantación.
- **Código de verificación**: 6 dígitos, vence a los 10 min, 5 intentos y uno nuevo cada 60 s. En la base solo se guarda su **HMAC-SHA256**, y la bitácora lo registra como `******`.
- **Sin bucles de correo**: ignora sus propios correos, los rebotes (`MAILER-DAEMON`, `postmaster`), los `no-reply`, las respuestas automáticas (`Auto-Submitted`) y las listas de correo. Sus respuestas llevan `Auto-Submitted: auto-replied`.
- **Sin duplicados**: el `Message-ID` se guarda en `correos_procesados`.
  - Si el sistema se cae después de procesar un correo pero antes de borrarlo, no lo procesa dos veces.
  - Si la base de datos no responde, el correo **no** se borra del buzón y se reintenta en el siguiente ciclo.
- **Límite**: 20 comandos por minuto por remitente (`LIMITE_COMANDOS_MINUTO`).
- **Auditoría**:
  - Tabla `bitacora` de solo inserción (protegida por un trigger), con éxito, fallo o denegado de cada comando.
  - `historial_tickets` también es de solo inserción.
  - Además, `logs/access.log` y `logs/error.log` en disco.
- **Protecciones de cuentas**:
  - El Director no puede desactivarse ni cambiarse el rol a sí mismo.
  - Siempre queda un Director activo.
  - No se puede desactivar ni cambiar de rol a un técnico con tickets en curso.

---

## 4. Base de datos

El script `base_de_datos/helpdesk_mail.sql` crea el esquema **`helpdesk_mail`** (22 tablas, 2 vistas y triggers) dentro de `db_grupo10sc`. **No toca** los esquemas `public` ni `helpdesk_dedte` del sistema web.

| Grupo | Tablas |
|---|---|
| Seguridad | `roles`, `comandos`, `rol_comando` |
| Usuarios (CU1) | `perfiles`, `usuarios`, `codigos_otp` |
| Catálogos | `categorias`, `prioridades`, `estados`, `unidades_externas` |
| Tickets (CU3–CU6) | `tickets`, `mensajes`, `adjuntos`, `historial_tickets`, `escalamientos`, `derivaciones`, `derivaciones_docentes`, `notificaciones` |
| Conocimiento (CU7) | `preguntas_frecuentes`, `consultas_faq` |
| Correo y auditoría (CU8) | `correos_procesados`, `bitacora` |

- Código único: secuencia + función `fn_codigo_ticket()` → `DEDTE-000001`.
- Plazo técnico sin pausas: vista `v_tramos_ticket`, funciones `fn_horas_plazo` y `fn_limite_plazo`, y vista `v_tickets_plazo`.
- Búsqueda de texto completo en español que ignora tildes (`fn_sin_tildes` + `tsvector` con índice GIN).

---

## 5. Instalación y ejecución

Requisitos: **Java 17 o superior** y **Maven 3.8 o superior**. Debe tener acceso a la base `db_grupo10sc` y al buzón.

```bat
:: 1) Base de datos: en pgAdmin, abrir Query Tool sobre db_grupo10sc y ejecutar
::    base_de_datos/helpdesk_mail.sql
::    (antes, reemplazar CAMBIAR_CORREO_DEL_DIRECTOR por el correo real del Director)

:: 2) Configuración
copy .env.example .env
::    Completar DB_PASSWORD y POP3_PASSWORD (y APP_SECRETO con un texto aleatorio)

:: 3) Compilar → target\helpdesk-mail.jar + target\lib\
compilar.bat

:: 4) Probar conexiones a PostgreSQL, POP3 y SMTP
probar.bat

:: 5) Ejecutar el servicio (lee el buzón cada 10 s)
ejecutar.bat
```

En Linux (servidor del docente): `./compilar.sh` y `./ejecutar.sh`.

Como alternativa al demonio, se puede usar **cron**: el modo `una-vez` procesa el buzón y termina.

```cron
* * * * * cd /ruta/helpdesk-mail-grupo10sc && ./una_vez.sh >> logs/cron.log 2>&1
```

> **Importante sobre SMTP:** `mail.tecnoweb.org.bo` solo acepta enviar correos (relay) desde las IP autorizadas. Fuera de ellas responde `Relaying denied`. El sistema debe ejecutarse en el servidor del docente o en un equipo con IP autorizada. Si el servidor exige autenticación, complete `SMTP_USER` y `SMTP_PASSWORD`.

### Simulador (sin servidor de correo)

`simular.bat` procesa un correo como si hubiera llegado al buzón, usando la base de datos real. En lugar de enviar las respuestas, las guarda en `salida/`:
- `ultima_respuesta.html`, que se abre en el navegador;
- un `.eml` por cada notificación.

```bat
simular.bat juan@gmail.com
Asunto: INSTIC["No puedo ingresar al aula","","Aulas virtuales"]
Cuerpo del correo (opcional; termine con una línea que tenga solo un punto):
Desde ayer el aula de Cálculo I me dice usuario no matriculado.
.
```

Para simular un adjunto: `simular.bat juan@gmail.com --adjunto C:\ruta\captura.png`

> El asunto se escribe cuando el simulador lo pide, porque `cmd` y PowerShell quitan las comillas internas de los argumentos.

### Variables de `.env`

| Variable | Por defecto | Descripción |
|---|---|---|
| `DB_HOST` / `DB_PORT` / `DB_NAME` | mail.tecnoweb.org.bo / 5432 / db_grupo10sc | PostgreSQL |
| `DB_USER` / `DB_PASSWORD` | grupo10sc / — | Credenciales de la base |
| `DB_SCHEMA` | helpdesk_mail | Esquema |
| `POP3_HOST` / `POP3_PORT` / `POP3_USER` / `POP3_PASSWORD` | mail.tecnoweb.org.bo / 110 / grupo10sc / — | Buzón |
| `SMTP_HOST` / `SMTP_PORT` | mail.tecnoweb.org.bo / 25 | Envío |
| `SMTP_USER` / `SMTP_PASSWORD` | vacío | Solo si el servidor exige autenticación |
| `MAIL_FROM` / `MAIL_FROM_NAME` | grupo10sc@tecnoweb.org.bo / HelpDesk DEDTE | Remitente de las respuestas |
| `INTERVALO_SEGUNDOS` | 10 | Cada cuánto se lee el buzón |
| `REVISAR_PLAZOS_MINUTOS` | 15 | Avisos de plazo vencido |
| `LIMITE_COMANDOS_MINUTO` | 20 | Límite por remitente |
| `VERIFICAR_DMARC` | true | Rol Público si SPF o DMARC fallan |
| `APP_SECRETO` | — | Clave del HMAC de los códigos de verificación |
| `ADJUNTOS_DIR` / `LOGS_DIR` / `SIMULADOR_DIR` | adjuntos / logs / salida | Carpetas |

---

## 6. Estructura del proyecto

```
helpdesk-mail-grupo10sc/
├── base_de_datos/helpdesk_mail.sql   esquema, datos iniciales, comandos y permisos
├── src/main/java/bo/uagrm/helpdesk/  código fuente (27 clases)
├── pom.xml                           Maven (Java 17, driver PostgreSQL)
├── .env.example                      plantilla de configuración (sin contraseñas)
├── compilar.bat / .sh                mvn package
├── ejecutar.bat / .sh                demonio: lee el buzón cada N segundos
├── una_vez.bat / .sh                 procesa el buzón una vez (cron)
├── simular.bat                       simulador local
├── probar.bat                        prueba de conexiones
└── logs/                             access.log y error.log (se crean al ejecutar)
```

Pruebas realizadas antes de la entrega:
- 68 correos simulados, que recorren los 8 casos de uso y los casos de error.
- Una prueba de punta a punta con servidores POP3 y SMTP locales. Usó un correo con formato Gmail: asunto RFC 2047, cuerpo quoted-printable y adjunto PNG con nombre RFC 2231. También incluyó un duplicado y un rebote.
- Una base PostgreSQL 17 local.
