# AMS en Coolify

Se utiliza **docker-compose.production.yml**, ahora autonomo. No combinarlo con
docker-compose.yml; este ultimo conserva el desarrollo local. No se crea otro
Compose. No hay build ni ports en produccion. Ningun servicio, volumen o red lleva
un nombre global. Mantener siempre el mismo proyecto/recurso Coolify para conservar
su volumen postgres_data. Nunca ejecutar down -v ni prune.

## Publicacion y configuracion

1. Publicar la rama manualmente: `git push -u origin feat/coolify-production`.
2. Actions ejecuta pruebas, construye ambas imagenes en GitHub y publica
   ghcr.io/yvghost/asset-management/backend y frontend. Esperar que termine
   verify-images. No hay despliegue automatico. GITHUB_TOKEN solo tiene escritura
   de paquetes en el trabajo publish; verify-images solo lectura.
3. IMAGE_TAG tiene formato exacto `sha-<SHA completo de 40 caracteres del commit>`.
   Obtener el SHA con `git rev-parse HEAD`. No usar latest ni SHA abreviado.
   No reutilizar esas etiquetas para otro contenido; GHCR permite sobrescribirlas,
   por lo que esta es una convencion del workflow, no una proteccion del registro.
4. Crear un recurso **Docker Compose** nuevo y exclusivo de AMS en Coolify, con
   ruta `/docker-compose.production.yml`. Desactivar auto deploy y compilacion.
   Registrar acceso de solo lectura a GHCR en Coolify si los paquetes son privados
   (credencial read:packages); nunca incluir el token en Compose.
5. Copiar las variables de .env.coolify.example a Coolify como variables runtime
   disponibles para interpolar Compose. No son argumentos de build ni VITE_*.
   Las variables obligatorias vacias hacen fallar Compose antes del arranque.
6. Asignar dominio HTTPS **solo a frontend**, puerto interno 80. En interfaces que
   requieren puerto en el campo de dominio, usar `https://<dominio>:80` para indicar
   el puerto destino; el navegador accede por 443. No asignar dominio a db/backend.
   Mantener desactivado Connect to Predefined Network. Coolify conecta el proxy a
   la red del recurso; revisar el Compose generado: solo frontend en red de entrada,
   backend en api/data, db solo data. No activar despliegue literal/as-is sin labels.
7. Configurar DNS A del dominio a la VPS en la cuenta Cloudflare correspondiente.
   Usar TLS Full (strict), certificado valido en Traefik y redireccion HTTP a HTTPS.
   No usar Flexible. La emision inicial puede requerir DNS only o un desafio DNS.
   No modificar la configuracion del recurso AlumVid ni del proxy compartido.

