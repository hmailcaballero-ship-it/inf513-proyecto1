-- =====================================================================
-- HelpDesk DEDTE vía correo electrónico (Proyecto 1 - INF513, Grupo 10SC)
-- Base de datos: esquema propio "helpdesk_mail" (separado del sistema web).
--
-- Ejecutar completo en pgAdmin (Query Tool sobre db_grupo10sc) o con psql.
-- ANTES: cambie CAMBIAR_CORREO_DEL_DIRECTOR (sección 6) por el correo real del
-- Director. En el sistema vía correo cada persona se identifica por su correo.
--
-- Borra y vuelve a crear SOLO el esquema helpdesk_mail. No toca "public" ni
-- "helpdesk_dedte" (sistema web). Todo va en una transacción.
-- =====================================================================

BEGIN;

DROP SCHEMA IF EXISTS helpdesk_mail CASCADE;
CREATE SCHEMA helpdesk_mail;
SET LOCAL search_path TO helpdesk_mail;

-- =====================================================================
-- 1. SEGURIDAD: ROLES, COMANDOS Y PERMISOS (RBAC por comando)
-- =====================================================================

-- "publico" es el rol de quien escribe sin cuenta verificada; no se asigna a usuarios.
CREATE TABLE roles (
    codigo      varchar(20) PRIMARY KEY,
    nombre      varchar(60) NOT NULL UNIQUE,
    descripcion text        NOT NULL,
    asignable   boolean     NOT NULL DEFAULT true
);

CREATE TABLE comandos (
    codigo      varchar(20) PRIMARY KEY CHECK (codigo ~ '^[A-Z]+$'),
    caso_uso    varchar(3)  NOT NULL CHECK (caso_uso IN ('GEN','CU1','CU2','CU3','CU4','CU5','CU6','CU7','CU8')),
    min_params  smallint    NOT NULL CHECK (min_params >= 0),
    max_params  smallint    NOT NULL,
    sintaxis    text        NOT NULL,
    descripcion text        NOT NULL,
    ejemplo     text        NOT NULL,
    orden       smallint    NOT NULL,
    CONSTRAINT comandos_params_ck CHECK (max_params >= min_params)
);

CREATE TABLE rol_comando (
    rol     varchar(20) NOT NULL REFERENCES roles(codigo) ON DELETE CASCADE,
    comando varchar(20) NOT NULL REFERENCES comandos(codigo) ON DELETE CASCADE,
    PRIMARY KEY (rol, comando)
);

-- =====================================================================
-- 2. USUARIOS (CU1)
-- =====================================================================

-- etiqueta_identificador NULL: el perfil no pide identificador (visitante).
CREATE TABLE perfiles (
    id                     smallint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    codigo                 varchar(20) NOT NULL UNIQUE,
    nombre                 varchar(40) NOT NULL UNIQUE,
    etiqueta_identificador varchar(60),
    activo                 boolean     NOT NULL DEFAULT true
);

CREATE TABLE usuarios (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    nombre        varchar(150) NOT NULL CHECK (length(btrim(nombre)) >= 3),
    correo        varchar(254) NOT NULL CHECK (correo = lower(btrim(correo)) AND correo LIKE '%_@_%'),
    rol           varchar(20)  NOT NULL REFERENCES roles(codigo),
    perfil_id     smallint     REFERENCES perfiles(id),
    identificador varchar(50)  CHECK (identificador IS NULL OR btrim(identificador) <> ''),
    activo        boolean      NOT NULL DEFAULT true,
    verificado_en timestamptz,
    created_at    timestamptz  NOT NULL DEFAULT now(),
    updated_at    timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT usuarios_correo_uq UNIQUE (correo),
    CONSTRAINT usuarios_rol_ck CHECK (rol <> 'publico'),
    -- Solo el rol Usuario tiene perfil; el personal del DEDTE no.
    CONSTRAINT usuarios_perfil_ck CHECK ((rol = 'usuario') = (perfil_id IS NOT NULL))
);
CREATE UNIQUE INDEX usuarios_identificador_uq ON usuarios (perfil_id, lower(identificador)) WHERE identificador IS NOT NULL;
CREATE INDEX usuarios_rol_idx ON usuarios (rol, activo);

-- Código de verificación del registro: 6 dígitos, se guarda solo su hash, vence a los 10 min, 5 intentos.
CREATE TABLE codigos_otp (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    usuario_id  bigint      NOT NULL REFERENCES usuarios(id) ON DELETE CASCADE,
    codigo_hash char(64)    NOT NULL,
    expira_en   timestamptz NOT NULL,
    intentos    smallint    NOT NULL DEFAULT 0 CHECK (intentos >= 0),
    usado_en    timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT codigos_otp_expira_ck CHECK (expira_en > created_at)
);
CREATE INDEX codigos_otp_usuario_idx ON codigos_otp (usuario_id, created_at DESC);

-- =====================================================================
-- 3. CATÁLOGOS (CU3, CU4)
-- =====================================================================

CREATE TABLE categorias (
    id             smallint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    nombre         varchar(80) NOT NULL UNIQUE CHECK (length(btrim(nombre)) >= 3),
    descripcion    text,
    palabras_clave text,   -- separadas por comas; las usa la clasificación automática
    activo         boolean NOT NULL DEFAULT true
);

CREATE TABLE prioridades (
    id     smallint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    codigo varchar(10) NOT NULL UNIQUE,
    nombre varchar(20) NOT NULL UNIQUE,
    orden  smallint    NOT NULL UNIQUE
);

-- pausa_tiempo: el plazo técnico se detiene; es_final: el ticket concluyó.
CREATE TABLE estados (
    id           smallint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    codigo       varchar(30) NOT NULL UNIQUE,
    nombre       varchar(60) NOT NULL UNIQUE,
    orden        smallint    NOT NULL,
    pausa_tiempo boolean     NOT NULL DEFAULT false,
    es_final     boolean     NOT NULL DEFAULT false
);

