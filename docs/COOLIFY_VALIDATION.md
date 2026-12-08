# Validacion local — 8 de diciembre de 2026

## Ejecutado

- Backend: Maven verify, JDK 25 compilando para Java 21: **29 pruebas, 0 fallos,
  0 errores, 0 omitidas**, incluyendo PostgreSQL Testcontainers. Se utilizo Maven
  3.9.16 instalado: el wrapper de Windows no pudo iniciarse en esta sesion.
- Frontend: Vitest **17 pruebas en 5 archivos, todas aprobadas**.
- Ambas imagenes construidas con sus Dockerfiles multi-stage; backend ejecutado
  con Java 21 y frontend compilado con Node 22 dentro de Docker.
- docker compose config valido para desarrollo y produccion; comprobacion del
  JSON renderizado: tres servicios, sin ports, build ni container_name y volumen
  persistente con ambito de proyecto.
- Stack local ams-coolify-validation con perfil prod: **db/backend/frontend healthy**.
  Puertos exclusivamente internos 5432/8080/80. nginx -t aprobado.
- Smoke HTTP a traves de frontend → backend: aprovisionamiento maestro, CSRF
  obligatorio, login, cookies Secure/HttpOnly/SameSite=Lax, renovacion de token,
  dos organizaciones, registro de activo, usuario con membresia, denegacion del
  acceso a otra empresa y a administracion global, PUBLIC_APP_URL y logout.
  Las solicitudes incluyen cabeceras forwarded maliciosas que Nginx reemplaza.
- scripts/ams-backup.sh y ams-restore-check.sh ejecutados: dump custom verificado
  con pg_restore --list y restaurado en PostgreSQL nuevo sin red. Resultado:
  5 migraciones exitosas, 4 empresas de prueba y 2 activos. Instancia de
  restauracion eliminada automaticamente; volumen persistente de AMS conservado.
- No hay .env en /app del backend ni en el directorio servido por Nginx.
- Escaneo de patrones de claves AWS/GitHub y claves privadas sobre las 10
  revisiones alcanzables locales: **0 archivos coincidentes**. .env y el archivo
  de usuarios locales no estan versionados. Este escaneo no detecta todas las
  contraseñas posibles ni cubre ramas remotas que no esten en el clon.
- Flyway y validate conservados; no se modificaron migraciones ni las reglas
  de acceso por organizacion. La cuenta maestra mantiene acceso global intencional.

## Recursos observados

Docker Desktop Linux local, instantanea en reposo despues del smoke:

| Servicio | RAM observada | Limite | CPU observada |
|---|---:|---:|---:|
| Backend | 281.1 MiB | 1024 MiB | 0.14% |
| PostgreSQL | 44.12 MiB | 512 MiB | 0.01% |
| Nginx | 25.14 MiB | 128 MiB | 0.00% |

Total observado aproximado: 350.4 MiB. No es medicion de la VPS ni prueba de
carga sostenida. Los limites son iniciales, pendientes de validar con concurrencia,
importaciones/exportaciones y datos representativos. El volumen local de validacion
se conserva; los contenedores se detienen al finalizar.

## Pendiente fuera del entorno local

No se accedio a la VPS ni se modifico AlumVid. No se publico la rama, no se ejecuto
el workflow en GitHub, no se publicaron imagenes GHCR ni se desplego en Coolify.
Por tanto siguen pendientes la verificacion real de manifests publicados, permisos
GHCR, Compose generado por la version instalada de Coolify, dominio definitivo y
cadena TLS Cloudflare → Traefik. La prueba local utiliza HTTP interno y comprueba
atributos de cookies; no sustituye una prueba de navegador sobre el dominio HTTPS.
La suite Playwright existente no se ejecuto: requiere un origen accesible desde el
navegador y fixtures de inventario/demo; el stack prod de validacion mantiene puertos
cerrados y demo desactivada. Sus resultados no se incluyen como aprobados.