Referencia de [Compose en Coolify](https://coolify.io/docs/applications/builds/docker-compose)
y [publicacion GHCR](https://docs.github.com/en/actions/tutorials/publish-packages/publish-docker-images).

## Variables exactas

| Variable | Valor |
|---|---|
| IMAGE_REGISTRY | ghcr.io/yvghost/asset-management |
| IMAGE_TAG | sha- y los 40 caracteres del commit publicado |
| DB_USER | ams o usuario exclusivo propio |
| DB_PASSWORD | secreto aleatorio exclusivo, obligatorio |
| SPRING_PROFILES_ACTIVE | prod |
| DEMO_ENABLED | false, fijado en Compose |
| COOKIE_SECURE | true, fijado en Compose |
| API_DOCS_ENABLED | false, fijado en Compose |
| BOOTSTRAP_ENABLED | false, fijado en Compose |
| LIFECYCLE_ALERT_MONTHS | 6 |
| MASTER_ENABLED | true para aprovisionar, luego false |
| MASTER_EMAIL | correo propio de la cuenta maestra |
| MASTER_PASSWORD | secreto propio de 12 caracteres minimo y 72 bytes UTF-8 maximo |
| PUBLIC_APP_URL | https://dominio-definitivo, sin ruta, puerto ni barra final |

Los cuatro valores de seguridad fijados no se pueden cambiar desde el entorno.
En archivos .env locales usar comillas simples para secretos con `$` o `#` y no
guardarlos en Git. Coolify debe entregar el valor literal, sin doble interpolacion.
Cambiar DB_PASSWORD no cambia la contraseña de un volumen ya inicializado: coordinar
ALTER ROLE y la variable. No reutilizar las credenciales de AlumVid.

## Cuenta maestra y seguridad

En el primer arranque definir MASTER_ENABLED=true, MASTER_EMAIL y MASTER_PASSWORD.
Tras comprobar login, definir MASTER_ENABLED=false y retirar MASTER_PASSWORD.
La cuenta es persistente e idempotente; no se resetea su contraseña al arrancar ni
se convierte una cuenta normal existente en maestra. El maestro tiene acceso global
intencional. Las cuentas normales requieren membresia de cada organizacion.
No activar demo ni bootstrap en produccion.

Frontend y API usan un solo origen y rutas relativas /api/v1. Nginx reconstruye
Host, X-Forwarded-Host, Proto y Port desde PUBLIC_APP_URL; elimina Forwarded y
no conserva una cadena X-Forwarded-For aportada por el cliente. Esta configuracion
no intenta recuperar la IP original del usuario para auditoria: vera el proxy.
Spring usa la estrategia native y la lista de proxies privados de Tomcat, con acceso
al backend restringido a redes exclusivas de AMS. No conectar servicios ajenos a
estas redes. [Referencia Spring](https://docs.spring.io/spring-boot/how-to/webserver.html).
Cookies Secure, HttpOnly, SameSite=Lax; sesiones de 30 minutos; CSRF permanece activo.
Las sesiones en memoria se pierden al reiniciar backend y requieren nuevo login.
Flyway conserva todas las migraciones y Hibernate usa validate.

## Backups y restauracion

Desde Linux y la raiz del repositorio, usando el **proyecto exacto de AMS** que
Coolify genero y un archivo privado de variables:

```bash
bash scripts/ams-backup.sh PROYECTO_AMS /ruta/privada/ams.env /ruta/backups/ams
sha256sum -c /ruta/backups/ams/archivo.dump.sha256
bash scripts/ams-restore-check.sh /ruta/backups/ams/archivo.dump
```

El backup usa pg_dump custom y verifica pg_restore --list. Guardar copias cifradas
fuera de la VPS, con retencion propia (por ejemplo 7 diarias y 4 semanales).
El segundo script crea una instancia nueva sin red, con volumen temporal y nombre
unico; la elimina al finalizar, sin tocar volumenes persistentes de AMS o AlumVid.
Para recuperar produccion, crear un recurso AMS nuevo con volumen vacio, restaurar
alli con pg_restore --no-owner --no-privileges --exit-on-error, comprobar datos y
cambiar el dominio solo tras validar. No restaurar encima de la base activa.

## Actualizacion y rollback

1. Anotar tag/digests actuales y guardar backup; probar su restauracion aislada.
2. Esperar ambas imagenes nuevas verificadas en Actions. Cambiar un solo IMAGE_TAG
   en Coolify y desplegar manualmente conservando recurso y volumen.
3. Revisar salud de los tres contenedores, login, CSRF, activos y aislamiento.
4. Si el esquema sigue compatible, volver al tag anterior y redesplegar.
   Si una migracion rompe compatibilidad, restaurar el backup en un recurso AMS
   aislado con las imagenes anteriores y validar antes de cambiar el dominio.
   Esto recupera el estado del backup y puede perder escrituras posteriores.

## Recursos y validacion

Presupuestos iniciales: backend 1024 MiB (heap 512 MiB, metaspace 192 MiB),
PostgreSQL 512 MiB (shared_buffers 128 MiB, 40 conexiones), Nginx 128 MiB.
Limites CPU: 1, 0.5 y 0.25 respectivamente. Hikari 2-8 conexiones, Tomcat 40 hilos.
Total de limites de memoria: 1664 MiB. Logs: 3 archivos de 10 MiB por servicio.
Son presupuestos iniciales: medir carga real, latencia, OOM y disco antes de
considerarlos definitivos. Healthchecks de proceso no sustituyen pruebas de negocio.

La validacion local usa imagenes ams-validation/backend:local y frontend:local,
proyecto ams-coolify-validation, credenciales aleatorias y ningun puerto publicado.
`node scripts/ams-prod-smoke.mjs` requiere ese proyecto local; crea datos de prueba
y verifica cookies, CSRF, maestro, empresas, activos, aislamiento y logout a traves
de Nginx. Nunca ejecutar ese script contra produccion.
Consultar COOLIFY_VALIDATION.md para resultados medidos y limitaciones.