CREATE TABLE unidades_externas (
    id          smallint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    nombre      varchar(150) NOT NULL UNIQUE CHECK (length(btrim(nombre)) >= 3),
    descripcion text,
    contacto    text,
    ubicacion   text,
    activo      boolean NOT NULL DEFAULT true
);

-- =====================================================================
-- 4. TICKETS (CU3 a CU6)
-- =====================================================================

-- Minúsculas y sin tildes: la búsqueda encuentra "contraseña" aunque se escriba "contrasena".
CREATE FUNCTION fn_sin_tildes(p text) RETURNS text
    LANGUAGE sql IMMUTABLE
    AS $$ SELECT translate(lower(coalesce(p, '')), 'áéíóúüñàèìòù', 'aeiouunaeiou') $$;

CREATE SEQUENCE ticket_codigo_seq;

-- Código único de seguimiento: DEDTE-000001, DEDTE-000002...
CREATE FUNCTION fn_codigo_ticket() RETURNS text
    LANGUAGE sql
    AS $$
  SELECT 'DEDTE-' || CASE WHEN n < 1000000 THEN lpad(n::text, 6, '0') ELSE n::text END
  FROM (SELECT nextval('helpdesk_mail.ticket_codigo_seq') AS n) s
$$;

CREATE TABLE tickets (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    codigo           varchar(20)  NOT NULL UNIQUE DEFAULT fn_codigo_ticket(),
    usuario_id       bigint       NOT NULL REFERENCES usuarios(id),
    categoria_id     smallint     REFERENCES categorias(id),
    prioridad_id     smallint     NOT NULL REFERENCES prioridades(id),
    estado_id        smallint     NOT NULL REFERENCES estados(id),
    responsable_id   bigint       REFERENCES usuarios(id),
    nivel_actual     smallint     CHECK (nivel_actual IN (1, 2)),
    asunto           varchar(200) NOT NULL CHECK (length(btrim(asunto)) BETWEEN 5 AND 200),
    descripcion      text         NOT NULL CHECK (length(btrim(descripcion)) BETWEEN 10 AND 5000),
    created_at       timestamptz  NOT NULL DEFAULT now(),
    updated_at       timestamptz  NOT NULL DEFAULT now(),
    fecha_resolucion timestamptz,
    busqueda tsvector GENERATED ALWAYS AS (
        setweight(to_tsvector('spanish'::regconfig, fn_sin_tildes(codigo)), 'A') ||
        setweight(to_tsvector('spanish'::regconfig, fn_sin_tildes(asunto)), 'A') ||
        setweight(to_tsvector('spanish'::regconfig, fn_sin_tildes(descripcion)), 'B')) STORED,
    CONSTRAINT tickets_responsable_nivel_ck CHECK ((responsable_id IS NULL) = (nivel_actual IS NULL)),
    CONSTRAINT tickets_resolucion_ck CHECK (fecha_resolucion IS NULL OR fecha_resolucion >= created_at)
);
CREATE INDEX tickets_usuario_idx ON tickets (usuario_id, created_at DESC);
CREATE INDEX tickets_responsable_idx ON tickets (responsable_id, estado_id);
CREATE INDEX tickets_estado_idx ON tickets (estado_id, prioridad_id);
CREATE INDEX tickets_busqueda_gin ON tickets USING gin (busqueda);

