# Machete de operaciones (VPS)

Resumen de una página para operar a mano. Cada comando sale de
[`deploy/README.md`](../deploy/README.md) (abreviado **README**) o de
[`docs/runbook-h2-to-postgres.md`](runbook-h2-to-postgres.md) (abreviado **runbook**);
ante cualquier duda, manda la sección enlazada.

| Qué | Dónde está |
|---|---|
| Demo (`mis-finanzas-demo`) | `deploy/demo/compose.yml`, `127.0.0.1:9200`, https://demo.finanzas.omnigestion.app |
| Producción (`mis-finanzas-prod`, base `mis-finanzas-prod-db`) | `deploy/prod/compose.yml`, `127.0.0.1:9201`, https://finanzas.omnigestion.app |
| Staging (`mis-finanzas-staging`, base `mis-finanzas-staging-db`, solo datos de prueba) | `deploy/staging/compose.yml`, `127.0.0.1:9204`, https://staging.finanzas.omnigestion.app |
| Checkout del repo | `/opt/mis-finanzas` |
| Script de despliegue | `/opt/mis-finanzas-deploy/deploy.sh` (log: `/var/log/mis-finanzas-deploy/deploy.log`) |
| Backups | `/var/backups/mis-finanzas` |

## Reglas de oro

- **Nunca** `docker compose down -v`.
- **Nunca** `docker volume prune` (ni `docker system prune --volumes`) mientras esté abierta la ventana de rollback: borraría el volumen H2 antiguo, la única vuelta atrás ([README 14.7](../deploy/README.md#147-rollback), [runbook paso 9](runbook-h2-to-postgres.md#9-leave-the-old-data-alone)).
- **Nunca** `docker compose` sobre `deploy/prod` antes del cutover ([README 14](../deploy/README.md#14-production-cutover-to-the-multi-user-instance)).
- **Nunca** pegar secretos (`.env`, claves, tokens, el log de errores de nginx) en chats, issues, PRs ni capturas.

## Conectarse y actualizar el checkout

```bash
ssh administrator@<vps>
cd /opt/mis-finanzas
git fetch origin
git checkout main
git pull --ff-only
git log --oneline -1
```

Los despliegues **no** hacen `git pull`: hay que hacerlo a mano cuando un merge cambie
`deploy/demo/compose.yml`, `deploy/staging/compose.yml` o `deploy/vps/deploy.sh` ([README 12.1](../deploy/README.md#121-switch-the-vps-checkout-to-main)).

## Reinstalar deploy.sh (tras cambiarlo en `main`)

```bash
sudo install -o root -g root -m 755 /opt/mis-finanzas/deploy/vps/deploy.sh /opt/mis-finanzas-deploy/deploy.sh
ls -l /opt/mis-finanzas-deploy/deploy.sh       # -rwxr-xr-x root root
```

[README 12.3](../deploy/README.md#123-install-the-deploy-script-root-owned)

## Logs, salud y reinicio

```bash
# Logs (nombres de contenedor según los compose)
docker compose -f /opt/mis-finanzas/deploy/demo/compose.yml logs -f --tail=100   # demo
docker logs mis-finanzas-demo                                                    # demo, por nombre
docker logs mis-finanzas-prod                                                    # producción

# Salud (desde el VPS)
curl -fsS http://127.0.0.1:9200/actuator/health; echo   # demo: {"status":"UP"}
curl -fsS http://127.0.0.1:9201/actuator/health         # prod: {"status":"UP"}

# Último despliegue
sudo tail -n 50 /var/log/mis-finanzas-deploy/deploy.log
sudo cat /var/lib/mis-finanzas-deploy/dev.tag           # tag desplegado en la demo

# Reiniciar la app de producción (conserva la base)
cd /opt/mis-finanzas
docker compose -f deploy/prod/compose.yml stop app
docker compose -f deploy/prod/compose.yml start app
```

Reiniciar la demo la vuelve a sembrar con datos nuevos; es lo esperado.
Fuentes: [README 8](../deploy/README.md#8-verify), [README 12.8](../deploy/README.md#128-first-run-and-checks),
[runbook paso 4](runbook-h2-to-postgres.md#4-start-the-new-stack-on-an-empty-postgresql),
[runbook, restaurar backup](runbook-h2-to-postgres.md#restore-a-postgresql-backup).

## Pipeline de GitHub fallido

- Web: pestaña **Actions** → la ejecución fallida → **Re-run failed jobs**.
- CLI (en tu PC): `gh run rerun <id> --failed`
- Si la demo quedó con una imagen vieja: comparar `dev.tag` con el último commit de `main` y relanzar el job "Deploy dev (demo)" de la ejecución más nueva ([README 12.11](../deploy/README.md#1211-known-limitations)).
- Staging apagado en el Pipeline: sus jobs salen "skipped" mientras la variable `STAGING_ENABLED` no sea `true` ([README 15.7](../deploy/README.md#157-github-settings)).
- Si falla "E2E staging": ver el log del job (no se sube informe, a propósito) y relanzar con **Re-run failed jobs**; los datos de prueba llevan el número de intento, así que no chocan.
- Desplegar prod a mano: `gh workflow run deploy-prod.yml -R mcanavari43/mis-finanzas -f image_tag=sha-abc1234` ([README 12.9](../deploy/README.md#129-deploy-to-prod)).

## Demo: actualizar y volver atrás a mano

```bash
# Actualizar desde el código (README 9)
cd /opt/mis-finanzas
IMG=ghcr.io/mcanavari43/mis-finanzas
docker tag "$IMG:local" "$IMG:local-previous"
git tag -f demo-previous
git fetch && git checkout "$DEPLOY_BRANCH" && git pull --ff-only
IMAGE_TAG=local docker compose -f deploy/demo/compose.yml up -d --build
docker compose -f deploy/demo/compose.yml ps               # esperar "healthy"

# Volver a una imagen de CI anterior (README 10)
IMAGE_TAG=sha-<previous> docker compose -f deploy/demo/compose.yml up -d --no-build --pull never

# Volver a la imagen previa tras un build manual (README 10)
docker tag "$IMG:local-previous" "$IMG:local"
IMAGE_TAG=local docker compose -f deploy/demo/compose.yml up -d --no-build
```

[README 9](../deploy/README.md#9-update-manual-fallback), [README 10](../deploy/README.md#10-roll-back).
El rollback de producción está en [README 14.7](../deploy/README.md#147-rollback).

## Staging

```bash
cd /opt/mis-finanzas
# Salud, logs y tag desplegado
curl -fsS http://127.0.0.1:9204/actuator/health; echo                 # {"status":"UP"}
docker logs --tail=100 mis-finanzas-staging
docker compose -f deploy/staging/compose.yml ps
sudo cat /var/lib/mis-finanzas-deploy/staging.tag

# Volver a una imagen anterior (deploy.sh ya lo hace solo si la nueva no arranca)
sudo -u finanzas-deploy env IMAGE_TAG=sha-<previous> \
  docker compose -f deploy/staging/compose.yml up -d --no-build --pull never
printf '%s\n' sha-<previous> | sudo -u finanzas-deploy tee /var/lib/mis-finanzas-deploy/staging.tag

# Smoke check
deploy/vps/smoke-check.sh staging https://staging.finanzas.omnigestion.app
deploy/vps/smoke-check.sh staging http://127.0.0.1:9204                # en el VPS, sin nginx
```

Pausar los jobs de staging en el Pipeline (en tu PC):
`gh variable set STAGING_ENABLED -R mcanavari43/mis-finanzas --body false` (y `--body true` para reactivarlos).

Reiniciar los datos de staging (solo datos de prueba; es el **único** volumen que se borra a propósito,
por su nombre, nunca con `down -v` ni `prune`):

```bash
cd /opt/mis-finanzas
sudo -u finanzas-deploy docker compose -f deploy/staging/compose.yml down
docker volume rm mis-finanzas-staging-pgdata
sudo -u finanzas-deploy env IMAGE_TAG="$(sudo cat /var/lib/mis-finanzas-deploy/staging.tag)" \
  docker compose -f deploy/staging/compose.yml up -d --no-build --pull never
```

La app recrea el esquema y la cuenta de E2E desde `deploy/staging/.env`. Puesta en marcha,
nginx/certbot, secretos de GitHub y desmontaje: [README 15](../deploy/README.md#15-staging).

## nginx

```bash
sudo nginx -t && sudo systemctl reload nginx
```

Si `nginx -t` falla, no recargar: restaurar la copia de seguridad del vhost.
Las cabeceras de seguridad las envía la app; nginx solo añade `Permissions-Policy`
(y `X-Robots-Tag: noindex, nofollow` en producción y staging)
([README 8.1](../deploy/README.md#81-apply-the-single-owner-headers-to-the-running-demo)).

## Backups

```bash
sudo /opt/mis-finanzas-deploy/backup-postgres.sh        # ejecutar uno ahora
sudo ls -l /var/backups/mis-finanzas                    # listar
sudo find /var/backups/mis-finanzas -name 'finanzas-*.dump' -mmin -1560 | grep -q .   # exit 1 = el último tiene más de 26 h
```

[README 14.6](../deploy/README.md#146-backups); restaurar: [runbook](runbook-h2-to-postgres.md#restore-a-postgresql-backup).

## Smoke check

```bash
cd /opt/mis-finanzas   # o cualquier checkout del repo
deploy/vps/smoke-check.sh prod https://finanzas.omnigestion.app
deploy/vps/smoke-check.sh demo https://demo.finanzas.omnigestion.app
deploy/vps/smoke-check.sh staging https://staging.finanzas.omnigestion.app
```

En el VPS también sirve contra el contenedor directo (`prod http://127.0.0.1:9201`; se saltan
las comprobaciones de nginx). [README 14.5](../deploy/README.md#145-smoke-check)

## Pedidos de privacidad (RGPD)

La página `/privacidad` promete acceso, portabilidad, rectificación y supresión a través del
formulario de contacto (`/contacto`). La app no tiene exportación ni borrado
propios: se hacen a mano con [`ops/gdpr`](../ops/gdpr), desde el checkout del VPS.

- **Plazo: un mes** desde que llega el pedido (art. 12.3 RGPD). Responde aunque no puedas hacer
  lo pedido, explicando por qué.
- Confirma que quien lo pide es el titular: que escriba desde el contacto habitual o que lo
  confirme desde la propia cuenta. Nunca mandes datos a un canal nuevo sin verificarlo.
- Los scripts usan el usuario y la base del propio contenedor: no leen ni muestran contraseñas.
  Por defecto apuntan a `mis-finanzas-prod-db`; para ensayar en staging:
  `FINANZAS_DB_CONTAINER=mis-finanzas-staging-db`.
- Si tu usuario no puede usar `docker`, antepón `sudo`; el archivo exportado vuelve a ser tuyo.

### Solicitudes del formulario «Quiero usarla»

No son cuentas: `ops/gdpr` no las toca. Se ven, se marcan como respondidas y se borran en
**Administración > Solicitudes**. Bórralas cuando ya no hagan falta o cuando la persona lo pida
(así lo promete `/privacidad`); los backups las olvidan a los 14 días.

### Registro de pedidos (privado, fuera del repo)

Lleva una línea por pedido en un sitio privado (una nota segura de Bitwarden o una hoja de
cálculo personal), nunca en el repo ni en issues. Guarda lo justo para demostrar que se atendió.
Plantilla (separada por `;`):

```text
fecha_recibido;quién (correo de la cuenta);qué pidió;fecha_respuesta;qué se hizo
2026-10-11;persona@example.org;supresión;2026-10-12;exportado y enviado por el canal verificado, cuenta borrada, backups limpios el 2026-10-26
```

### Acceso o portabilidad: exportar

```bash
cd /opt/mis-finanzas
git pull --ff-only                                   # los scripts al día
ops/gdpr/export-user.sh persona@example.org ~/rgpd-persona.json
```

1. Sale un único JSON (cuenta, categorías, movimientos, presupuestos, metadatos de la clave de IA
   con sus últimos 4 caracteres, inicios recordados, enlaces de restablecimiento y acciones del
   administrador sobre la cuenta). Nunca incluye el hash de la contraseña, la clave cifrada ni
   hashes de tokens. Modo 600; nunca sobrescribe un archivo existente.
2. Tráelo a tu PC (`scp <vps>:rgpd-persona.json .`) y mándaselo a la persona por un canal
   privado y verificado (el contacto habitual de la persona). No por correo sin cifrar ni enlaces públicos.
3. Borra todas las copias locales: `shred -u ~/rgpd-persona.json` en el VPS y el archivo de tu PC.
4. Anota la fecha de respuesta en el registro.

Si el correo no existe, el script falla (código distinto de 0) y no deja archivo.

### Rectificación

Los datos financieros, el tono y la clave de IA los corrige la propia persona en la app. Lo
único que no puede cambiar es su **correo**, que vive en dos sitios: `users.email` y
`persistent_logins.username` (los inicios recordados; no tiene clave foránea). Ninguna otra tabla
guarda el correo; las demás apuntan a `users.id`.

```bash
docker exec -it mis-finanzas-prod-db sh -c 'psql --username="$POSTGRES_USER" --dbname="$POSTGRES_DB" --no-psqlrc'
```

```sql
BEGIN;
UPDATE users SET email = lower(trim('nuevo@example.org')) WHERE email = 'viejo@example.org';
-- debe decir UPDATE 1; si dice UPDATE 0 (correo mal escrito), ROLLBACK;
UPDATE persistent_logins SET username = lower(trim('nuevo@example.org')) WHERE username = 'viejo@example.org';
COMMIT;
```

Si el correo nuevo ya es de otra cuenta, `uk_users_email` rechaza el cambio y no se guarda nada.
Pídele que cierre sesión y vuelva a entrar con el correo nuevo.

### Supresión

1. Opcional pero recomendado: desactiva la cuenta desde `/admin` (corta sus sesiones abiertas).
2. **Exporta primero** (sección anterior) si la persona quiere una copia; si no, guárdala tú solo
   hasta confirmar el borrado y bórrala después.
3. Borra:

   ```bash
   ops/gdpr/delete-user.sh persona@example.org      # pide escribir el correo otra vez
   ```

   Todo va en una transacción: si algo falla, no se borra nada. Imprime cuántas filas borró de
   cada tabla. Se niega (sin tocar nada) si la confirmación no coincide, si el correo no existe,
   si es el **último admin activo**, o si es un admin con enlaces de invitación o restablecimiento
   aún válidos (revócalos antes en `/admin`).
4. Qué pasa con el registro de actividad (`account_audit`): las acciones del administrador
   **sobre** esa cuenta se conservan, pero anonimizadas (`target_user_id = NULL`, como las
   invitaciones); las acciones hechas **por** esa cuenta (solo si era admin) se borran, porque
   `actor_user_id` no admite NULL y apuntarlas a otra cuenta falsearía el registro. Detalle en la
   cabecera de [`ops/gdpr/delete-user.sql`](../ops/gdpr/delete-user.sql).
5. Revisa a mano las notas de invitación, que puede haber escrito el admin con el nombre de la
   persona, y vacía las que la mencionen:

   ```sql
   SELECT id, label, created_at FROM account_token WHERE purpose = 'INVITATION' AND label IS NOT NULL;
   UPDATE account_token SET label = NULL WHERE id = <id>;
   ```

6. Responde a la persona: cuenta y datos borrados, y que las copias de seguridad los conservan
   **hasta 14 días**, hasta que rotan (como dice la página de privacidad). Los logs del servidor
   (IP, navegador, páginas; los de la app, con el id de usuario) se rotan solos. Anota en el
   registro la fecha en que rotará el último backup que la contiene.

**Copias fuera del VPS**: si guardas archivos `finanzas-backups-*.tar.age` en tu PC
([README 14.6](../deploy/README.md#146-backups)), también tienen que desaparecer a los 14 días, o la
promesa de la página deja de ser cierta.

Los scripts están probados contra PostgreSQL real en CI (`GdprScriptsPostgresIT`) y los wrappers
con `bash ops/gdpr/test-gdpr.sh`.