CREATE TABLE mensajes (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ticket_id    bigint      NOT NULL REFERENCES tickets(id),
    remitente_id bigint      NOT NULL REFERENCES usuarios(id),
    contenido    text        NOT NULL CHECK (length(btrim(contenido)) BETWEEN 2 AND 5000),
    visibilidad  varchar(10) NOT NULL DEFAULT 'publica' CHECK (visibilidad IN ('publica', 'interna')),
    created_at   timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX mensajes_ticket_idx ON mensajes (ticket_id, created_at);

-- Archivos recibidos como adjuntos del correo (máx. 5 por correo, 5 MB cada uno).
CREATE TABLE adjuntos (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ticket_id      bigint       NOT NULL REFERENCES tickets(id),
    mensaje_id     bigint       REFERENCES mensajes(id),
    usuario_id     bigint       NOT NULL REFERENCES usuarios(id),
    nombre_archivo varchar(255) NOT NULL,
    ruta           varchar(500) NOT NULL UNIQUE,
    tipo           varchar(120) NOT NULL,
    tamano         bigint       NOT NULL CHECK (tamano > 0 AND tamano <= 5242880),
    created_at     timestamptz  NOT NULL DEFAULT now()
);
CREATE INDEX adjuntos_ticket_idx ON adjuntos (ticket_id);

-- Historial de solo inserción (trigger más abajo).
CREATE TABLE historial_tickets (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ticket_id      bigint      NOT NULL REFERENCES tickets(id),
    usuario_id     bigint      REFERENCES usuarios(id),
    accion         varchar(30) NOT NULL CHECK (accion IN ('creado', 'clasificado', 'asignado', 'mensaje',
                       'nota_interna', 'escalado', 'devuelto', 'derivado_docente', 'respuesta_docente',
                       'derivacion_solicitada', 'derivacion_revisada', 'respuesta_externa', 'resuelto', 'cancelado')),
    estado_id      smallint    NOT NULL REFERENCES estados(id),
    nivel          smallint    CHECK (nivel IN (1, 2)),
    responsable_id bigint      REFERENCES usuarios(id),
    detalle        text,
    created_at     timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX historial_ticket_idx ON historial_tickets (ticket_id, created_at, id);

CREATE TABLE escalamientos (
    id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ticket_id           bigint      NOT NULL REFERENCES tickets(id),
    tipo                varchar(12) NOT NULL CHECK (tipo IN ('escalamiento', 'devolucion')),
    origen_id           bigint      NOT NULL REFERENCES usuarios(id),
    destino_id          bigint      NOT NULL REFERENCES usuarios(id),
    nivel_origen        smallint    NOT NULL CHECK (nivel_origen IN (1, 2)),
    nivel_destino       smallint    NOT NULL CHECK (nivel_destino IN (1, 2)),
    diagnostico         text,
    acciones_realizadas text,
    justificacion       text        NOT NULL CHECK (length(btrim(justificacion)) > 0),
    created_at          timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT escalamientos_direccion_ck CHECK (
        (tipo = 'escalamiento' AND nivel_origen = 1 AND nivel_destino = 2) OR
        (tipo = 'devolucion' AND nivel_origen = 2 AND nivel_destino = 1)),
    CONSTRAINT escalamientos_documentacion_ck CHECK (
        tipo <> 'escalamiento' OR (length(btrim(coalesce(diagnostico, ''))) > 0
                                   AND length(btrim(coalesce(acciones_realizadas, ''))) > 0)),
    CONSTRAINT escalamientos_distintos_ck CHECK (origen_id <> destino_id)
);
CREATE INDEX escalamientos_ticket_idx ON escalamientos (ticket_id, created_at);

-- Derivación a unidad externa: la solicita Soporte N2 y la autoriza el Director.
CREATE TABLE derivaciones (
    id                      bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ticket_id               bigint      NOT NULL REFERENCES tickets(id),
    derivacion_anterior_id  bigint      UNIQUE REFERENCES derivaciones(id),
    solicitante_id          bigint      NOT NULL REFERENCES usuarios(id),
    unidad_id               smallint    NOT NULL REFERENCES unidades_externas(id),
    director_id             bigint      REFERENCES usuarios(id),
    tipo                    char(1)     NOT NULL CHECK (tipo IN ('A', 'B')),
    informe                 text        NOT NULL,
    justificacion           text        NOT NULL,
    decision                varchar(10) NOT NULL DEFAULT 'pendiente'
                                CHECK (decision IN ('pendiente', 'aprobada', 'observada', 'rechazada')),
    observacion             text,
    respuesta_externa       text,
    fecha_solicitud         timestamptz NOT NULL DEFAULT now(),
    fecha_revision          timestamptz,
    fecha_respuesta_externa timestamptz,
    CONSTRAINT derivaciones_revision_ck CHECK (
        (decision = 'pendiente' AND director_id IS NULL AND fecha_revision IS NULL) OR
        (decision <> 'pendiente' AND director_id IS NOT NULL AND fecha_revision IS NOT NULL)),
    CONSTRAINT derivaciones_observacion_ck CHECK (decision NOT IN ('observada', 'rechazada') OR observacion IS NOT NULL),
    CONSTRAINT derivaciones_respuesta_ck CHECK (
        (respuesta_externa IS NULL AND fecha_respuesta_externa IS NULL) OR
        (tipo = 'A' AND decision = 'aprobada' AND respuesta_externa IS NOT NULL AND fecha_respuesta_externa IS NOT NULL))
);
-- Un ticket no puede tener dos derivaciones abiertas a la vez.
CREATE UNIQUE INDEX derivaciones_una_abierta_uq ON derivaciones (ticket_id)
    WHERE decision = 'pendiente' OR (decision = 'aprobada' AND tipo = 'A' AND fecha_respuesta_externa IS NULL);

-- Derivación al docente de la materia: por correo, sin aprobación (N1 o N2).
CREATE TABLE derivaciones_docentes (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ticket_id        bigint       NOT NULL REFERENCES tickets(id),
    encargado_id     bigint       NOT NULL REFERENCES usuarios(id),
    correo_docente   varchar(254) NOT NULL CHECK (correo_docente = lower(correo_docente) AND correo_docente LIKE '%_@_%'),
    materia          varchar(150) NOT NULL CHECK (length(btrim(materia)) >= 2),
    detalle          text         NOT NULL CHECK (length(btrim(detalle)) >= 10),
    enviado_en       timestamptz  NOT NULL DEFAULT now(),
    respuesta        text,
    respondido_en    timestamptz,
    origen_respuesta varchar(10)  CHECK (origen_respuesta IN ('manual', 'correo')),
    CONSTRAINT derivaciones_docentes_respuesta_ck CHECK (
        (respuesta IS NULL AND respondido_en IS NULL AND origen_respuesta IS NULL) OR
        (respuesta IS NOT NULL AND respondido_en IS NOT NULL AND origen_respuesta IS NOT NULL))
);
CREATE UNIQUE INDEX derivaciones_docentes_una_abierta_uq ON derivaciones_docentes (ticket_id) WHERE respondido_en IS NULL;

CREATE TABLE notificaciones (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    usuario_id bigint      NOT NULL REFERENCES usuarios(id),
    ticket_id  bigint      REFERENCES tickets(id),
    tipo       varchar(40) NOT NULL,
    contenido  text        NOT NULL,
    leida_en   timestamptz,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX notificaciones_usuario_idx ON notificaciones (usuario_id, created_at DESC);

-- =====================================================================
-- 5. BASE DE CONOCIMIENTO (CU7), CORREOS Y AUDITORÍA (CU8)
-- =====================================================================

CREATE TABLE preguntas_frecuentes (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    categoria_id smallint    REFERENCES categorias(id),
    perfil_id    smallint    REFERENCES perfiles(id),  -- NULL: para todos los perfiles
    pregunta     text        NOT NULL CHECK (length(btrim(pregunta)) BETWEEN 10 AND 500),
    respuesta    text        NOT NULL CHECK (length(btrim(respuesta)) BETWEEN 10 AND 10000),
    autor_id     bigint      NOT NULL REFERENCES usuarios(id),
    activo       boolean     NOT NULL DEFAULT true,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    busqueda tsvector GENERATED ALWAYS AS (
        setweight(to_tsvector('spanish'::regconfig, fn_sin_tildes(pregunta)), 'A') ||
        setweight(to_tsvector('spanish'::regconfig, fn_sin_tildes(respuesta)), 'B')) STORED
);
CREATE INDEX faq_busqueda_gin ON preguntas_frecuentes USING gin (busqueda);

-- Cada consulta al comando FAQ (asistente de auto-resolución por correo).
CREATE TABLE consultas_faq (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    usuario_id bigint       REFERENCES usuarios(id),
    correo     varchar(254) NOT NULL,
    consulta   text         NOT NULL,
    faq_id     bigint       REFERENCES preguntas_frecuentes(id),
    resultado  varchar(16)  NOT NULL CHECK (resultado IN ('respondida', 'sin_resultado', 'ticket_generado')),
    ticket_id  bigint       REFERENCES tickets(id),
    created_at timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT consultas_ticket_ck CHECK ((resultado = 'ticket_generado') = (ticket_id IS NOT NULL))
);
CREATE INDEX consultas_faq_correo_idx ON consultas_faq (correo, created_at DESC);

-- Un registro por correo leído del buzón: evita procesar dos veces el mismo correo.
CREATE TABLE correos_procesados (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    message_id   varchar(500) NOT NULL UNIQUE,
    remitente    varchar(254) NOT NULL,
    asunto       varchar(500),
    comandos     smallint     NOT NULL DEFAULT 0,
    resultado    varchar(20)  NOT NULL CHECK (resultado IN ('exito', 'error', 'ignorado', 'respuesta_docente')),
    detalle      text,
    procesado_en timestamptz  NOT NULL DEFAULT now()
);
CREATE INDEX correos_procesados_remitente_idx ON correos_procesados (remitente, procesado_en DESC);

-- Bitácora de auditoría de solo inserción: cada comando ejecutado o rechazado.
CREATE TABLE bitacora (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    usuario_id bigint       REFERENCES usuarios(id),
    correo     varchar(254) NOT NULL,
    comando    varchar(30)  NOT NULL,
    parametros text,
    resultado  varchar(10)  NOT NULL CHECK (resultado IN ('exito', 'fallo', 'denegado')),
    detalle    text,
    created_at timestamptz  NOT NULL DEFAULT now()
);
CREATE INDEX bitacora_fecha_idx ON bitacora (created_at DESC);
CREATE INDEX bitacora_correo_idx ON bitacora (correo, created_at DESC);

-- =====================================================================
-- 6. TRIGGERS, VISTA Y FUNCIONES DEL PLAZO TÉCNICO
-- =====================================================================

CREATE FUNCTION fn_registro_inmutable() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
  RAISE EXCEPTION 'La tabla % es de solo inserción', TG_TABLE_NAME USING ERRCODE = 'insufficient_privilege';
END $$;

CREATE TRIGGER trg_historial_inmutable BEFORE UPDATE OR DELETE ON historial_tickets
    FOR EACH ROW EXECUTE FUNCTION fn_registro_inmutable();
CREATE TRIGGER trg_bitacora_inmutable BEFORE UPDATE OR DELETE ON bitacora
    FOR EACH ROW EXECUTE FUNCTION fn_registro_inmutable();

CREATE FUNCTION fn_actualizar_updated_at() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
  NEW.updated_at := now();
  RETURN NEW;
END $$;

CREATE TRIGGER trg_tickets_updated BEFORE UPDATE ON tickets FOR EACH ROW EXECUTE FUNCTION fn_actualizar_updated_at();
CREATE TRIGGER trg_usuarios_updated BEFORE UPDATE ON usuarios FOR EACH ROW EXECUTE FUNCTION fn_actualizar_updated_at();
CREATE TRIGGER trg_faq_updated BEFORE UPDATE ON preguntas_frecuentes FOR EACH ROW EXECUTE FUNCTION fn_actualizar_updated_at();

-- Tramos de la vida de cada ticket por estado y nivel (base del plazo técnico sin pausas).
CREATE VIEW v_tramos_ticket AS
 SELECT h.ticket_id,
        h.estado_id,
        e.codigo AS estado,
        e.pausa_tiempo,
        e.es_final,
        (NOT e.pausa_tiempo AND NOT e.es_final) AS cuenta_tiempo,
        h.nivel,
        h.responsable_id,
        h.created_at AS inicio,
        lead(h.created_at) OVER w AS fin,
        (coalesce(lead(h.created_at) OVER w, now()) - h.created_at) AS duracion
   FROM historial_tickets h
   JOIN estados e ON e.id = h.estado_id
 WINDOW w AS (PARTITION BY h.ticket_id ORDER BY h.created_at, h.id);

-- Plazo técnico por nivel: 24 h en Nivel 1 y 48 h en Nivel 2.
CREATE FUNCTION fn_limite_plazo(p_nivel smallint) RETURNS integer
    LANGUAGE sql IMMUTABLE
    AS $$ SELECT CASE coalesce(p_nivel, 1) WHEN 2 THEN 48 ELSE 24 END $$;

-- Horas consumidas en el nivel actual del ticket, sin contar las pausas.
CREATE FUNCTION fn_horas_plazo(p_ticket bigint) RETURNS numeric
    LANGUAGE sql STABLE
    AS $$
  SELECT round(coalesce(extract(epoch FROM sum(v.duracion)
             FILTER (WHERE v.cuenta_tiempo AND coalesce(v.nivel, 1) = coalesce(t.nivel_actual, 1))), 0) / 3600, 2)
  FROM helpdesk_mail.tickets t
  LEFT JOIN helpdesk_mail.v_tramos_ticket v ON v.ticket_id = t.id
  WHERE t.id = p_ticket
  GROUP BY t.id, t.nivel_actual
$$;

-- Tickets en curso que superaron el plazo de su nivel.
CREATE VIEW v_tickets_plazo AS
 SELECT t.id,
        t.codigo,
        fn_horas_plazo(t.id) AS horas_consumidas,
        fn_limite_plazo(t.nivel_actual) AS horas_limite,
        e.pausa_tiempo AS pausado,
        (NOT e.es_final AND fn_horas_plazo(t.id) > fn_limite_plazo(t.nivel_actual)) AS vencido
   FROM tickets t
   JOIN estados e ON e.id = t.estado_id;

-- =====================================================================
-- 7. DATOS INICIALES
-- =====================================================================

INSERT INTO roles (codigo, nombre, descripcion, asignable) VALUES
  ('publico',    'Público',         'Remitente sin cuenta verificada: consulta la ayuda, se registra y usa la base de conocimiento.', false),
  ('usuario',    'Usuario',         'Universitario, docente, administrativo o visitante que solicita soporte.', true),
  ('soporte_n1', 'Soporte Nivel 1', 'Atiende los tickets asignados automáticamente y los escala al Nivel 2.', true),
  ('soporte_n2', 'Soporte Nivel 2', 'Encargado de plataformas: recibe escalamientos y solicita derivaciones externas.', true),
  ('director',   'Director',        'Administra cuentas y catálogos, supervisa tickets, autoriza derivaciones y consulta reportes.', true);

INSERT INTO perfiles (codigo, nombre, etiqueta_identificador) VALUES
  ('administrativo', 'Administrativo', 'código de funcionario'),
  ('docente',        'Docente',        'código docente'),
  ('universitario',  'Universitario',  'registro universitario'),
  ('visitante',      'Visitante',      NULL);

INSERT INTO prioridades (codigo, nombre, orden) VALUES
  ('alta', 'Alta', 1), ('media', 'Media', 2), ('baja', 'Baja', 3);

INSERT INTO estados (codigo, nombre, orden, pausa_tiempo, es_final) VALUES
  ('abierto',              'Abierto',                        1, false, false),
  ('en_atencion',          'En atención',                    2, false, false),
  ('pendiente_aprobacion', 'Pendiente de aprobación',        3, true,  false),
  ('espera_externa',       'En espera de respuesta externa', 4, true,  false),
  ('resuelto',             'Resuelto',                       5, false, true),
  ('cancelado',            'Cancelado',                      6, false, true);

INSERT INTO categorias (nombre, descripcion, palabras_clave) VALUES
  ('Plataformas educativas',
   'Plataformas y sistemas institucionales de apoyo a la enseñanza y el aprendizaje.',
   'plataforma,sistema,portal,gestor ava,credencial,contraseña,clave,usuario,cuenta,acceso,ingresar,iniciar sesion,correo institucional'),
  ('Aulas virtuales',
   'Acceso, configuración y uso de las aulas virtuales de las materias.',
   'aula,aula virtual,moodle,curso,materia,matricula,matriculado,inscrito,tarea,cuestionario,examen,foro,calificacion,nota,entrega,docente'),
  ('Servicios tecnológicos',
   'Otros servicios tecnológicos que brinda el DEDTE a la comunidad universitaria.',
   'internet,wifi,red,videoconferencia,zoom,meet,teams,equipo,computadora,impresora,software,licencia,proyector,video');

-- Unidades de ejemplo: el Director las modifica con MODUNI o agrega otras con INSUNI.
INSERT INTO unidades_externas (nombre, descripcion, contacto, ubicacion) VALUES
  ('Unidad de Tecnologías de Información (ejemplo)', 'Infraestructura, redes y cuentas institucionales.', 'Cambiar por el contacto real', 'Campus universitario'),
  ('Registro académico (ejemplo)', 'Inscripciones, matrículas y datos académicos oficiales.', 'Cambiar por el contacto real', 'Campus universitario');

-- Comandos: lo que se escribe en el ASUNTO del correo.
INSERT INTO comandos (codigo, caso_uso, min_params, max_params, sintaxis, descripcion, ejemplo, orden) VALUES
  ('HELP',       'GEN', 0, 1, 'HELP  o  HELP["COMANDO"]', 'Muestra los comandos que usted puede usar, o el detalle de uno.', 'HELP["INSTIC"]', 1),
  ('REGISTRAR',  'CU1', 2, 3, 'REGISTRAR["nombre","perfil","identificador"]', 'Crea su cuenta de Usuario. Perfil: universitario, docente, administrativo o visitante. El identificador (registro universitario, código docente o de funcionario) no se pide al visitante. Recibirá un código de 6 dígitos.', 'REGISTRAR["Juan Pérez","universitario","219012345"]', 10),
  ('VERIFICAR',  'CU1', 1, 1, 'VERIFICAR["codigo"]', 'Activa su cuenta con el código de 6 dígitos (vence en 10 minutos, 5 intentos).', 'VERIFICAR["123456"]', 11),
  ('REENVIAR',   'CU1', 0, 0, 'REENVIAR', 'Envía un código de verificación nuevo (uno cada 60 segundos).', 'REENVIAR', 12),
  ('MIPERFIL',   'CU1', 0, 0, 'MIPERFIL', 'Muestra los datos de su cuenta.', 'MIPERFIL', 13),
  ('MODPERFIL',  'CU1', 1, 3, 'MODPERFIL["nombre","perfil","identificador"]', 'Modifica sus datos. Deje "" para no cambiar un dato. El personal del DEDTE solo cambia su nombre.', 'MODPERFIL["Juan Carlos Pérez","",""]', 14),
  ('LISUSU',     'CU1', 0, 1, 'LISUSU["filtro"]', 'Lista usuarios. Filtro: * (todos), un rol (director, soporte_n1, soporte_n2, usuario), activos, inactivos, pendientes o un texto del nombre o correo.', 'LISUSU["soporte_n1"]', 15),
  ('VERUSU',     'CU1', 1, 1, 'VERUSU["correo"]', 'Muestra la ficha de un usuario.', 'VERUSU["juan@gmail.com"]', 16),
  ('INSUSU',     'CU1', 3, 5, 'INSUSU["nombre","correo","rol","perfil","identificador"]', 'Registra una cuenta de cualquier rol, ya verificada. Perfil e identificador solo para el rol usuario.', 'INSUSU["Ana Rojas","ana.rojas@gmail.com","soporte_n1"]', 17),
  ('MODUSU',     'CU1', 2, 5, 'MODUSU["correo","nombre","rol","perfil","identificador"]', 'Modifica los datos y el rol de una cuenta. Deje "" para no cambiar un dato.', 'MODUSU["ana.rojas@gmail.com","","soporte_n2"]', 18),
  ('ESTUSU',     'CU1', 2, 2, 'ESTUSU["correo","activo|inactivo"]', 'Activa o desactiva una cuenta. Las cuentas no se eliminan.', 'ESTUSU["ana.rojas@gmail.com","inactivo"]', 19),
  ('PANEL',      'CU2', 0, 0, 'PANEL', 'Muestra el panel (dashboard) de su rol con datos reales.', 'PANEL', 20),
  ('BUSCAR',     'CU2', 1, 1, 'BUSCAR["texto"]', 'Búsqueda global: tickets que puede ver, preguntas frecuentes, comandos y usuarios (solo el Director). Mínimo 2 caracteres.', 'BUSCAR["aula"]', 21),
  ('INSTIC',     'CU3', 1, 3, 'INSTIC["asunto","descripcion","categoria"]', 'Registra un ticket y recibe su código único (DEDTE-000001). Si deja la descripción en "", se toma el texto del correo. Puede adjuntar hasta 5 archivos de 5 MB.', 'INSTIC["No puedo ingresar al aula virtual","Desde ayer el aula de Cálculo I me dice usuario no matriculado","Aulas virtuales"]', 30),
  ('LISCAT',     'CU3', 0, 0, 'LISCAT', 'Lista las categorías de tickets.', 'LISCAT', 31),
  ('CLASIFICAR', 'CU4', 3, 3, 'CLASIFICAR["codigo","categoria","prioridad"]', 'Reclasifica un ticket: categoría y prioridad (alta, media o baja). Deje "" para no cambiar un dato.', 'CLASIFICAR["DEDTE-000001","Aulas virtuales","alta"]', 40),
  ('ASIGNAR',    'CU4', 2, 2, 'ASIGNAR["codigo","correo_tecnico"]', 'Reasigna el ticket a otro técnico activo del mismo nivel.', 'ASIGNAR["DEDTE-000001","ana.rojas@gmail.com"]', 41),
  ('LISTEC',     'CU4', 0, 1, 'LISTEC["nivel"]', 'Lista los técnicos activos con su carga de tickets en curso (nivel 1 o 2).', 'LISTEC["1"]', 42),
  ('ESCALAR',    'CU4', 4, 4, 'ESCALAR["codigo","diagnostico","acciones_realizadas","justificacion"]', 'Escala el ticket al Soporte Nivel 2 con menos carga.', 'ESCALAR["DEDTE-000001","El aula no figura en la matrícula","Revisé la cuenta y la inscripción","Requiere permisos de administrador de plataforma"]', 43),
  ('DEVOLVER',   'CU4', 2, 2, 'DEVOLVER["codigo","justificacion"]', 'Devuelve el ticket al Soporte Nivel 1 que lo escaló.', 'DEVOLVER["DEDTE-000001","Se corrigió la matrícula; confirmar con el estudiante"]', 44),
  ('INSCAT',     'CU4', 1, 3, 'INSCAT["nombre","descripcion","palabras_clave"]', 'Agrega una categoría. Las palabras clave (separadas por comas) se usan para clasificar los tickets.', 'INSCAT["Correo institucional","Cuentas de correo","correo,gmail,outlook"]', 45),
  ('MODCAT',     'CU4', 2, 5, 'MODCAT["id","nombre","descripcion","palabras_clave","activa(si|no)"]', 'Modifica o desactiva una categoría. Deje "" para no cambiar un dato.', 'MODCAT["3","","","","no"]', 46),
  ('LISUNI',     'CU4', 0, 0, 'LISUNI', 'Lista las unidades externas a las que se derivan tickets.', 'LISUNI', 47),
  ('INSUNI',     'CU4', 1, 4, 'INSUNI["nombre","descripcion","contacto","ubicacion"]', 'Agrega una unidad externa.', 'INSUNI["Bienestar Estudiantil","Becas y apoyo","bienestar@uagrm.edu.bo","Módulo 225"]', 48),
  ('MODUNI',     'CU4', 2, 6, 'MODUNI["id","nombre","descripcion","contacto","ubicacion","activa(si|no)"]', 'Modifica o desactiva una unidad externa. Deje "" para no cambiar un dato.', 'MODUNI["1","","","soporte.ti@uagrm.edu.bo","",""]', 49),
  ('RESPONDER',  'CU5', 1, 2, 'RESPONDER["codigo","mensaje"]', 'Envía un mensaje público en el ticket (solicitante y soporte). Si deja el mensaje en "", se toma el texto del correo. Admite adjuntos.', 'RESPONDER["DEDTE-000001","Ya probé cerrar sesión y sigue igual"]', 50),
  ('NOTA',       'CU5', 1, 2, 'NOTA["codigo","nota"]', 'Registra una nota interna, visible solo para el personal del DEDTE.', 'NOTA["DEDTE-000001","Revisar con el encargado de Moodle"]', 51),
  ('RESOLVER',   'CU5', 1, 2, 'RESOLVER["codigo","solucion"]', 'Registra la solución y resuelve el ticket (técnico responsable).', 'RESOLVER["DEDTE-000001","Se matriculó al estudiante en el aula de Cálculo I"]', 52),
  ('CANCELAR',   'CU5', 2, 2, 'CANCELAR["codigo","motivo"]', 'Cancela un ticket Abierto o En atención (solicitante o Director).', 'CANCELAR["DEDTE-000001","Ya se solucionó solo"]', 53),
  ('DERIVDOC',   'CU5', 3, 4, 'DERIVDOC["codigo","correo_docente","materia","detalle"]', 'Envía la solicitud al docente de la materia por correo. El ticket pasa a En espera de respuesta externa. El docente responde a ese correo.', 'DERIVDOC["DEDTE-000001","docente.calculo@uagrm.edu.bo","Cálculo I","El estudiante no figura en su aula; ¿puede matricularlo?"]', 54),
  ('RESPDOC',    'CU5', 1, 2, 'RESPDOC["codigo","respuesta"]', 'Registra a mano la respuesta del docente y reanuda la atención.', 'RESPDOC["DEDTE-000001","El docente ya lo matriculó"]', 55),
  ('DERIVAR',    'CU5', 5, 5, 'DERIVAR["codigo","unidad","tipo(A|B)","informe","justificacion"]', 'Solicita derivar a una unidad externa (A: técnica, B: administrativa). Requiere la aprobación del Director.', 'DERIVAR["DEDTE-000001","1","A","El servidor de correo institucional rechaza la cuenta del estudiante","Solo la unidad de TI administra las cuentas"]', 56),
  ('LISDERIV',   'CU5', 0, 0, 'LISDERIV', 'Lista las derivaciones pendientes de aprobación.', 'LISDERIV', 57),
  ('REVDERIV',   'CU5', 2, 3, 'REVDERIV["codigo","aprobada|observada|rechazada","observacion"]', 'Aprueba, observa o rechaza la derivación pendiente. La observación es obligatoria al observar o rechazar.', 'REVDERIV["DEDTE-000001","aprobada",""]', 58),
  ('RESPEXT',    'CU5', 1, 2, 'RESPEXT["codigo","respuesta"]', 'Registra la respuesta de la unidad externa (derivación técnica) y reanuda la atención.', 'RESPEXT["DEDTE-000001","TI habilitó la cuenta"]', 59),
  ('NOTIF',      'CU5', 0, 0, 'NOTIF', 'Muestra sus últimas notificaciones y las marca como leídas.', 'NOTIF', 60),
  ('LISTIC',     'CU6', 0, 4, 'LISTIC["filtro","desde","hasta","pagina"]', 'Lista sus tickets de 15 en 15. Filtro: * , un estado (abierto, en_atencion, pendiente_aprobacion, espera_externa, resuelto, cancelado, en_curso), una prioridad (alta, media, baja), vencidos, sin_asignar, asignados, n1, n2 o un texto. Fechas AAAA-MM-DD.', 'LISTIC["en_curso","2026-12-01","2026-12-31"]', 70),
  ('VERTIC',     'CU6', 1, 1, 'VERTIC["codigo"]', 'Muestra el detalle del ticket: datos, plazo, mensajes, adjuntos y las acciones disponibles.', 'VERTIC["DEDTE-000001"]', 71),
  ('HISTIC',     'CU6', 1, 1, 'HISTIC["codigo"]', 'Muestra el historial cronológico del ticket (no se puede modificar).', 'HISTIC["DEDTE-000001"]', 72),
  ('VERADJ',     'CU6', 1, 1, 'VERADJ["id"]', 'Le envía por correo un archivo adjunto del ticket.', 'VERADJ["1"]', 73),
  ('FAQ',        'CU7', 1, 1, 'FAQ["consulta"]', 'Asistente de auto-resolución: responde con la base de conocimiento. Si no encuentra respuesta, le indica cómo registrar un ticket.', 'FAQ["olvidé mi contraseña del aula virtual"]', 80),
  ('VERFAQ',     'CU7', 1, 1, 'VERFAQ["id"]', 'Muestra una pregunta frecuente completa.', 'VERFAQ["1"]', 81),
  ('LISFAQ',     'CU7', 0, 1, 'LISFAQ["filtro"]', 'Lista las preguntas frecuentes. Filtro: * , una categoría o un texto. El personal también ve borradores (filtro: borradores).', 'LISFAQ["*"]', 82),
  ('INSFAQ',     'CU7', 2, 5, 'INSFAQ["pregunta","respuesta","categoria","perfil","publicar(si|no)"]', 'Agrega una pregunta frecuente. Categoría y perfil opcionales ("" = general).', 'INSFAQ["¿Cómo cambio mi contraseña?","Ingrese a su perfil y elija Cambiar contraseña.","Plataformas educativas","","si"]', 83),
  ('MODFAQ',     'CU7', 2, 6, 'MODFAQ["id","pregunta","respuesta","categoria","perfil","publicar(si|no)"]', 'Modifica una pregunta frecuente. Deje "" para no cambiar un dato; escriba ninguna para quitar la categoría o el perfil.', 'MODFAQ["1","","","","","no"]', 84),
  ('REPORTE',    'CU8', 0, 2, 'REPORTE["desde","hasta"]', 'Reporte y estadísticas del periodo (por defecto, los últimos 30 días; máximo un año). Fechas AAAA-MM-DD.', 'REPORTE["2026-12-01","2026-12-31"]', 90),
  ('BITACORA',   'CU8', 0, 3, 'BITACORA["filtro","desde","hasta"]', 'Bitácora de auditoría (50 últimos). Filtro: * , exito, fallo, denegado, un comando o un correo.', 'BITACORA["denegado"]', 91);

INSERT INTO rol_comando (rol, comando)
SELECT r, c
FROM (VALUES
  ('HELP',       'publico,usuario,soporte_n1,soporte_n2,director'),
  ('REGISTRAR',  'publico'),
  ('VERIFICAR',  'publico'),
  ('REENVIAR',   'publico'),
  ('MIPERFIL',   'usuario,soporte_n1,soporte_n2,director'),
  ('MODPERFIL',  'usuario,soporte_n1,soporte_n2,director'),
  ('LISUSU',     'director'),
  ('VERUSU',     'director'),
  ('INSUSU',     'director'),
  ('MODUSU',     'director'),
  ('ESTUSU',     'director'),
  ('PANEL',      'usuario,soporte_n1,soporte_n2,director'),
  ('BUSCAR',     'usuario,soporte_n1,soporte_n2,director'),
  ('INSTIC',     'usuario'),
  ('LISCAT',     'usuario,soporte_n1,soporte_n2,director'),
  ('CLASIFICAR', 'soporte_n1,soporte_n2,director'),
  ('ASIGNAR',    'director'),
  ('LISTEC',     'director'),
  ('ESCALAR',    'soporte_n1'),
  ('DEVOLVER',   'soporte_n2'),
  ('INSCAT',     'director'),
  ('MODCAT',     'director'),
  ('LISUNI',     'soporte_n2,director'),
  ('INSUNI',     'director'),
  ('MODUNI',     'director'),
  ('RESPONDER',  'usuario,soporte_n1,soporte_n2,director'),
  ('NOTA',       'soporte_n1,soporte_n2,director'),
  ('RESOLVER',   'soporte_n1,soporte_n2'),
  ('CANCELAR',   'usuario,director'),
  ('DERIVDOC',   'soporte_n1,soporte_n2'),
  ('RESPDOC',    'soporte_n1,soporte_n2'),
  ('DERIVAR',    'soporte_n2'),
  ('LISDERIV',   'director'),
  ('REVDERIV',   'director'),
  ('RESPEXT',    'soporte_n2'),
  ('NOTIF',      'usuario,soporte_n1,soporte_n2,director'),
  ('LISTIC',     'usuario,soporte_n1,soporte_n2,director'),
  ('VERTIC',     'usuario,soporte_n1,soporte_n2,director'),
  ('HISTIC',     'usuario,soporte_n1,soporte_n2,director'),
  ('VERADJ',     'usuario,soporte_n1,soporte_n2,director'),
  ('FAQ',        'publico,usuario,soporte_n1,soporte_n2,director'),
  ('VERFAQ',     'publico,usuario,soporte_n1,soporte_n2,director'),
  ('LISFAQ',     'publico,usuario,soporte_n1,soporte_n2,director'),
  ('INSFAQ',     'soporte_n1,soporte_n2,director'),
  ('MODFAQ',     'soporte_n1,soporte_n2,director'),
  ('REPORTE',    'director'),
  ('BITACORA',   'director')
) AS v(c, roles), unnest(string_to_array(v.roles, ',')) AS r;

-- ---------------------------------------------------------------------
-- DIRECTOR: CAMBIE CAMBIAR_CORREO_DEL_DIRECTOR POR SU CORREO REAL.
-- Con ese correo el Director envía INSUSU[...] para crear las demás cuentas.
-- ---------------------------------------------------------------------
CREATE TEMP TABLE _director ON COMMIT DROP AS
SELECT 'Director DEDTE'::text AS nombre, lower(btrim('CAMBIAR_CORREO_DEL_DIRECTOR'))::text AS correo;

DO $$
BEGIN
  IF (SELECT correo FROM _director) NOT LIKE '%_@_%._%' THEN
    RAISE EXCEPTION 'Cambie CAMBIAR_CORREO_DEL_DIRECTOR por el correo real del Director antes de ejecutar el script.';
  END IF;
END $$;

INSERT INTO usuarios (nombre, correo, rol, verificado_en)
SELECT nombre, correo, 'director', now() FROM _director;

-- Preguntas frecuentes iniciales (el personal puede editarlas con MODFAQ).
INSERT INTO preguntas_frecuentes (categoria_id, perfil_id, pregunta, respuesta, autor_id)
SELECT c.id, NULL, f.pregunta, f.respuesta, (SELECT id FROM usuarios WHERE rol = 'director' LIMIT 1)
FROM (VALUES
  ('Aulas virtuales', '¿Qué hago si no veo mi materia en el aula virtual?',
   'Verifique que su inscripción a la materia esté vigente. Las aulas se habilitan después de la inscripción y puede tardar hasta 24 horas. Si pasó ese tiempo y no aparece, registre un ticket indicando la materia y su registro universitario.'),
  ('Aulas virtuales', '¿Cómo recupero mi contraseña del aula virtual?',
   'En la página de ingreso del aula virtual elija "¿Olvidó su contraseña?" y escriba su usuario o correo. Recibirá un enlace para crear una nueva. Si el correo no llega en 15 minutos, revise la carpeta de spam o registre un ticket.'),
  ('Aulas virtuales', '¿Qué hago si no puedo entregar una tarea en el aula virtual?',
   'Compruebe que la tarea siga abierta y que el archivo no supere el tamaño permitido. Guarde una captura del error y la hora. Si la tarea vence hoy, registre un ticket con la captura adjunta y avise a su docente.'),
  ('Plataformas educativas', '¿Cómo ingreso por primera vez a las plataformas educativas?',
   'Use su usuario institucional y la contraseña inicial que le entregó su facultad. En el primer ingreso el sistema le pedirá cambiarla. Si sus credenciales no funcionan, registre un ticket indicando su perfil e identificador.'),
  ('Servicios tecnológicos', '¿Qué hago si la videoconferencia de mi clase no funciona?',
   'Pruebe con otro navegador, revise los permisos de cámara y micrófono y su conexión a internet. Si el enlace de la clase no abre para nadie, el docente debe generar uno nuevo; si el problema continúa, registre un ticket.')
) AS f(categoria, pregunta, respuesta)
JOIN categorias c ON c.nombre = f.categoria;

COMMIT;

-- Comprobación. Esperado: comandos 47, permisos 109, roles 5, director 1, tablas 22.
SELECT (SELECT count(*) FROM helpdesk_mail.comandos)    AS comandos,
       (SELECT count(*) FROM helpdesk_mail.rol_comando) AS permisos,
       (SELECT count(*) FROM helpdesk_mail.roles)       AS roles,
       (SELECT count(*) FROM helpdesk_mail.usuarios WHERE rol = 'director') AS director,
       (SELECT count(*) FROM pg_tables WHERE schemaname = 'helpdesk_mail') AS tablas;
